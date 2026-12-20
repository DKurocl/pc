//! Current user's start items, service controls and on-demand tasks. These calls run in the helper.
//! Resolve opaque ids against a fresh enumeration instead of accepting paths, commands or service names.
use super::{pcwstr, wide};
use aws_lc_rs::digest::{SHA256, digest};
use serde::Serialize;
use serde_json::{Value, json};
use std::sync::Mutex;
use windows::Win32::Foundation::{
    CloseHandle, ERROR_FILE_NOT_FOUND, ERROR_MORE_DATA, ERROR_NO_MORE_ITEMS, ERROR_SUCCESS, HANDLE,
    HLOCAL, LocalFree, VARIANT_BOOL,
};
use windows::Win32::Security::Authorization::ConvertSidToStringSidW;
use windows::Win32::Security::{GetTokenInformation, TOKEN_QUERY, TOKEN_USER, TokenUser};
use windows::Win32::System::Com::{
    CLSCTX_INPROC_SERVER, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx, CoUninitialize,
};
use windows::Win32::System::Registry::*;
use windows::Win32::System::RemoteDesktop::ProcessIdToSessionId;
use windows::Win32::System::Services::*;
use windows::Win32::System::TaskScheduler::*;
use windows::Win32::System::Threading::{GetCurrentProcess, GetCurrentProcessId, OpenProcessToken};
use windows::Win32::System::Variant::VARIANT;
use windows::core::{BSTR, PCWSTR, PWSTR};

#[derive(Serialize)]
struct Item {
    id: String,
    name: String,
    detail: String,
    state: &'static str,
    action: Option<&'static str>,
}

fn id(group: &str, key: &str) -> String {
    let text = format!("{group}\0{key}");
    crate::proto::hex(&digest(&SHA256, text.as_bytes()).as_ref()[..8])
}

const STALE: &str = "This item has changed. Refresh the list.";
const RUN: &str = r"Software\Microsoft\Windows\CurrentVersion\Run";
const APPROVAL: &str = r"Software\Microsoft\Windows\CurrentVersion\Explorer\StartupApproved";

fn approval(bytes: &[u8]) -> Option<bool> {
    if bytes.len() != 12 {
        return None;
    }
    match u32::from_le_bytes(bytes[..4].try_into().ok()?) {
        2 => Some(true),
        3 => Some(false),
        _ => None,
    }
}

fn record(enabled: bool, now: u64) -> [u8; 12] {
    let mut buf = [0u8; 12];
    buf[0] = if enabled { 2 } else { 3 };
    if !enabled {
        buf[4..].copy_from_slice(&now.to_le_bytes());
    }
    buf
}

fn run_entries() -> Result<Vec<(String, &'static str)>, String> {
    let mut out = vec![];
    let mut key = HKEY::default();
    unsafe {
        let status = RegOpenKeyExW(
            HKEY_CURRENT_USER,
            pcwstr(&wide(RUN)),
            None,
            KEY_QUERY_VALUE,
            &mut key,
        );
        if status == ERROR_FILE_NOT_FOUND {
            return Ok(out);
        }
        status.ok().map_err(|e| e.to_string())?;
        let mut buffer = vec![0u16; 16384];
        for index in 0.. {
            let mut len = buffer.len() as u32;
            let mut kind = 0;
            let result = RegEnumValueW(
                key,
                index,
                Some(PWSTR(buffer.as_mut_ptr())),
                &mut len,
                None,
                Some(&mut kind),
                None,
                None,
            );
            if result == ERROR_NO_MORE_ITEMS {
                break;
            }
            if result != ERROR_SUCCESS {
                let _ = RegCloseKey(key);
                return Err("Cannot read startup apps".into());
            }
            if len > 0 && (kind == REG_SZ.0 || kind == REG_EXPAND_SZ.0) {
                out.push((String::from_utf16_lossy(&buffer[..len as usize]), "Run"));
            }
        }
        let _ = RegCloseKey(key);
    }
    Ok(out)
}

fn startup(change: Option<(&str, &str)>) -> Result<Vec<Item>, String> {
    let mut entries = run_entries()?;
    if let Some(root) = std::env::var_os("APPDATA") {
        let dir =
            std::path::PathBuf::from(root).join(r"Microsoft\Windows\Start Menu\Programs\Startup");
        if let Ok(files) = std::fs::read_dir(dir) {
            for f in files.flatten() {
                let name = f.file_name().to_string_lossy().into_owned();
                if !name.eq_ignore_ascii_case("desktop.ini")
                    && f.file_type().is_ok_and(|t| t.is_file())
                {
                    entries.push((name, "StartupFolder"));
                }
            }
        }
    }
    let mut result = vec![];
    for (name, source) in entries {
        let key = wide(&format!(r"{APPROVAL}\{source}"));
        let value = wide(&name);
        let mut data = [0; 12];
        let mut len = data.len() as u32;
        let read = unsafe {
            RegGetValueW(
                HKEY_CURRENT_USER,
                pcwstr(&key),
                pcwstr(&value),
                RRF_RT_REG_BINARY,
                None,
                Some(data.as_mut_ptr().cast()),
                Some(&mut len),
            )
        };
        let on = match read {
            ERROR_FILE_NOT_FOUND => Some(true),
            ERROR_SUCCESS if len == 12 => approval(&data),
            _ => None,
        };
        let id = id(source, &name);
        let action = on.map(|enabled| if enabled { "disable" } else { "enable" });
        if let Some((wanted, verb)) = change
            && wanted == id
        {
            if Some(verb) != action {
                return Err(STALE.into());
            }
            let time = std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap_or_default();
            let ticks =
                (time.as_secs() + 11_644_473_600) * 10_000_000 + (time.subsec_nanos() / 100) as u64;
            let bytes = record(verb == "enable", ticks);
            // Never write a program or its launch command. Only update its known Explorer approval record.
            unsafe {
                RegSetKeyValueW(
                    HKEY_CURRENT_USER,
                    pcwstr(&key),
                    pcwstr(&value),
                    REG_BINARY.0,
                    Some(bytes.as_ptr().cast()),
                    12,
                )
            }
            .ok()
            .map_err(|e| e.to_string())?;
            return Ok(vec![]);
        }
        result.push(Item {
            id,
            name,
            detail: if source == "Run" {
                "At sign-in"
            } else {
                "Startup folder"
            }
            .into(),
            state: match on {
                Some(true) => "On",
                Some(false) => "Off",
                None => "Managed by Windows",
            },
            action,
        });
    }
    if change.is_some() {
        return Err(STALE.into());
    }
    Ok(result)
}

struct Service(SC_HANDLE);
impl Drop for Service {
    fn drop(&mut self) {
        let _ = unsafe { CloseServiceHandle(self.0) };
    }
}

fn service_control(
    name: &str,
    state: SERVICE_STATUS_CURRENT_STATE,
    accepted: u32,
) -> Option<(&'static str, u32)> {
    if name.eq_ignore_ascii_case(super::SERVICE_NAME) {
        return None;
    }
    match state {
        SERVICE_STOPPED => Some(("start", SERVICE_START)),
        SERVICE_RUNNING if accepted & SERVICE_ACCEPT_STOP != 0 => Some(("stop", SERVICE_STOP)),
        _ => None,
    }
}

fn services(change: Option<(&str, &str)>) -> Result<Vec<Item>, String> {
    let mut items = vec![];
    unsafe {
        let manager = Service(
            OpenSCManagerW(
                PCWSTR::null(),
                PCWSTR::null(),
                SC_MANAGER_ENUMERATE_SERVICE | SC_MANAGER_CONNECT,
            )
            .map_err(|e| e.to_string())?,
        );
        let mut resume = 0;
        let mut storage = vec![0u64; 32768];
        loop {
            let mut count = 0;
            let mut needed = 0;
            let bytes =
                std::slice::from_raw_parts_mut(storage.as_mut_ptr().cast(), storage.len() * 8);
            let status = EnumServicesStatusExW(
                manager.0,
                SC_ENUM_PROCESS_INFO,
                SERVICE_WIN32,
                SERVICE_STATE_ALL,
                Some(bytes),
                &mut needed,
                &mut count,
                Some(&mut resume),
                PCWSTR::null(),
            );
            if let Err(e) = &status
                && (e.code() != ERROR_MORE_DATA.to_hresult() || count == 0)
            {
                return Err(e.to_string());
            }
            // The aligned buffer owns the names until the next call.
            let rows = std::slice::from_raw_parts(
                storage.as_ptr().cast::<ENUM_SERVICE_STATUS_PROCESSW>(),
                count as usize,
            );
            for service in rows {
                let name = service.lpServiceName.to_string().unwrap_or_default();
                let id = id("service", &name);
                if change.is_some_and(|(wanted, _)| wanted != id) {
                    continue;
                }
                let s = service.ServiceStatusProcess;
                let control = service_control(&name, s.dwCurrentState, s.dwControlsAccepted)
                    .and_then(|(verb, right)| {
                        let handle = OpenServiceW(
                            manager.0,
                            PCWSTR(service.lpServiceName.0),
                            right | SERVICE_QUERY_STATUS,
                        )
                        .ok()?;
                        Some((verb, Service(handle)))
                    });
                if let Some((_, action)) = change {
                    let (verb, h) = control.filter(|(verb, _)| *verb == action).ok_or(STALE)?;
                    let mut actual = SERVICE_STATUS::default();
                    QueryServiceStatus(h.0, &mut actual).map_err(|e| e.to_string())?;
                    if actual.dwCurrentState != s.dwCurrentState {
                        return Err(STALE.into());
                    }
                    if verb == "start" {
                        StartServiceW(h.0, None)
                    } else {
                        ControlService(h.0, SERVICE_CONTROL_STOP, &mut actual)
                    }
                    .map_err(|e| e.to_string())?;
                    return Ok(vec![]);
                }
                let state = match s.dwCurrentState {
                    SERVICE_RUNNING => "Running",
                    SERVICE_STOPPED => "Stopped",
                    SERVICE_PAUSED => "Paused",
                    SERVICE_START_PENDING => "Starting",
                    SERVICE_STOP_PENDING => "Stopping",
                    _ => "Changing",
                };
                let display = service
                    .lpDisplayName
                    .to_string()
                    .unwrap_or_else(|_| name.clone());
                items.push(Item {
                    id,
                    name: display,
                    detail: name,
                    state,
                    action: control.map(|c| c.0),
                });
            }
            if status.is_ok() {
                break;
            }
        }
    }
    if change.is_some() {
        return Err(STALE.into());
    }
    Ok(items)
}

fn user_names() -> windows::core::Result<[String; 3]> {
    use windows::Win32::Security::{LookupAccountSidW, SID_NAME_USE};
    unsafe {
        let mut handle = HANDLE::default();
        OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &mut handle)?;
        let mut data = [0u64; 64];
        let mut len = 0;
        let result = GetTokenInformation(
            handle,
            TokenUser,
            Some(data.as_mut_ptr().cast()),
            size_of_val(&data) as u32,
            &mut len,
        );
        let _ = CloseHandle(handle);
        result?;
        let user = &*data.as_ptr().cast::<TOKEN_USER>();
        let mut text = PWSTR::null();
        ConvertSidToStringSidW(user.User.Sid, &mut text)?;
        let sid = text.to_string().unwrap_or_default();
        let _ = LocalFree(Some(HLOCAL(text.0.cast())));
        let mut name = [0u16; 257];
        let mut domain = [0u16; 257];
        let mut n = name.len() as u32;
        let mut d = domain.len() as u32;
        let mut kind = SID_NAME_USE::default();
        LookupAccountSidW(
            PCWSTR::null(),
            user.User.Sid,
            Some(PWSTR(name.as_mut_ptr())),
            &mut n,
            Some(PWSTR(domain.as_mut_ptr())),
            &mut d,
            &mut kind,
        )?;
        let account = String::from_utf16_lossy(&name[..n as usize]);
        let full = format!(
            "{}\\{account}",
            String::from_utf16_lossy(&domain[..d as usize])
        );
        Ok([sid, account, full])
    }
}

fn task_item(task: &IRegisteredTask, names: &[String]) -> windows::core::Result<Option<Item>> {
    unsafe {
        let definition = task.Definition()?;
        let p = definition.Principal()?;
        let mut role = TASK_LOGON_TYPE::default();
        let mut level = TASK_RUNLEVEL_TYPE::default();
        let mut owner = BSTR::new();
        p.LogonType(&mut role)?;
        p.RunLevel(&mut level)?;
        p.UserId(&mut owner)?;
        let who = String::from_utf16_lossy(&owner);
        if role != TASK_LOGON_INTERACTIVE_TOKEN
            || level != TASK_RUNLEVEL_LUA
            || who.is_empty()
            || !names.iter().any(|name| name.eq_ignore_ascii_case(&who))
        {
            return Ok(None);
        }
        let mut demand = VARIANT_BOOL::default();
        definition.Settings()?.AllowDemandStart(&mut demand)?;
        let path = String::from_utf16_lossy(&task.Path()?);
        let state = task.State()?;
        let detail = path
            .rsplit_once('\\')
            .map(|(s, _)| s)
            .filter(|s| !s.is_empty())
            .unwrap_or("\\")
            .into();
        let action = (state == TASK_STATE_READY && demand.0 != 0).then_some("run");
        let state = match state {
            TASK_STATE_RUNNING => "Running",
            TASK_STATE_QUEUED => "Queued",
            TASK_STATE_DISABLED => "Disabled",
            TASK_STATE_READY if demand.0 == 0 => "Scheduled only",
            TASK_STATE_READY => "Ready",
            _ => "Unavailable",
        };
        Ok(Some(Item {
            id: id("task", &path),
            name: String::from_utf16_lossy(&task.Name()?),
            detail,
            state,
            action,
        }))
    }
}

fn tasks(change: Option<(&str, &str)>) -> Result<Vec<Item>, String> {
    unsafe { CoInitializeEx(None, COINIT_MULTITHREADED).ok() }.map_err(|e| e.to_string())?;
    let scan = || -> windows::core::Result<Vec<Item>> {
        unsafe {
            let names = user_names()?;
            let scheduler: ITaskService =
                CoCreateInstance(&TaskScheduler, None, CLSCTX_INPROC_SERVER)?;
            let empty = VARIANT::default();
            scheduler.Connect(&empty, &empty, &empty, &empty)?;
            let mut queue = vec![scheduler.GetFolder(&BSTR::from("\\"))?];
            let mut result = vec![];
            while let Some(folder) = queue.pop() {
                if let Ok(children) = folder.GetFolders(0) {
                    for n in 1..=children.Count()? {
                        if let Ok(child) = children.get_Item(&VARIANT::from(n)) {
                            queue.push(child);
                        }
                    }
                }
                let Ok(list) = folder.GetTasks(0) else {
                    continue;
                };
                for n in 1..=list.Count()? {
                    let Ok(task) = list.get_Item(&VARIANT::from(n)) else {
                        continue;
                    };
                    let Ok(Some(item)) = task_item(&task, &names) else {
                        continue;
                    };
                    if let Some((wanted, verb)) = change
                        && item.id == wanted
                        && item.action == Some(verb)
                    {
                        let mut session = 0;
                        ProcessIdToSessionId(GetCurrentProcessId(), &mut session)?;
                        task.RunEx(
                            &empty,
                            TASK_RUN_USE_SESSION_ID.0,
                            session as i32,
                            &BSTR::new(),
                        )?;
                        return Ok(vec![]);
                    }
                    result.push(item);
                }
            }
            if change.is_some() {
                return Err(windows::Win32::Foundation::E_CHANGED_STATE.into());
            }
            Ok(result)
        }
    };
    let result = scan();
    unsafe { CoUninitialize() };
    result.map_err(|e| e.to_string())
}

static CHANGING: Mutex<()> = Mutex::new(());

pub fn request(op: &str, args: &Value) -> Result<Value, String> {
    let change = if let Some(key) = args.get("id") {
        Some((
            key.as_str().ok_or(STALE)?,
            args["action"].as_str().ok_or(STALE)?,
        ))
    } else {
        None
    };
    let _guard = if change.is_some() {
        Some(
            CHANGING
                .try_lock()
                .map_err(|_| "Another action is in progress")?,
        )
    } else {
        None
    };
    let mut list = match op {
        "startup" => startup(change)?,
        "services" => services(change)?,
        "tasks" => tasks(change)?,
        _ => return Err("Unknown list".into()),
    };
    if change.is_some() {
        return Ok(json!({}));
    }
    list.sort_by_key(|item| item.name.to_lowercase());
    Ok(json!({"items":list}))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn approval_layout_and_protected_services() {
        assert_eq!(approval(&record(true, 0)), Some(true));
        assert_eq!(approval(&record(false, 567)), Some(false));
        assert_eq!(&record(false, 567)[4..], &567u64.to_le_bytes());
        assert_eq!(approval(&[5; 12]), None);
        assert_eq!(approval(&[2]), None);
        assert_eq!(
            service_control("PCAgent", SERVICE_RUNNING, SERVICE_ACCEPT_STOP),
            None
        );
        assert_eq!(service_control("app", SERVICE_RUNNING, 0), None);
        assert_eq!(
            service_control("app", SERVICE_STOPPED, 0),
            Some(("start", SERVICE_START))
        );
        assert_eq!(
            service_control("app", SERVICE_STOP_PENDING, SERVICE_ACCEPT_STOP),
            None
        );
    }

    #[test]
    #[ignore = "reads the signed-in user's lists without running anything"]
    fn inspect_lists() {
        for op in ["startup", "services", "tasks"] {
            let result = request(op, &json!({})).unwrap();
            let list = result["items"].as_array().unwrap();
            let controls = list.iter().filter(|i| !i["action"].is_null()).count();
            println!("{op}: {} entries, {controls} actions", list.len());
        }
    }
}
