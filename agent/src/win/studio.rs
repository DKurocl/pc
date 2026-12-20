//! Narrow controls for visible Discord and OBS windows, plus an existing local qBittorrent 5 WebUI.
//! No shortcuts aimed at whichever app has focus, no user-provided addresses and no credentials.
use super::{mirror, pcwstr, wide, window};
use aws_lc_rs::digest::{SHA256, digest};
use serde_json::{Value, json};
use std::{
    ffi::c_void,
    ptr::{null, null_mut},
    time::{Duration, Instant},
};
use windows::Win32::{
    Networking::WinHttp::*,
    System::{Com::*, Variant::VARIANT},
    UI::Accessibility::*,
};
use windows::core::w;

const STALE: &str = "The control changed. Refresh and try again.";
const LOCAL: &str = "Could not reach qBittorrent 5 on this PC at 127.0.0.1:8080.";
const CONTROLS: &str =
    "Show the app window on the PC and refresh. Windows needs access to its controls.";

fn id(key: &str) -> String {
    crate::proto::hex(&digest(&SHA256, key.as_bytes()).as_ref()[..8])
}

struct Http(*mut c_void);
impl Http {
    fn checked(handle: *mut c_void) -> Result<Self, String> {
        if handle.is_null() {
            Err(LOCAL.into())
        } else {
            Ok(Self(handle))
        }
    }
}
impl Drop for Http {
    fn drop(&mut self) {
        unsafe {
            let _ = WinHttpCloseHandle(self.0);
        }
    }
}

fn local(path: &str, hash: Option<&str>) -> Result<Vec<u8>, String> {
    let start = Instant::now();
    unsafe {
        let session = Http::checked(WinHttpOpen(
            w!("PC Agent"),
            WINHTTP_ACCESS_TYPE_NO_PROXY,
            None,
            None,
            0,
        ))?;
        WinHttpSetTimeouts(session.0, 500, 500, 500, 900).map_err(|_| LOCAL)?;
        let connection = Http::checked(WinHttpConnect(session.0, w!("127.0.0.1"), 8080, 0))?;
        let verb = if hash.is_some() {
            w!("POST")
        } else {
            w!("GET")
        };
        let request = Http::checked(WinHttpOpenRequest(
            connection.0,
            verb,
            pcwstr(&wide(path)),
            None,
            w!("http://127.0.0.1:8080/"),
            null(),
            WINHTTP_OPEN_REQUEST_FLAGS(0),
        ))?;
        let disabled =
            WINHTTP_DISABLE_REDIRECTS | WINHTTP_DISABLE_COOKIES | WINHTTP_DISABLE_AUTHENTICATION;
        WinHttpSetOption(
            Some(request.0),
            WINHTTP_OPTION_DISABLE_FEATURE,
            Some(&disabled.to_ne_bytes()),
        )
        .map_err(|_| LOCAL)?;
        let headers: Vec<u16> = "Content-Type: application/x-www-form-urlencoded\r\n"
            .encode_utf16()
            .collect();
        let body = hash.map(|h| format!("hashes={h}")).unwrap_or_default();
        let len = body.len() as u32;
        WinHttpSendRequest(
            request.0,
            hash.map(|_| headers.as_slice()),
            hash.map(|_| body.as_ptr().cast()),
            len,
            len,
            0,
        )
        .map_err(|_| LOCAL)?;
        WinHttpReceiveResponse(request.0, null_mut()).map_err(|_| LOCAL)?;
        let mut status = 0u32;
        WinHttpQueryHeaders(
            request.0,
            WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
            None,
            Some((&raw mut status).cast()),
            &mut 4,
            null_mut(),
        )
        .map_err(|_| LOCAL)?;
        if status == 401 || status == 403 {
            return Err("qBittorrent requires authorization. PC Agent does not sign in.".into());
        }
        if status != 200 {
            return Err(LOCAL.into());
        }
        let mut data = vec![];
        let mut chunk = [0u8; 16384];
        while start.elapsed() < Duration::from_secs(2) && data.len() <= 1024 * 1024 {
            let mut count = 0;
            WinHttpReadData(
                request.0,
                chunk.as_mut_ptr().cast(),
                chunk.len() as u32,
                &mut count,
            )
            .map_err(|_| LOCAL)?;
            if count == 0 {
                return Ok(data);
            }
            data.extend_from_slice(&chunk[..count as usize]);
        }
        Err(LOCAL.into())
    }
}

fn transfer(item: &Value) -> Option<(Value, &str)> {
    let hash = item["hash"].as_str()?;
    if !matches!(hash.len(), 40 | 64) || !hash.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    let name: String = item["name"].as_str()?.chars().take(256).collect();
    let state = item["state"].as_str()?;
    let (label, action) = match state {
        "stoppedDL" | "stoppedUP" => ("Stopped", Some("start")),
        "downloading" | "forcedDL" | "metaDL" | "forcedMetaDL" => ("Downloading", Some("stop")),
        "stalledDL" | "stalledUP" => ("Stalled", Some("stop")),
        "uploading" | "forcedUP" => ("Seeding", Some("stop")),
        "queuedDL" | "queuedUP" => ("Queued", Some("stop")),
        "missingFiles" => ("Missing files", None),
        "error" => ("Error", None),
        _ => ("Busy", None),
    };
    let progress = (item["progress"].as_f64()?.clamp(0.0, 1.0) * 100.0).floor() as u32;
    Some((
        json!({"id":id(&format!("qbt/{hash}/{name}")),"name":name,"action":action,
        "detail":format!("{label} · {progress}%"),"down":item["dlspeed"].as_u64().unwrap_or(0),
        "up":item["upspeed"].as_u64().unwrap_or(0)}),
        hash,
    ))
}

fn torrents(args: &Value) -> Result<Vec<Value>, String> {
    let version = local("/api/v2/app/version", None)?;
    if version.len() > 32 || !version.starts_with(b"v5.") {
        return Err(LOCAL.into());
    }
    let info = local(
        "/api/v2/torrents/info?limit=100&sort=added_on&reverse=true",
        None,
    )?;
    let list: Vec<Value> = serde_json::from_slice(&info).map_err(|_| LOCAL)?;
    let mut out = vec![];
    for (row, hash) in list.iter().take(100).filter_map(transfer) {
        if row["id"] == args["id"] {
            if row["action"] != args["action"] {
                return Err(STALE.into());
            }
            let path = match args["action"].as_str() {
                Some("start") => "/api/v2/torrents/start",
                Some("stop") => "/api/v2/torrents/stop",
                _ => return Err(STALE.into()),
            };
            mirror::available()?;
            local(path, Some(hash))?;
            return Ok(vec![]);
        }
        out.push(row);
    }
    if args.get("id").is_some() {
        return Err(STALE.into());
    }
    Ok(out)
}

pub(super) fn elements(
    api: &IUIAutomation,
    root: &IUIAutomationElement,
    kind: UIA_CONTROLTYPE_ID,
) -> Vec<IUIAutomationElement> {
    unsafe {
        let Ok(condition) =
            api.CreatePropertyCondition(UIA_ControlTypePropertyId, &VARIANT::from(kind.0))
        else {
            return vec![];
        };
        let Ok(list) = root.FindAll(TreeScope_Descendants, &condition) else {
            return vec![];
        };
        (0..list.Length().unwrap_or(0).min(768))
            .filter_map(|i| list.GetElement(i).ok())
            .collect()
    }
}

pub(super) fn label(e: &IUIAutomationElement) -> String {
    unsafe {
        e.CurrentName()
            .map(|v| String::from_utf16_lossy(&v))
            .unwrap_or_default()
    }
}

pub(super) fn available(e: &IUIAutomationElement, pid: u32) -> bool {
    unsafe {
        e.CurrentProcessId().ok() == Some(pid as i32)
            && e.CurrentIsEnabled().is_ok_and(|v| v.as_bool())
            && e.CurrentIsOffscreen().is_ok_and(|v| !v.as_bool())
    }
}

enum Button {
    Press(IUIAutomationInvokePattern),
    Toggle(IUIAutomationTogglePattern),
    Scene(IUIAutomationSelectionItemPattern),
    Selected,
}

fn button(e: &IUIAutomationElement) -> Option<Button> {
    unsafe {
        e.GetCurrentPatternAs(UIA_InvokePatternId)
            .ok()
            .map(Button::Press)
            .or_else(|| {
                e.GetCurrentPatternAs(UIA_TogglePatternId)
                    .ok()
                    .map(Button::Toggle)
            })
    }
}

struct Choice {
    element: IUIAutomationElement,
    button: Button,
    source: String,
    name: String,
    key: &'static str,
    action: &'static str,
}

fn command(app: &str, label: &str) -> Option<(&'static str, &'static str, &'static str)> {
    Some(match (app, label) {
        ("discord", "Mute" | "Вимкнути мікрофон") => ("mic", "mute", "Microphone"),
        ("discord", "Unmute" | "Увімкнути мікрофон") => {
            ("mic", "unmute", "Microphone")
        }
        ("discord", "Deafen" | "Вимкнути звук") => ("headset", "deafen", "Headphones"),
        ("discord", "Undeafen" | "Увімкнути звук") => {
            ("headset", "undeafen", "Headphones")
        }
        ("discord", "Disconnect" | "Leave Call" | "Від'єднатися" | "Відключитися") => {
            ("voice", "leave", "Voice call")
        }
        ("obs", "Start Recording" | "Почати записування") => {
            ("recording", "record", "Recording")
        }
        ("obs", "Stop Recording" | "Зупинити записування") => {
            ("recording", "endRecord", "Recording")
        }
        ("obs", "Start Streaming" | "Почати трансляцію") => {
            ("stream", "goLive", "Live stream")
        }
        ("obs", "Stop Streaming" | "Зупинити трансляцію") => {
            ("stream", "endLive", "Live stream")
        }
        _ => return None,
    })
}

fn scenes(api: &IUIAutomation, root: &IUIAutomationElement, pid: u32) -> Vec<Choice> {
    let mut out = vec![];
    for list in elements(api, root, UIA_ListControlTypeId) {
        let widget = unsafe {
            list.CurrentAutomationId()
                .map(|id| String::from_utf16_lossy(&id))
                .unwrap_or_default()
        };
        if !matches!(label(&list).as_str(), "Scenes" | "Сцени")
            && widget.rsplit('.').next() != Some("scenes")
        {
            continue;
        }
        for e in elements(api, &list, UIA_ListItemControlTypeId)
            .into_iter()
            .take(100)
        {
            let name = label(&e);
            if name.is_empty() || name.len() > 512 || !available(&e, pid) {
                continue;
            }
            let Ok(select) = (unsafe {
                e.GetCurrentPatternAs::<IUIAutomationSelectionItemPattern>(
                    UIA_SelectionItemPatternId,
                )
            }) else {
                continue;
            };
            let Ok(selected) = (unsafe { select.CurrentIsSelected() }) else {
                continue;
            };
            let button = if selected.as_bool() {
                Button::Selected
            } else {
                Button::Scene(select)
            };
            out.push(Choice {
                element: e,
                button,
                source: name.clone(),
                name,
                key: "scene",
                action: "scene",
            });
        }
    }
    out
}

fn controls(app: &str, args: &Value) -> Result<Vec<Value>, String> {
    let api: IUIAutomation =
        unsafe { CoCreateInstance(&CUIAutomation8, None, CLSCTX_INPROC_SERVER) }
            .map_err(|_| CONTROLS)?;
    let mut out = vec![];
    let windows = window::studio_windows(app)?;
    if windows.is_empty() {
        return Err(CONTROLS.into());
    }
    let began = Instant::now();
    for (hwnd, pid, window_id) in windows.into_iter().take(4) {
        let Ok(root) = (unsafe { api.ElementFromHandle(hwnd) }) else {
            continue;
        };
        let mut buttons = elements(&api, &root, UIA_ButtonControlTypeId);
        if buttons.is_empty() && app == "discord" {
            // Chromium may initialise accessibility only after the first query.
            std::thread::sleep(Duration::from_millis(400));
            buttons = elements(&api, &root, UIA_ButtonControlTypeId);
        }
        let mut choices = vec![];
        for e in buttons {
            let source = label(&e);
            let Some((key, action, name)) = command(app, &source) else {
                continue;
            };
            if !available(&e, pid) {
                continue;
            }
            let Some(button) = button(&e) else { continue };
            if app == "discord" && key != "voice" && !matches!(button, Button::Toggle(_)) {
                continue;
            }
            choices.push(Choice {
                element: e,
                button,
                source,
                key,
                action,
                name: name.to_string(),
            });
        }
        if app == "obs" {
            choices.extend(scenes(&api, &root, pid));
        }
        if app == "discord" && !choices.iter().any(|c| c.key == "mic" || c.key == "headset") {
            continue;
        }
        for c in &choices {
            if choices
                .iter()
                .filter(|other| c.key == other.key && c.name == other.name)
                .count()
                != 1
            {
                continue;
            }
            let uid = id(&format!("{window_id}/{app}/{}/{}", c.key, c.name));
            if args["id"] == uid {
                if args["action"] != c.action
                    || began.elapsed() > Duration::from_secs(6)
                    || label(&c.element) != c.source
                    || !available(&c.element, pid)
                {
                    return Err(STALE.into());
                }
                mirror::available()?;
                unsafe {
                    match &c.button {
                        Button::Press(p) => p.Invoke(),
                        Button::Toggle(t) => t.Toggle(),
                        Button::Scene(s) => s.Select(),
                        Button::Selected => return Err(STALE.into()),
                    }
                    .map_err(|_| "The app did not accept this change")?;
                }
                return Ok(vec![]);
            }
            let selected = matches!(c.button, Button::Selected);
            out.push(json!({"id":uid,"name":c.name,"scene":c.key=="scene","action":(!selected).then_some(c.action)}));
        }
    }
    if args.get("id").is_some() {
        return Err(STALE.into());
    }
    if out.is_empty() {
        return Err(CONTROLS.into());
    }
    Ok(out)
}

pub fn request(app: &str, args: &Value) -> Result<Value, String> {
    mirror::available()?;
    let items = match app {
        "qbt" => torrents(args)?,
        "discord" | "obs" => unsafe {
            CoInitializeEx(None, COINIT_MULTITHREADED)
                .ok()
                .map_err(|_| CONTROLS)?;
            let result = controls(app, args);
            CoUninitialize();
            result?
        },
        _ => return Err(STALE.into()),
    };
    mirror::available()?;
    Ok(json!({"items":items}))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn studio_commands_are_app_specific() {
        assert_eq!(command("discord", "Disconnect").unwrap().1, "leave");
        assert_eq!(command("obs", "Почати записування").unwrap().1, "record");
        assert_eq!(command("obs", "Start Streaming").unwrap().1, "goLive");
        assert!(command("discord", "Start Streaming").is_none());
        assert!(command("obs", "Stop Streaming (discard delay)").is_none());
        assert!(command("obs", "Mute").is_none());
    }

    #[test]
    fn studio_transfer_hides_paths_and_validates_hashes() {
        let mut item = json!({"hash":"a".repeat(40),"name":"Linux","save_path":"private","state":"stoppedDL","progress":0.549});
        let (row, _) = transfer(&item).unwrap();
        assert!(!row.to_string().contains("private"));
        assert_eq!(row["detail"], "Stopped · 54%");
        assert_eq!(row["action"], "start");
        item["state"] = json!("uploading");
        assert_eq!(transfer(&item).unwrap().0["action"], "stop");
        item["state"] = json!("error");
        assert!(transfer(&item).unwrap().0["action"].is_null());
        for key in [
            "all",
            "x&hashes=all",
            "----------------------------------------",
        ] {
            item["hash"] = json!(key);
            assert!(transfer(&item).is_none());
        }
    }

    #[test]
    #[ignore = "Only reads Discord voice controls, requires an open window"]
    fn studio_read_discord() {
        let result = request("discord", &json!({})).unwrap();
        let list = result["items"].as_array().unwrap();
        assert!(list.iter().any(|item| item["name"] == "Microphone"));
        assert!(list.iter().any(|item| item["name"] == "Headphones"));
    }
}
