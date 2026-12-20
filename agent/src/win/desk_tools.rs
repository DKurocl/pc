//! User session only. Omni controls are limited to currently advertised options.
use serde_json::{Value, json};
use std::{
    fs::OpenOptions,
    io::{BufRead, BufReader, Read, Write},
    os::windows::{fs::OpenOptionsExt, io::AsRawHandle},
    sync::atomic::{AtomicBool, Ordering},
    time::Duration,
};
use windows::Win32::{Foundation::HANDLE, System::Pipes::GetNamedPipeServerProcessId};

const OFF: &str = "Omni is unavailable";
static BUSY: AtomicBool = AtomicBool::new(false);

fn exchange(request: &Value) -> Result<Value, String> {
    let mut f = OpenOptions::new()
        .read(true)
        .write(true)
        .security_qos_flags(0x10000)
        .open(r"\\.\pipe\omni-bridge")
        .map_err(|_| OFF)?;
    let mut pid = 0;
    unsafe { GetNamedPipeServerProcessId(HANDLE(f.as_raw_handle()), &mut pid) }.map_err(|_| OFF)?;
    if !super::processes::same_user(pid) {
        return Err(OFF.into());
    }
    writeln!(f, "{request}").map_err(|_| OFF)?;
    let mut line = String::new();
    BufReader::new(f.take(65536))
        .read_line(&mut line)
        .map_err(|_| OFF)?;
    if !line.ends_with('\n') {
        return Err(OFF.into());
    }
    serde_json::from_str(&line).map_err(|_| OFF.into())
}

fn accepts(state: &Value, r: &Value) -> bool {
    let Some(group) = r["group"].as_str() else {
        return false;
    };
    matches!(group, "lighting" | "fans")
        && r["action"] == "set"
        && r["value"]
            .as_str()
            .is_some_and(|v| !v.is_empty() && v.len() <= 128)
        && state[group]["choices"]
            .as_array()
            .is_some_and(|a| a.contains(&r["value"]))
}

fn omni(change: Option<Value>) -> Result<Value, String> {
    if BUSY.swap(true, Ordering::AcqRel) {
        return Err(OFF.into());
    }
    let (send, recv) = std::sync::mpsc::channel();
    std::thread::spawn(move || {
        let state = json!({"action":"state"});
        let result = exchange(&state).and_then(|v| {
            let Some(r) = change else { return Ok(v) };
            if !accepts(&v, &r) {
                return Err("Refresh the available presets".into());
            }
            let reply = exchange(&json!({"action":"set","group":r["group"],"value":r["value"]}))?;
            if reply["ok"] != true {
                return Err("Omni declined the change".into());
            }
            exchange(&state)
        });
        BUSY.store(false, Ordering::Release);
        let _ = send.send(result);
    });
    recv.recv_timeout(Duration::from_secs(3)).map_err(|_| OFF)?
}

fn settings(page: &str) -> Option<&'static str> {
    match page {
        "update" => Some("ms-settings:windowsupdate"),
        "history" => Some("ms-settings:windowsupdate-history"),
        "drivers" => Some("ms-settings:windowsupdate-optionalupdates"),
        "notifications" => Some("ms-settings:notifications"),
        "focus" => Some("ms-settings:quiethours"),
        _ => None,
    }
}

fn theme(light: bool) -> Result<(), String> {
    use super::{pcwstr, wide};
    use windows::Win32::Foundation::{LPARAM, WPARAM};
    use windows::Win32::System::Registry::{HKEY_CURRENT_USER, REG_DWORD, RegSetKeyValueW};
    use windows::Win32::UI::WindowsAndMessaging::{
        HWND_BROADCAST, SendNotifyMessageW, WM_SETTINGCHANGE,
    };
    let key = wide(r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize");
    let mode = u32::from(light);
    for name in ["AppsUseLightTheme", "SystemUsesLightTheme"] {
        unsafe {
            RegSetKeyValueW(
                HKEY_CURRENT_USER,
                pcwstr(&key),
                pcwstr(&wide(name)),
                REG_DWORD.0,
                Some(std::ptr::from_ref(&mode).cast()),
                4,
            )
        }
        .ok()
        .map_err(|e| e.to_string())?;
    }
    let _ = unsafe { SendNotifyMessageW(HWND_BROADCAST, WM_SETTINGCHANGE, WPARAM(0), LPARAM(0)) };
    Ok(())
}

pub fn request(args: Value) -> Result<Value, String> {
    let state = match args["action"].as_str() {
        None => omni(None).ok(),
        Some("set") => Some(omni(Some(args))?),
        Some("settings") => {
            let page = settings(args["page"].as_str().unwrap_or_default())
                .ok_or("Unknown settings page")?;
            super::launch::open(page)?;
            omni(None).ok()
        }
        Some("notifications") => return super::game_tools::mode::notifications(&args),
        Some("theme") => {
            theme(args["light"].as_bool().ok_or("Choose a theme")?)?;
            omni(None).ok()
        }
        Some("cleanInput" | "pointerDemo") => {
            super::input_tools::start(&args)?;
            None
        }
        Some("cursor") => {
            use windows::Win32::UI::WindowsAndMessaging::{
                GetSystemMetrics, SM_CXSCREEN, SM_CYSCREEN, SetCursorPos,
            };
            unsafe {
                SetCursorPos(
                    GetSystemMetrics(SM_CXSCREEN) / 2,
                    GetSystemMetrics(SM_CYSCREEN) / 2,
                )
            }
            .map_err(|e| e.to_string())?;
            omni(None).ok()
        }
        _ => return Err("Unknown desktop action".into()),
    };
    let adapters = super::net::adapters()
        .into_iter()
        .map(|a| {
            json!({
                "name":a.friendly,"up":a.up,"gateway":a.has_gateway,
                "addresses":a.ipv4.iter().map(|(ip,p)|format!("{ip}/{p}")).collect::<Vec<_>>()
            })
        })
        .collect::<Vec<_>>();
    Ok(json!({"adapters":adapters,"omni":state,"inputTool":super::input_tools::last()}))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn presets_must_be_advertised() {
        assert_eq!(settings("update"), Some("ms-settings:windowsupdate"));
        assert!(settings("file:///").is_none());
        let state: Value = serde_json::from_str(include_str!(
            "../../../protocol/fixtures/omni-bridge/state.json"
        ))
        .unwrap();
        let mut set: Value = serde_json::from_str(include_str!(
            "../../../protocol/fixtures/omni-bridge/set.json"
        ))
        .unwrap();
        assert!(accepts(&state, &set));
        set["group"] = json!("fans");
        assert!(!accepts(&state, &set));
        assert!(!accepts(&Value::Null, &set));
    }
}
