//! Explicitly named repairs. No command text, executable, service name or drive comes from the network.
use crate::{
    agent::HelperLink,
    proto::{RepairAction, RepairRequest},
};
use serde_json::{Value, json};
use std::{
    os::windows::process::CommandExt,
    path::PathBuf,
    process::{Command, Stdio},
    sync::{Arc, Mutex},
    thread,
    time::{Duration, Instant},
};
use windows::Win32::{
    Foundation::{CloseHandle, HANDLE, WAIT_OBJECT_0},
    System::{
        Com::*,
        Services::*,
        SystemInformation::{GetSystemDirectoryW, GetSystemWindowsDirectoryW},
        Threading::*,
    },
    UI::WindowsAndMessaging::{GetShellWindow, GetWindowThreadProcessId},
};
use windows::core::{PCWSTR, PWSTR, w};

mod network;
mod recovery;
mod updates;

pub fn restore_adapter(id: &str) -> Result<(), String> {
    network::backup(id)
}

const BUSY: &str = "A repair is running. Refresh to check the result.";
const STALE: &str = "This item changed. Refresh and check it again.";
type Answer = Result<String, String>;

#[derive(Default)]
struct State {
    active: Option<RepairAction>,
    last: Option<Value>,
    updates: Vec<Value>,
    checked: Option<i64>,
}
static STATE: Mutex<State> = Mutex::new(State {
    active: None,
    last: None,
    updates: Vec::new(),
    checked: None,
});

fn identifier(key: &str) -> String {
    use aws_lc_rs::digest::{SHA256, digest};
    crate::proto::hex(&digest(&SHA256, key.as_bytes()).as_ref()[..8])
}

fn state() -> std::sync::MutexGuard<'static, State> {
    STATE.lock().unwrap_or_else(|e| e.into_inner())
}

fn snapshot() -> Value {
    let drive = system_dir()
        .ok()
        .and_then(|p| drive_name(&p.to_string_lossy()));
    let adapters = network::list();
    let s = state();
    json!({"active":s.active,"last":s.last,"updates":s.updates,"checked":s.checked,"drive":drive,"adapters":adapters})
}

pub fn request(
    command: Option<RepairRequest>,
    helper: Arc<dyn HelperLink>,
) -> Result<Value, String> {
    let Some(r) = command else {
        return Ok(snapshot());
    };
    let action = r.action;
    {
        let mut s = state();
        if s.active.is_some() {
            return Err(BUSY.into());
        }
        if action == RepairAction::Install && !s.updates.iter().any(|item| item["id"] == r.id) {
            return Err(STALE.into());
        }
        if action == RepairAction::CheckUpdates {
            s.updates.clear();
            s.checked = None;
        }
        s.active = Some(action);
    }
    let result = thread::Builder::new()
        .name("PC repair".into())
        .spawn(move || {
            let outcome = execute(r, helper);
            let ok = outcome.is_ok();
            let detail = match outcome {
                Ok(message) | Err(message) => message,
            };
            let mut s = state();
            s.last = Some(json!({"action":action,"ok":ok,"message":detail,"at":super::now_unix()}));
            if action == RepairAction::Install {
                s.updates.clear();
                s.checked = None;
            }
            s.active = None;
        });
    if result.is_err() {
        state().active = None;
        return Err("Windows could not start the repair".into());
    }
    Ok(snapshot())
}

fn execute(r: RepairRequest, helper: Arc<dyn HelperLink>) -> Answer {
    use RepairAction::*;
    match r.action {
        Explorer => helper
            .call("repairs.explorer", json!({}))
            .map(|_| "Windows Explorer is running again.".into()),
        Audio => restart_audio(),
        Dns | Scan | Trim => utility(r.action),
        Restore => com(recovery::create),
        CheckUpdates => com(|| updates::search(None)),
        Install => com(|| updates::search(Some(&r.id))),
        Cycle | Enable => network::change(&r),
    }
}

fn com(work: impl FnOnce() -> Answer) -> Answer {
    unsafe { CoInitializeEx(None, COINIT_MULTITHREADED).ok() }.map_err(|e| e.to_string())?;
    let answer = work();
    unsafe { CoUninitialize() };
    answer
}

fn system_dir() -> Result<PathBuf, String> {
    let mut buffer = [0u16; 512];
    let n = unsafe { GetSystemDirectoryW(Some(&mut buffer)) } as usize;
    if n == 0 || n >= buffer.len() {
        return Err("Cannot find the Windows system directory".into());
    }
    Ok(PathBuf::from(String::from_utf16_lossy(&buffer[..n])))
}

fn drive_name(path: &str) -> Option<String> {
    let bytes = path.as_bytes();
    (bytes.first()?.is_ascii_alphabetic() && bytes.get(1..3) == Some(b":\\"))
        .then(|| path[..2].to_ascii_uppercase())
}

fn utility(action: RepairAction) -> Answer {
    let dir = system_dir()?;
    let drive = drive_name(&dir.to_string_lossy()).ok_or("No local system volume")?;
    let (file, arguments, done) = match action {
        RepairAction::Dns => (
            "ipconfig.exe",
            vec!["/flushdns"],
            "Windows cleared the DNS resolver cache.",
        ),
        RepairAction::Scan => (
            "chkdsk.exe",
            vec![drive.as_str(), "/scan"],
            "The NTFS scan found no errors.",
        ),
        RepairAction::Trim => (
            "defrag.exe",
            vec![drive.as_str(), "/L"],
            "Windows completed the retrim request.",
        ),
        _ => return Err(STALE.into()),
    };
    let code = Command::new(dir.join(file))
        .args(arguments)
        .current_dir(&dir)
        .creation_flags(CREATE_NO_WINDOW.0)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .map_err(|e| e.to_string())?
        .code()
        .ok_or("The Windows tool stopped unexpectedly")?;
    match (action, code) {
        (_, 0) => Ok(done.into()),
        (RepairAction::Scan, 1) => Ok("Windows found and fixed file system errors.".into()),
        (RepairAction::Scan, 2) => {
            Err("Windows reported cleanup or pending work. Check the Chkdsk log on the PC.".into())
        }
        (RepairAction::Scan, _) => Err(format!(
            "The scan could not finish or repair all errors. Windows code {code}."
        )),
        (RepairAction::Trim, _) => Err(format!(
            "Retrim did not finish. Check drive support. Windows code {code}."
        )),
        _ => Err(format!("DNS refresh failed. Windows code {code}.")),
    }
}

struct Service(SC_HANDLE);
impl Drop for Service {
    fn drop(&mut self) {
        let _ = unsafe { CloseServiceHandle(self.0) };
    }
}

fn audio_state(handle: SC_HANDLE) -> Result<SERVICE_STATUS, String> {
    let mut s = SERVICE_STATUS::default();
    unsafe { QueryServiceStatus(handle, &mut s) }.map_err(|e| e.to_string())?;
    Ok(s)
}

fn restart_audio() -> Answer {
    let manager = Service(
        unsafe { OpenSCManagerW(PCWSTR::null(), PCWSTR::null(), SC_MANAGER_CONNECT) }
            .map_err(|e| e.to_string())?,
    );
    let audio = Service(
        unsafe {
            OpenServiceW(
                manager.0,
                w!("Audiosrv"),
                SERVICE_QUERY_STATUS | SERVICE_START | SERVICE_STOP | SERVICE_QUERY_CONFIG,
            )
        }
        .map_err(|_| "Windows Audio control is unavailable")?,
    );
    let mut config = [0u64; 1024];
    let ptr = config.as_mut_ptr().cast::<QUERY_SERVICE_CONFIGW>();
    unsafe { QueryServiceConfigW(audio.0, Some(ptr), size_of_val(&config) as u32, &mut 0) }
        .map_err(|e| e.to_string())?;
    if unsafe { (*ptr).dwStartType } == SERVICE_DISABLED {
        return Err("Windows Audio is disabled in Services.".into());
    }
    let mut s = audio_state(audio.0)?;
    if s.dwCurrentState == SERVICE_RUNNING && s.dwControlsAccepted & SERVICE_ACCEPT_STOP != 0 {
        unsafe { ControlService(audio.0, SERVICE_CONTROL_STOP, &mut s) }
            .map_err(|e| e.to_string())?;
    } else if s.dwCurrentState != SERVICE_STOPPED {
        return Err("Windows Audio is busy or cannot stop.".into());
    }
    let start = Instant::now();
    let mut started = false;
    loop {
        let current = audio_state(audio.0)?.dwCurrentState;
        if current == SERVICE_RUNNING && started {
            return Ok("Windows Audio is running.".into());
        }
        if current == SERVICE_STOPPED && !started {
            if let Err(e) = unsafe { StartServiceW(audio.0, None) }
                && audio_state(audio.0)?.dwCurrentState != SERVICE_RUNNING
            {
                return Err(format!(
                    "Windows Audio did not restart. Start it in Services. {e}"
                ));
            }
            started = true;
        }
        if start.elapsed() >= Duration::from_secs(60) {
            return Err("Check Windows Audio in Services. Restart was not confirmed.".into());
        }
        thread::sleep(Duration::from_millis(250));
    }
}

struct Process(HANDLE);
impl Drop for Process {
    fn drop(&mut self) {
        let _ = unsafe { CloseHandle(self.0) };
    }
}

fn shell_pid() -> Option<u32> {
    unsafe {
        let mut pid = 0;
        let hwnd = GetShellWindow();
        if hwnd.is_invalid() || GetWindowThreadProcessId(hwnd, Some(&mut pid)) == 0 {
            return None;
        }
        (pid != 0).then_some(pid)
    }
}

/// Runs exclusively in the session helper. Verify the shell image and owner on the held process.
pub fn explorer() -> Result<Value, String> {
    const FAILED: &str = "Windows Explorer could not restart. Check the desktop on the PC.";
    super::mirror::available()?;
    let mut buffer = [0u16; 512];
    let n = unsafe { GetSystemWindowsDirectoryW(Some(&mut buffer)) } as usize;
    if n == 0 || n >= buffer.len() {
        return Err(FAILED.into());
    }
    let windows = PathBuf::from(String::from_utf16_lossy(&buffer[..n]));
    let image = windows.join("explorer.exe");
    if !image.is_file() {
        return Err(FAILED.into());
    }
    let old = shell_pid();
    if let Some(pid) = old {
        let h = Process(
            unsafe {
                OpenProcess(
                    PROCESS_QUERY_LIMITED_INFORMATION | PROCESS_TERMINATE | PROCESS_SYNCHRONIZE,
                    false,
                    pid,
                )
            }
            .map_err(|_| FAILED)?,
        );
        let mut len = buffer.len() as u32;
        unsafe {
            QueryFullProcessImageNameW(
                h.0,
                PROCESS_NAME_WIN32,
                PWSTR(buffer.as_mut_ptr()),
                &mut len,
            )
        }
        .map_err(|_| FAILED)?;
        let path = String::from_utf16_lossy(&buffer[..len as usize]);
        if !path.eq_ignore_ascii_case(&image.to_string_lossy())
            || !super::processes::same_user(pid)
            || shell_pid() != old
        {
            return Err(FAILED.into());
        }
        super::mirror::available()?;
        unsafe { TerminateProcess(h.0, 0) }.map_err(|_| FAILED)?;
        if unsafe { WaitForSingleObject(h.0, 1500) } != WAIT_OBJECT_0 {
            return Err(FAILED.into());
        }
    }
    for tick in 0..45 {
        if shell_pid().is_some_and(|pid| Some(pid) != old) {
            return Ok(Value::Null);
        }
        // Windows normally restarts the shell itself. Launch its own copy if it does not.
        if tick == 12 {
            let child = Command::new(&image)
                .current_dir(&windows)
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .spawn()
                .map_err(|_| FAILED)?;
            drop(child);
        }
        thread::sleep(Duration::from_millis(100));
    }
    Err(FAILED.into())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn repair_system_volume_is_only_a_local_drive_letter() {
        assert_eq!(drive_name(r"c:\Windows\System32").as_deref(), Some("C:"));
        for invalid in [
            "",
            r"\\server\share",
            "C:relative",
            "system32",
            r"?:\Windows",
        ] {
            assert_eq!(drive_name(invalid), None);
        }
    }
}
