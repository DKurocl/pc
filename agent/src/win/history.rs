//! The power history from Windows' System event log, what keeps Windows awake, and the devices that may wake it.

use crate::proto::{AwakeHolder, PowerEvent};
use std::os::windows::process::CommandExt;
use windows::Win32::System::EventLog::{
    EVT_HANDLE, EvtClose, EvtNext, EvtQuery, EvtQueryChannelPath, EvtQueryReverseDirection,
    EvtRender, EvtRenderEventXml,
};
use windows::core::HSTRING;

const NO_WINDOW: u32 = 0x0800_0000;

/// The last week's boots, shutdowns, sleeps and wakes, newest first (the service reads the System log).
pub fn events() -> Vec<PowerEvent> {
    let mut out = Vec::new();
    let query = HSTRING::from(crate::history::query());
    let Ok(results) = (unsafe {
        EvtQuery(
            None,
            &HSTRING::from("System"),
            &query,
            EvtQueryChannelPath.0 | EvtQueryReverseDirection.0,
        )
    }) else {
        crate::log("power history: the event log query failed");
        return out;
    };
    let mut handles = [0isize; 32];
    'read: while out.len() < crate::history::MAX_EVENTS {
        let mut got = 0u32;
        if unsafe { EvtNext(results, &mut handles, 1000, 0, &mut got) }.is_err() {
            break;
        }
        for &h in &handles[..got as usize] {
            let e = EVT_HANDLE(h);
            if let Some(xml) = render(e)
                && let Some(ev) = crate::history::event(&xml)
            {
                out.push(ev);
            }
            let _ = unsafe { EvtClose(e) };
            if out.len() >= crate::history::MAX_EVENTS {
                break 'read;
            }
        }
    }
    let _ = unsafe { EvtClose(results) };
    out
}

pub(super) fn render(e: EVT_HANDLE) -> Option<String> {
    let mut used = 0u32;
    let mut count = 0u32;
    // The first call says how big the XML is.
    let _ = unsafe { EvtRender(None, e, EvtRenderEventXml.0, 0, None, &mut used, &mut count) };
    if used == 0 {
        return None;
    }
    let mut buf = vec![0u16; used as usize / 2 + 1];
    unsafe {
        EvtRender(
            None,
            e,
            EvtRenderEventXml.0,
            (buf.len() * 2) as u32,
            Some(buf.as_mut_ptr().cast()),
            &mut used,
            &mut count,
        )
    }
    .ok()?;
    let n = buf.iter().position(|&c| c == 0).unwrap_or(buf.len());
    Some(String::from_utf16_lossy(&buf[..n]))
}

fn powercfg(args: &[&str]) -> String {
    std::process::Command::new("powercfg")
        .args(args)
        .creation_flags(NO_WINDOW)
        .output()
        .map(|o| String::from_utf8_lossy(&o.stdout).into_owned())
        .unwrap_or_default()
}

/// `powercfg /requests` (it needs the service's rights).
pub fn requests() -> Vec<AwakeHolder> {
    crate::history::requests(&powercfg(&["/requests"]))
}

/// The devices armed to wake the PC, and the wired adapter Wake from the phone uses.
pub fn wake_armed() -> (Vec<String>, Option<String>) {
    let list = powercfg(&["/devicequery", "wake_armed"])
        .lines()
        .map(str::trim)
        .filter(|l| !l.is_empty() && !l.eq_ignore_ascii_case("none"))
        .map(String::from)
        .collect();
    let wired = super::net::pick(&super::net::adapters())
        .wired
        .map(|a| a.description);
    (list, wired)
}

pub fn set_wake_device(name: &str, armed: bool) -> Result<(), String> {
    let verb = if armed {
        "/deviceenablewake"
    } else {
        "/devicedisablewake"
    };
    let out = std::process::Command::new("powercfg")
        .args([verb, name])
        .creation_flags(NO_WINDOW)
        .output()
        .map_err(|e| e.to_string())?;
    if out.status.success() {
        Ok(())
    } else {
        Err(String::from_utf8_lossy(&out.stdout).trim().to_string())
    }
}

#[cfg(test)]
mod tests {
    /// On a real Windows: the event log reads (as an ordinary user too), with boots in the last week.
    /// Run by hand: `cargo test --bin pc-agent win::history -- --ignored --nocapture`.
    #[test]
    #[ignore]
    fn reads_the_event_log_and_wake_devices() {
        let events = super::events();
        for e in events.iter().take(12) {
            println!("{e:?}");
        }
        println!("{} events", events.len());
        assert!(!events.is_empty());
        println!("{:?}", super::wake_armed());
    }
}
