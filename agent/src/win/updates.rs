//! Local Windows Update Agent metadata only. No online searches, automatic service upgrades,
//! downloads, installation, driver changes or changes to Windows Update settings.
use serde_json::{Value, json};
use std::sync::Mutex;
use windows::Win32::Foundation::VARIANT_FALSE;
use windows::Win32::System::Com::{
    CLSCTX_INPROC_SERVER, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx, CoUninitialize,
};
use windows::Win32::System::UpdateAgent::{
    ISystemInformation, IUpdateSearcher, IUpdateSession, SystemInformation, UpdateSession,
    orcSucceeded, uoUninstallation, utDriver,
};
use windows::core::BSTR;

static QUERY: Mutex<()> = Mutex::new(());
const UNAVAILABLE: &str = "Windows Update is unavailable";

fn label(value: &BSTR) -> String {
    String::from_utf16_lossy(value)
        .trim()
        .chars()
        .take(240)
        .collect()
}

fn timestamp(date: f64) -> Option<i64> {
    // Automation DATE uses 1899-12-30. Ignore a missing or invalid time.
    (25_569.0..100_000.0)
        .contains(&date)
        .then(|| ((date - 25_569.0) * 86_400.0).round() as i64)
}

fn recent(searcher: &IUpdateSearcher) -> Option<Vec<Value>> {
    unsafe {
        let count = searcher.GetTotalHistoryCount().ok()?.clamp(0, 10);
        if count == 0 {
            return Some(Vec::new());
        }
        let list = searcher.QueryHistory(0, count).ok()?;
        let mut rows = Vec::new();
        for i in 0..list.Count().ok()?.min(count) {
            let entry = list.get_Item(i).ok()?;
            let title = label(&entry.Title().ok()?);
            let at = entry.Date().ok().and_then(timestamp);
            let removed = entry.Operation().ok()? == uoUninstallation;
            let result = entry.ResultCode().ok()?.0;
            rows.push(json!({"title":title, "at":at, "removed":removed, "result":result}));
        }
        Some(rows)
    }
}

fn pending(searcher: &IUpdateSearcher) -> Option<Value> {
    unsafe {
        // These properties apply only to this searcher. Refuse to search if either cannot be verified.
        searcher.SetOnline(VARIANT_FALSE).ok()?;
        searcher
            .SetCanAutomaticallyUpgradeService(VARIANT_FALSE)
            .ok()?;
        if searcher.Online().ok()?.0 != 0 || searcher.CanAutomaticallyUpgradeService().ok()?.0 != 0
        {
            return None;
        }
        let result = searcher
            .Search(&BSTR::from("IsInstalled=0 and IsHidden=0"))
            .ok()?;
        if result.ResultCode().ok()? != orcSucceeded {
            return None;
        }
        let list = result.Updates().ok()?;
        let count = list.Count().ok()?.max(0);
        let mut rows = Vec::new();
        for i in 0..count.min(40) {
            let item = list.get_Item(i).ok()?;
            let title = label(&item.Title().ok()?);
            let driver = item.Type().ok()? == utDriver;
            let downloaded = item.IsDownloaded().ok().map(|b| b.0 != 0);
            rows.push(json!({"title":title, "driver":driver, "downloaded":downloaded}));
        }
        Some(json!({"count":count, "items":rows}))
    }
}

fn restart_flag() -> Option<bool> {
    unsafe {
        CoCreateInstance::<_, ISystemInformation>(&SystemInformation, None, CLSCTX_INPROC_SERVER)
            .and_then(|info| info.RebootRequired())
            .ok()
            .map(|b| b.0 != 0)
    }
}

// Only the reboot flag. Never search the catalog from the monitoring loop.
pub fn restart_required() -> Option<bool> {
    unsafe { CoInitializeEx(None, COINIT_MULTITHREADED).ok() }.ok()?;
    let required = restart_flag();
    unsafe { CoUninitialize() };
    required
}

fn report() -> Result<Value, String> {
    unsafe {
        let reboot = restart_flag();
        let session: IUpdateSession = CoCreateInstance(&UpdateSession, None, CLSCTX_INPROC_SERVER)
            .map_err(|_| UNAVAILABLE)?;
        let searcher = session.CreateUpdateSearcher().map_err(|_| UNAVAILABLE)?;
        let history = recent(&searcher);
        let catalog = pending(&searcher);
        Ok(json!({"at":super::now_unix(), "reboot":reboot, "history":history, "catalog":catalog}))
    }
}

pub fn read() -> Result<Value, String> {
    let _guard = QUERY
        .try_lock()
        .map_err(|_| "Windows Update is busy. Try again shortly.")?;
    unsafe { CoInitializeEx(None, COINIT_MULTITHREADED).ok() }.map_err(|_| UNAVAILABLE)?;
    let result = report();
    unsafe { CoUninitialize() };
    result
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::agent::tests::rig;

    #[test]
    fn updates_require_a_pair_and_have_no_write_route() {
        let r = rig();
        assert_eq!(r.send("GET", "/v1/updates", None, "").status, 401);
        let response = r.ok("GET", "/v1/updates", "");
        assert_eq!(response.status, 200);
        let value: Value = serde_json::from_slice(&response.body).unwrap();
        assert_eq!(value["catalog"]["items"][1]["driver"], true);
        assert_eq!(value["history"][0]["result"], 2);
        assert!(r.ok("POST", "/v1/updates", "").status >= 400);
    }

    #[test]
    fn updates_have_bounded_titles_and_valid_dates() {
        assert_eq!(timestamp(25_570.5), Some(129_600));
        assert_eq!(timestamp(f64::NAN), None);
        assert_eq!(timestamp(0.0), None);
        assert_eq!(label(&BSTR::from("  Example update  ")), "Example update");
    }
}
