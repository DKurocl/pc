//! The PC's power history, wake reasons and what keeps it awake (docs/IDEAS.md 131-133): Windows' System event
//! log and `powercfg /requests`, read on Windows and parsed here, joined with what PC Agent itself did.

use crate::proto::{AwakeHolder, By, PowerEvent, PowerEventKind, TimerAction};
use serde::{Deserialize, Serialize};

/// How far back the history goes.
pub const DAYS: i64 = 7;
/// The most events sent.
pub const MAX_EVENTS: usize = 200;
/// The most own actions kept.
pub const MAX_OWN: usize = 100;
/// An own action explains a sleep or shutdown that Windows logged up to this long after it (the timer's grace).
const MATCH_AFTER: i64 = 180;

/// The event log query: boots, shutdowns, unexpected power loss, sleeps and wakes of the last [`DAYS`].
pub fn query() -> String {
    format!(
        "*[System[(\
         (Provider[@Name='Microsoft-Windows-Kernel-General'] and (EventID=12 or EventID=13)) or \
         (Provider[@Name='Microsoft-Windows-Kernel-Power'] and (EventID=41 or EventID=42 or EventID=107)) or \
         (Provider[@Name='Microsoft-Windows-Power-Troubleshooter'] and EventID=1)\
         ) and TimeCreated[timediff(@SystemTime) <= {}]]]",
        DAYS * 86_400_000
    )
}

/// Something PC Agent did to the PC's power, kept in `power-log.json`.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Own {
    pub at: i64,
    pub action: TimerAction,
    pub by: By,
}

/// Seconds since 1970 from the event log's `SystemTime='2026-12-20T10:00:00.1234567Z'`.
pub fn unix(iso: &str) -> Option<i64> {
    let n = |r: std::ops::Range<usize>| iso.get(r)?.parse::<i64>().ok();
    let (y, m, d) = (n(0..4)?, n(5..7)?, n(8..10)?);
    let (hh, mm, ss) = (n(11..13)?, n(14..16)?, n(17..19)?);
    // Days from the civil date (Howard Hinnant's algorithm).
    let y = if m <= 2 { y - 1 } else { y };
    let era = y.div_euclid(400);
    let yoe = y - era * 400;
    let doy = (153 * (if m > 2 { m - 3 } else { m + 9 }) + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    let days = era * 146_097 + doe - 719_468;
    Some(days * 86_400 + hh * 3600 + mm * 60 + ss)
}

pub(crate) fn attr<'a>(xml: &'a str, tag: &str, name: &str) -> Option<&'a str> {
    let start = xml.find(&format!("<{tag} "))?;
    let rest = &xml[start..];
    let rest = &rest[..rest.find('>')?];
    for q in ['\'', '"'] {
        if let Some(i) = rest.find(&format!("{name}={q}")) {
            let v = &rest[i + name.len() + 2..];
            return Some(&v[..v.find(q)?]);
        }
    }
    None
}

pub(crate) fn element<'a>(xml: &'a str, open: &str, close: &str) -> Option<&'a str> {
    let i = xml.find(open)?;
    let after = &xml[i + open.len()..];
    let after = &after[after.find('>')? + 1..];
    Some(&after[..after.find(close)?])
}

pub(crate) fn data(xml: &str, name: &str) -> Option<String> {
    for q in ['\'', '"'] {
        if let Some(v) = element(xml, &format!("<Data Name={q}{name}{q}"), "</Data>") {
            let v = v
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&amp;", "&");
            let v = v.trim();
            return (!v.is_empty()).then(|| v.to_string());
        }
    }
    None
}

/// One event as Windows renders it to XML; `None` for an event this does not show.
pub fn event(xml: &str) -> Option<PowerEvent> {
    let provider = attr(xml, "Provider", "Name")?;
    let id: u32 = element(xml, "<EventID", "</EventID>")?
        .trim()
        .parse()
        .ok()?;
    let at = unix(attr(xml, "TimeCreated", "SystemTime")?)?;
    let kind = match (provider, id) {
        ("Microsoft-Windows-Kernel-General", 12) => PowerEventKind::Boot,
        ("Microsoft-Windows-Kernel-General", 13) => PowerEventKind::Shutdown,
        ("Microsoft-Windows-Kernel-Power", 41) => PowerEventKind::Crash,
        ("Microsoft-Windows-Kernel-Power", 42) => PowerEventKind::Sleep,
        // Every resume; the troubleshooter's event, when Windows logs one, also says what woke it.
        ("Microsoft-Windows-Kernel-Power", 107) => PowerEventKind::Wake,
        ("Microsoft-Windows-Power-Troubleshooter", 1) => PowerEventKind::Wake,
        _ => return None,
    };
    let source = if kind == PowerEventKind::Wake {
        data(xml, "WakeSourceText")
    } else {
        None
    };
    // The wake event is logged once Windows is up; the moment it woke is in its data.
    let at = match (kind, data(xml, "WakeTime").as_deref().and_then(unix)) {
        (PowerEventKind::Wake, Some(t)) => t,
        _ => at,
    };
    Some(PowerEvent {
        at,
        kind,
        by: None,
        source,
    })
}

/// Two wake events this close are one wake.
const SAME_WAKE: i64 = 120;

/// Newest first, with what PC Agent did joined to the sleep or shutdown it caused.
pub fn join(mut events: Vec<PowerEvent>, own: &[Own]) -> Vec<PowerEvent> {
    events.sort_by_key(|e| std::cmp::Reverse(e.at));
    events.dedup_by(|a, b| a.at == b.at && a.kind == b.kind);
    // One wake logged twice (the resume and the troubleshooter): keep the one that says what woke it.
    let mut i = 0;
    while i < events.len() {
        let near = (i + 1..events.len())
            .take_while(|&j| events[i].at - events[j].at <= SAME_WAKE)
            .find(|&j| {
                events[i].kind == PowerEventKind::Wake && events[j].kind == PowerEventKind::Wake
            });
        match near {
            Some(j) => {
                let drop = if events[i].source.is_some() { j } else { i };
                events.remove(drop);
            }
            None => i += 1,
        }
    }
    events.truncate(MAX_EVENTS);
    for e in &mut events {
        let wanted = match e.kind {
            PowerEventKind::Sleep => &[TimerAction::Sleep][..],
            PowerEventKind::Shutdown => &[TimerAction::Shutdown, TimerAction::Restart][..],
            _ => continue,
        };
        e.by = own
            .iter()
            .filter(|o| wanted.contains(&o.action) && o.at <= e.at && e.at - o.at <= MATCH_AFTER)
            .max_by_key(|o| o.at)
            .map(|o| o.by);
    }
    events
}

/// `powercfg /requests`: categories are English upper-case words in every language; entries start with `[`, and
/// the line after an entry, when it is neither, is the reason the app gave.
pub fn requests(text: &str) -> Vec<AwakeHolder> {
    const KINDS: [&str; 4] = ["DISPLAY", "SYSTEM", "AWAYMODE", "EXECUTION"];
    let mut out: Vec<AwakeHolder> = Vec::new();
    let mut kind: Option<&str> = None;
    let mut last_was_entry = false;
    for line in text.lines().map(str::trim) {
        if let Some(head) = line.strip_suffix(':')
            && head.chars().all(|c| c.is_ascii_uppercase())
            && !head.is_empty()
        {
            kind = KINDS.contains(&head).then_some(head);
            last_was_entry = false;
            continue;
        }
        let Some(k) = kind else { continue };
        if let Some(rest) = line.strip_prefix('[') {
            let Some((what, who)) = rest.split_once(']') else {
                continue;
            };
            let who = who.trim();
            let who = if what == "PROCESS" || what == "SERVICE" {
                who.rsplit('\\').next().unwrap_or(who)
            } else {
                who
            };
            out.push(AwakeHolder {
                kind: k.to_ascii_lowercase(),
                who: who.to_string(),
                reason: None,
            });
            last_was_entry = true;
        } else if last_was_entry && !line.is_empty() {
            if let Some(r) = out.last_mut() {
                r.reason = Some(line.to_string());
            }
            last_was_entry = false;
        } else {
            last_was_entry = false;
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    const BOOT: &str = "<Event xmlns='http://schemas.microsoft.com/win/2004/08/events/event'><System><Provider Name='Microsoft-Windows-Kernel-General' Guid='{a68ca8b7-004f-d7b6-a698-07e2de0f1f5d}'/><EventID>12</EventID><Version>2</Version><TimeCreated SystemTime='2026-12-20T07:30:05.5000000Z'/></System><EventData><Data Name='MajorVersion'>10</Data></EventData></Event>";
    const WAKE: &str = "<Event xmlns='http://schemas.microsoft.com/win/2004/08/events/event'><System><Provider Name='Microsoft-Windows-Power-Troubleshooter' Guid='{cdc05e28-c449-49c6-b9d2-88cf761644df}'/><EventID Qualifiers='0'>1</EventID><TimeCreated SystemTime='2026-12-20T03:12:40.1000000Z'/></System><EventData><Data Name='SleepTime'>2026-12-19T21:30:02.0000000Z</Data><Data Name='WakeTime'>2026-12-20T03:12:31.0000000Z</Data><Data Name='WakeSourceType'>3</Data><Data Name='WakeSourceText'>Realtek PCIe 2.5GbE Family Controller &amp; more</Data></EventData></Event>";
    const SLEEP: &str = "<Event><System><Provider Name=\"Microsoft-Windows-Kernel-Power\"/><EventID>42</EventID><TimeCreated SystemTime=\"2026-12-19T21:30:01.9Z\"/></System></Event>";
    const RESUME: &str = "<Event><System><Provider Name='Microsoft-Windows-Kernel-Power' Guid='{331c3b3a-2005-44c2-ac5e-77220c37d6b4}'/><EventID>107</EventID><TimeCreated SystemTime='2026-12-20T03:12:33.2Z'/></System></Event>";
    const OTHER: &str = "<Event><System><Provider Name='Microsoft-Windows-Kernel-Power'/><EventID>109</EventID><TimeCreated SystemTime='2026-12-19T21:30:01Z'/></System></Event>";

    #[test]
    fn times_from_the_event_log() {
        assert_eq!(unix("1970-01-01T00:00:00Z"), Some(0));
        assert_eq!(unix("2026-12-18T18:00:00.0000000Z"), Some(1_797_616_800));
        assert_eq!(unix("2024-02-29T12:00:00Z"), Some(1_709_208_000));
        assert_eq!(unix("garbage"), None);
    }

    #[test]
    fn events_are_read_from_their_xml() {
        let boot = event(BOOT).unwrap();
        assert_eq!(
            (boot.kind, boot.at, boot.source),
            (
                PowerEventKind::Boot,
                unix("2026-12-20T07:30:05Z").unwrap(),
                None
            )
        );
        let wake = event(WAKE).unwrap();
        assert_eq!(wake.kind, PowerEventKind::Wake);
        assert_eq!(wake.at, unix("2026-12-20T03:12:31Z").unwrap());
        assert_eq!(
            wake.source.as_deref(),
            Some("Realtek PCIe 2.5GbE Family Controller & more")
        );
        assert_eq!(event(SLEEP).unwrap().kind, PowerEventKind::Sleep);
        assert_eq!(event(OTHER), None);
    }

    #[test]
    fn own_actions_explain_what_followed_them() {
        let sleep = event(SLEEP).unwrap();
        let events = vec![
            event(BOOT).unwrap(),
            sleep.clone(),
            event(WAKE).unwrap(),
            sleep.clone(),
        ];
        let own = [
            Own {
                at: sleep.at - 400,
                action: TimerAction::Sleep,
                by: By::Phone,
            },
            Own {
                at: sleep.at - 60,
                action: TimerAction::Sleep,
                by: By::Schedule,
            },
            Own {
                at: sleep.at - 30,
                action: TimerAction::Shutdown,
                by: By::Phone,
            },
        ];
        let joined = join(events, &own);
        assert_eq!(
            joined.iter().map(|e| e.kind).collect::<Vec<_>>(),
            [
                PowerEventKind::Boot,
                PowerEventKind::Wake,
                PowerEventKind::Sleep
            ]
        );
        assert_eq!(joined[2].by, Some(By::Schedule));
        assert_eq!(joined[0].by, None);
        assert_eq!(join(vec![sleep], &own[..1])[0].by, None);
    }

    #[test]
    fn a_wake_logged_twice_is_one_wake_with_its_source() {
        let resume = event(RESUME).unwrap();
        assert_eq!(
            (resume.kind, resume.source.clone()),
            (PowerEventKind::Wake, None)
        );
        let wake = event(WAKE).unwrap();
        let later = PowerEvent {
            at: resume.at + 86_400,
            ..resume.clone()
        };
        let joined = join(vec![resume, wake.clone(), later.clone()], &[]);
        assert_eq!(joined, [later, wake]);
    }

    #[test]
    fn requests_from_powercfg_in_any_language() {
        let text = "DISPLAY:\r\n[PROCESS] \\Device\\HarddiskVolume3\\Program Files\\Google\\Chrome\\Application\\chrome.exe\r\nVideo Wake Lock\r\n\r\nSYSTEM:\r\n[DRIVER] Realtek High Definition Audio (HDAUDIO\\FUNC_01&VEN_10EC)\r\nПотік аудіо використовується.\r\n[SERVICE] \\Device\\HarddiskVolume3\\Windows\\System32\\svchost.exe (wuauserv)\r\n\r\nAWAYMODE:\r\nНемає.\r\n\r\nEXECUTION:\r\nНемає.\r\n\r\nPERFBOOST:\r\n[PROCESS] x.exe\r\n\r\nACTIVELOCKSCREEN:\r\nНемає.\r\n";
        let r = requests(text);
        assert_eq!(r.len(), 3);
        assert_eq!(
            (
                r[0].kind.as_str(),
                r[0].who.as_str(),
                r[0].reason.as_deref()
            ),
            ("display", "chrome.exe", Some("Video Wake Lock"))
        );
        assert_eq!(r[1].kind, "system");
        assert_eq!(
            r[1].who,
            "Realtek High Definition Audio (HDAUDIO\\FUNC_01&VEN_10EC)"
        );
        assert_eq!(
            r[1].reason.as_deref(),
            Some("Потік аудіо використовується.")
        );
        assert_eq!(
            (r[2].who.as_str(), r[2].reason.as_deref()),
            ("svchost.exe (wuauserv)", None)
        );
        assert!(requests("DISPLAY:\nNone.\n").is_empty());
    }
}
