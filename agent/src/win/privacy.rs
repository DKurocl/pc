//! Read a snapshot of the current user's Windows capability-use records. No capture, handles to
//! microphones or cameras, process inspection, background sampling or changes to permissions.
use serde_json::{Value, json};
use windows::Win32::Foundation::{ERROR_NO_MORE_ITEMS, ERROR_SUCCESS};
use windows::Win32::System::Registry::{
    HKEY, HKEY_CURRENT_USER, KEY_ENUMERATE_SUB_KEYS, KEY_QUERY_VALUE, RRF_RT_REG_QWORD,
    RegCloseKey, RegEnumKeyExW, RegGetValueW, RegOpenKeyExW,
};
use windows::Win32::System::SystemInformation::GetTickCount64;
use windows::core::{HSTRING, PWSTR};

struct Key(HKEY);

impl Drop for Key {
    fn drop(&mut self) {
        let _ = unsafe { RegCloseKey(self.0) };
    }
}

fn open(parent: HKEY, name: &str) -> Option<Key> {
    let mut key = HKEY::default();
    let status = unsafe {
        RegOpenKeyExW(
            parent,
            &HSTRING::from(name),
            None,
            KEY_QUERY_VALUE | KEY_ENUMERATE_SUB_KEYS,
            &mut key,
        )
    };
    if status == ERROR_SUCCESS {
        Some(Key(key))
    } else {
        None
    }
}

fn timestamp(parent: HKEY, app: &str, name: &str) -> Option<u64> {
    let mut value = 0u64;
    let mut size = size_of_val(&value) as u32;
    let result = unsafe {
        RegGetValueW(
            parent,
            &HSTRING::from(app),
            &HSTRING::from(name),
            RRF_RT_REG_QWORD,
            None,
            Some((&mut value as *mut u64).cast()),
            Some(&mut size),
        )
    };
    (result == ERROR_SUCCESS && size == 8).then_some(value)
}

fn active(
    app: &str,
    desktop: bool,
    start: u64,
    stop: u64,
    boot: i64,
    now: i64,
) -> Option<(String, i64)> {
    // ConsentStore desktop identifiers encode paths with '#'. Keep the executable name only.
    let name = if desktop {
        app.rsplit(['#', '\\', '/']).next()?
    } else {
        app.rsplit_once('_').map_or(app, |(name, _)| name)
    };
    let at = (start / 10_000_000) as i64 - 11_644_473_600;
    if stop != 0
        || !(boot..=now).contains(&at)
        || name.is_empty()
        || name.contains(['#', '\\', '/', ':'])
    {
        return None;
    }
    Some((name.chars().take(100).collect(), at))
}

fn entries(
    parent: HKEY,
    desktop: bool,
    boot: i64,
    now: i64,
    out: &mut Vec<(String, i64)>,
) -> Option<()> {
    let mut name = [0u16; 256];
    for index in 0..4096 {
        let mut len = name.len() as u32;
        let status = unsafe {
            RegEnumKeyExW(
                parent,
                index,
                Some(PWSTR(name.as_mut_ptr())),
                &mut len,
                None,
                None,
                None,
                None,
            )
        };
        if status == ERROR_NO_MORE_ITEMS {
            return Some(());
        }
        if status != ERROR_SUCCESS {
            return None;
        }
        let app = String::from_utf16_lossy(&name[..len as usize]);
        if !desktop && app.eq_ignore_ascii_case("NonPackaged") {
            let folder = open(parent, &app)?;
            entries(folder.0, true, boot, now, out)?;
        } else if let Some(start) = timestamp(parent, &app, "LastUsedTimeStart")
            && let Some(stop) = timestamp(parent, &app, "LastUsedTimeStop")
            && let Some(entry) = active(&app, desktop, start, stop, boot, now)
        {
            out.push(entry);
        }
    }
    None
}

fn usage(device: &str, boot: i64, now: i64) -> Option<Vec<Value>> {
    let path = format!(
        r"Software\Microsoft\Windows\CurrentVersion\CapabilityAccessManager\ConsentStore\{device}"
    );
    let key = open(HKEY_CURRENT_USER, &path)?;
    let mut items = Vec::new();
    entries(key.0, false, boot, now, &mut items)?;
    items.sort_by_key(|item| std::cmp::Reverse(item.1));
    Some(
        items
            .into_iter()
            .take(50)
            .map(|(app, since)| json!({"app":app, "since":since}))
            .collect(),
    )
}

pub fn read() -> Result<Value, String> {
    super::mirror::available()?;
    let now = super::now_unix();
    let boot = now - (unsafe { GetTickCount64() } / 1000) as i64 - 1;
    let camera = usage("webcam", boot, now);
    let mic = usage("microphone", boot, now);
    super::mirror::available()?;
    Ok(json!({"at":now, "camera":camera, "mic":mic}))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::agent::{HelperLink, tests::rig};
    use std::sync::Arc;

    struct Snapshot;
    impl HelperLink for Snapshot {
        fn call(&self, op: &str, _: Value) -> Result<Value, String> {
            assert_eq!(op, "privacy");
            Ok(
                serde_json::from_str(include_str!("../../../protocol/fixtures/privacy.json"))
                    .unwrap(),
            )
        }
        fn notify(&self, _: &str, _: Value) {}
    }

    #[test]
    fn privacy_requires_pairing_and_a_helper() {
        let r = rig();
        let url = "/v1/privacy";
        assert_eq!(r.send("GET", url, None, "").status, 401);
        assert_eq!(r.ok("GET", url, "").status, 503);
        r.agent.set_helper(Some(Arc::new(Snapshot)));
        let response = r.ok("GET", url, "");
        assert_eq!(response.status, 200);
        let data: Value = serde_json::from_slice(&response.body).unwrap();
        assert_eq!(data["mic"][0]["app"], "Meeting.exe");
    }

    #[test]
    fn privacy_excludes_prior_boot_inactive_and_paths() {
        let start = 11_644_473_700 * 10_000_000u64;
        let desktop = "C:#Users#Example#Meeting.exe";
        assert_eq!(
            active(desktop, true, start, 0, 70, 110),
            Some(("Meeting.exe".into(), 100))
        );
        assert_eq!(
            active("Example.Camera_publisher", false, start, 0, 90, 105),
            Some(("Example.Camera".into(), 100))
        );
        assert!(active(desktop, true, start, start + 1, 70, 110).is_none());
        assert!(active(desktop, true, start, 0, 101, 110).is_none());
        assert!(active(desktop, true, start, 0, 50, 90).is_none());
        assert!(active(desktop, false, start, 0, 50, 110).is_none());
    }
}
