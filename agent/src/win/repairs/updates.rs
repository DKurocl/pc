//! Only explicitly selected, applicable Windows Update Agent offers. No EULA acceptance or forced restart.
use super::{Answer, STALE, identifier, state};
use serde_json::{Value, json};
use windows::Win32::{
    Foundation::{VARIANT_FALSE, VARIANT_TRUE},
    System::{
        Com::{CLSCTX_INPROC_SERVER, CoCreateInstance},
        UpdateAgent::*,
    },
};
use windows::core::{BSTR, Interface};

fn text(s: &BSTR) -> String {
    String::from_utf16_lossy(s)
        .trim()
        .chars()
        .take(240)
        .collect()
}

fn nvidia(class: &str, manufacturer: &str) -> bool {
    class.eq_ignore_ascii_case("display")
        && (manufacturer.eq_ignore_ascii_case("NVIDIA")
            || manufacturer.eq_ignore_ascii_case("NVIDIA Corporation"))
}

fn eligible(update: &IUpdate) -> Option<Value> {
    unsafe {
        let driver = update.Type().ok()? == utDriver;
        if driver {
            let detail: IWindowsDriverUpdate = update.cast().ok()?;
            if !nvidia(
                &text(&detail.DriverClass().ok()?),
                &text(&detail.DriverManufacturer().ok()?),
            ) {
                return None;
            }
        } else if update.Type().ok()? != utSoftware {
            return None;
        }
        let behaviour = update.InstallationBehavior().ok()?;
        if update.IsBeta().ok()?.0 != 0
            || update.EulaAccepted().ok()?.0 == 0
            || update.IsInstalled().ok()?.0 != 0
            || update.IsHidden().ok()?.0 != 0
            || update.DeploymentAction().ok()? != daInstallation
            || behaviour.CanRequestUserInput().ok()?.0 != 0
            || behaviour.RebootBehavior().ok()? == irbAlwaysRequiresReboot
        {
            return None;
        }
        let identity = update.Identity().ok()?;
        let key = text(&identity.UpdateID().ok()?);
        let revision = identity.RevisionNumber().ok()?;
        let title = text(&update.Title().ok()?);
        if title.is_empty() || key.is_empty() {
            return None;
        }
        let id = identifier(&format!("update/{key}/{revision}/{title}"));
        Some(
            json!({"id":id,"title":title,"driver":driver,"downloaded":update.IsDownloaded().ok()?.0!=0}),
        )
    }
}

fn install(session: &IUpdateSession, update: &IUpdate) -> windows::core::Result<Option<bool>> {
    unsafe {
        let installer: IUpdateInstaller2 = session.CreateUpdateInstaller()?.cast()?;
        if installer.IsBusy()?.0 != 0 || installer.RebootRequiredBeforeInstallation()?.0 != 0 {
            return Ok(None);
        }
        let list: IUpdateCollection =
            CoCreateInstance(&UpdateCollection, None, CLSCTX_INPROC_SERVER)?;
        list.Add(update)?;
        if update.IsDownloaded()?.0 == 0 {
            let download = session.CreateUpdateDownloader()?;
            download.SetUpdates(&list)?;
            if download.Download()?.ResultCode()? != orcSucceeded {
                return Ok(None);
            }
        }
        installer.SetAllowSourcePrompts(VARIANT_FALSE)?;
        installer.SetForceQuiet(VARIANT_TRUE)?;
        installer.SetUpdates(&list)?;
        let result = installer.Install()?;
        if result.ResultCode()? != orcSucceeded
            || result.GetUpdateResult(0)?.ResultCode()? != orcSucceeded
        {
            return Ok(None);
        }
        Ok(Some(result.RebootRequired()?.0 != 0))
    }
}

fn run(target: Option<&str>) -> windows::core::Result<Answer> {
    unsafe {
        let session: IUpdateSession = CoCreateInstance(&UpdateSession, None, CLSCTX_INPROC_SERVER)?;
        let search = session.CreateUpdateSearcher()?;
        search.SetCanAutomaticallyUpgradeService(VARIANT_FALSE)?;
        search.SetOnline(if target.is_some() {
            VARIANT_FALSE
        } else {
            VARIANT_TRUE
        })?;
        let report = search.Search(&BSTR::from("IsInstalled=0 and IsHidden=0"))?;
        if report.ResultCode()? != orcSucceeded {
            return Ok(Err("Windows Update could not complete the check.".into()));
        }
        let updates = report.Updates()?;
        let mut choices = vec![];
        for index in 0..updates.Count()?.min(500) {
            let item = updates.get_Item(index)?;
            let Some(row) = eligible(&item) else {
                continue;
            };
            if let Some(id) = target {
                if row["id"] != id {
                    continue;
                }
                return Ok(match install(&session, &item)? {
                    Some(true) => {
                        Ok("Windows installed the update. Restart the PC when ready.".into())
                    }
                    Some(false) => Ok("Windows installed the update.".into()),
                    None => {
                        Err("The update did not finish. Check Windows Update on the PC.".into())
                    }
                });
            }
            choices.push(row);
        }
        if target.is_some() {
            return Ok(Err(STALE.into()));
        }
        let count = choices.len();
        let mut s = state();
        s.checked = Some(crate::win::now_unix());
        s.updates = choices;
        Ok(Ok(if count == 0 {
            "No eligible Windows or NVIDIA display updates were found.".into()
        } else {
            format!("Available for installation here · {count}")
        }))
    }
}

pub(super) fn search(target: Option<&str>) -> Answer {
    run(target).map_err(|e| {
        format!(
            "Windows Update returned {:#x}. Check its history on the PC.",
            e.code().0
        )
    })?
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn repair_only_allows_nvidia_display_drivers() {
        assert!(nvidia("Display", "NVIDIA Corporation"));
        assert!(nvidia("DISPLAY", "NVIDIA"));
        assert!(!nvidia("Media", "NVIDIA"));
        assert!(!nvidia("Display", "NVIDIA Helper"));
    }
}
