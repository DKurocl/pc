//! Paired, on-demand System and Application log summaries. Never transmit raw XML, paths, account
//! names, stack traces, command lines, error-report text or memory dumps.
use crate::history::{attr, data, element, unix};
use serde::Serialize;
use serde_json::{Value, json};
use windows::Win32::Foundation::ERROR_NO_MORE_ITEMS;
use windows::Win32::System::EventLog::{
    EVT_HANDLE, EvtClose, EvtNext, EvtQuery, EvtQueryChannelPath, EvtQueryReverseDirection,
};
use windows::core::HSTRING;

const RECENT: &str = "*[System[(Level=1 or Level=2 or Level=3)]]";
const STOPS: &str = "*[System[(Provider[@Name='Microsoft-Windows-WER-SystemErrorReporting'] and EventID=1001) or (Provider[@Name='Microsoft-Windows-Kernel-Power'] and EventID=41)]]";
const CRASHES: &str = "*[System[(Provider[@Name='Application Error'] and EventID=1000) or (Provider[@Name='Application Hang'] and EventID=1002)]]";

#[derive(Serialize)]
struct Entry {
    at: i64,
    id: u32,
    source: String,
    level: u8,
    app: Option<String>,
    module: Option<String>,
    code: Option<u32>,
}

fn leaf(xml: &str, key: &str) -> Option<String> {
    let value = data(xml, key)?;
    let name = value.rsplit(['\\', '/']).next()?.trim();
    if name.is_empty() || name.contains([':', '\r', '\n']) {
        return None;
    }
    Some(name.chars().take(100).collect())
}

fn hex_code(value: &str) -> Option<u32> {
    let token = value.split_whitespace().next()?;
    let digits = token
        .strip_prefix("0x")
        .or_else(|| token.strip_prefix("0X"))
        .unwrap_or(token);
    u32::from_str_radix(digits, 16)
        .ok()
        .filter(|code| *code != 0)
}

fn parse(xml: &str) -> Option<Entry> {
    let source: String = attr(xml, "Provider", "Name")?.chars().take(100).collect();
    let id = element(xml, "<EventID", "</EventID>")?
        .trim()
        .parse()
        .ok()?;
    let level = element(xml, "<Level", "</Level>")?.trim().parse().ok()?;
    let at = unix(attr(xml, "TimeCreated", "SystemTime")?)?;
    let mut app = None;
    let mut module = None;
    let code = match (source.as_str(), id) {
        ("Microsoft-Windows-Kernel-Power", 41) => data(xml, "BugcheckCode")
            .and_then(|value| value.parse::<u32>().ok())
            .filter(|code| *code != 0),
        ("Microsoft-Windows-WER-SystemErrorReporting", 1001) => {
            data(xml, "param1").and_then(|value| hex_code(&value))
        }
        ("Application Error", 1000) => {
            app = leaf(xml, "AppName");
            module = leaf(xml, "ModuleName");
            data(xml, "ExceptionCode").and_then(|value| hex_code(&value))
        }
        ("Application Hang", 1002) => {
            app = leaf(xml, "AppName");
            None
        }
        _ => None,
    };
    Some(Entry {
        at,
        id,
        source,
        level,
        app,
        module,
        code,
    })
}

fn events(channel: &str, filter: &str, n: usize) -> Option<Vec<Entry>> {
    let results = unsafe {
        EvtQuery(
            None,
            &HSTRING::from(channel),
            &HSTRING::from(filter),
            EvtQueryChannelPath.0 | EvtQueryReverseDirection.0,
        )
    }
    .ok()?;
    let mut out = Vec::new();
    let mut complete = true;
    let mut handles = [0isize; 16];
    for _ in 0..n.div_ceil(handles.len()) {
        let mut got = 0u32;
        if let Err(err) = unsafe { EvtNext(results, &mut handles, 1500, 0, &mut got) } {
            complete = err.code() == ERROR_NO_MORE_ITEMS.to_hresult();
            break;
        }
        for &raw in &handles[..got as usize] {
            let event = EVT_HANDLE(raw);
            if out.len() < n
                && let Some(xml) = super::history::render(event)
                && let Some(entry) = parse(&xml)
            {
                out.push(entry);
            }
            let _ = unsafe { EvtClose(event) };
        }
        if got == 0 || out.len() == n {
            break;
        }
    }
    let _ = unsafe { EvtClose(results) };
    complete.then_some(out)
}

pub fn read() -> Value {
    let system = events("System", RECENT, 24);
    let apps = events("Application", RECENT, 24);
    let crashes = events("Application", CRASHES, 5);
    let stops = events("System", STOPS, 16).map(|items| {
        items
            .into_iter()
            .filter(|e| e.code.is_some())
            .take(5)
            .collect::<Vec<_>>()
    });
    json!({"at":super::now_unix(), "system":system, "apps":apps, "stops":stops, "crashes":crashes})
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::agent::tests::rig;

    fn record(source: &str, id: u32, details: &str) -> Entry {
        parse(&format!("<Provider Name='{source}'/><EventID>{id}</EventID><Level>2</Level><TimeCreated SystemTime='2026-01-02T12:34:56Z'/>{details}")).unwrap()
    }

    #[test]
    fn journal_distinguishes_power_loss_and_stop_codes() {
        let power = "Microsoft-Windows-Kernel-Power";
        assert_eq!(
            record(power, 41, "<Data Name='BugcheckCode'>159</Data>").code,
            Some(0x9f)
        );
        assert_eq!(
            record(power, 41, "<Data Name='BugcheckCode'>0</Data>").code,
            None
        );
        let wer = record(
            "Microsoft-Windows-WER-SystemErrorReporting",
            1001,
            "<Data Name='param1'>0x00000124 (0x0023)</Data>",
        );
        assert_eq!(wer.code, Some(0x124));
        assert!(hex_code("0xFFFFFFFFFF").is_none());
    }

    #[test]
    fn journal_excludes_paths_and_unrelated_fields() {
        let entry = record(
            "Application Error",
            1000,
            r"<Data Name='AppName'>C:\Private\Notes.exe</Data><Data Name='ModuleName'>C:\Private\Editor.dll</Data><Data Name='ExceptionCode'>c0000005</Data><Data Name='User'>Private</Data>",
        );
        assert_eq!(entry.app.as_deref(), Some("Notes.exe"));
        assert_eq!(entry.module.as_deref(), Some("Editor.dll"));
        assert_eq!(entry.code, Some(0xc0000005));
        assert!(!serde_json::to_string(&entry).unwrap().contains("Private"));
    }

    #[test]
    fn journal_is_read_only_and_paired() {
        let r = rig();
        assert_eq!(r.send("GET", "/v1/journal", None, "").status, 401);
        assert!(r.ok("POST", "/v1/journal", "").status >= 400);
        let result = r.ok("GET", "/v1/journal", "");
        assert_eq!(result.status, 200);
        let value: Value = serde_json::from_slice(&result.body).unwrap();
        assert_eq!(value["stops"][0]["code"], 159);
        assert_eq!(value["crashes"][0]["code"], 0xc0000005u32);
    }
}
