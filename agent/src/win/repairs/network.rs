//! A running interface may only be cycled. An independent recovery process must be ready before it goes down.
use super::{
    Answer, CREATE_NO_WINDOW, Command, CommandExt, Duration, RepairAction, RepairRequest, STALE,
    Stdio, identifier, thread,
};
use serde_json::{Value, json};
use windows::Win32::NetworkManagement::{
    IpHelper::*,
    Ndis::{NET_IF_ADMIN_STATUS_DOWN, NET_IF_ADMIN_STATUS_UP},
};

struct Adapter {
    id: String,
    name: String,
    index: u32,
    on: bool,
}

fn physical(item: &MIB_IF_ROW2) -> Option<Adapter> {
    if item.InterfaceAndOperStatusFlags._bitfield & 1 == 0
        || !matches!(item.Type, IF_TYPE_ETHERNET_CSMACD | IF_TYPE_IEEE80211)
        || !matches!(
            item.AdminStatus,
            NET_IF_ADMIN_STATUS_UP | NET_IF_ADMIN_STATUS_DOWN
        )
    {
        return None;
    }
    let name = String::from_utf16_lossy(item.Alias.split(|c| *c == 0).next().unwrap_or_default());
    let id = identifier(&format!(
        "adapter/{:?}/{:?}",
        item.InterfaceGuid, item.PermanentPhysicalAddress
    ));
    Some(Adapter {
        id,
        name,
        index: item.InterfaceIndex,
        on: item.AdminStatus == NET_IF_ADMIN_STATUS_UP,
    })
}

fn adapters() -> Option<Vec<Adapter>> {
    unsafe {
        let mut ptr = std::ptr::null_mut();
        GetIfTable2(&mut ptr).ok().ok()?;
        let table = ptr.as_ref()?;
        let entries = std::slice::from_raw_parts(table.Table.as_ptr(), table.NumEntries as usize);
        let rows = entries.iter().filter_map(physical).collect();
        FreeMibTable(ptr.cast());
        Some(rows)
    }
}

pub(super) fn list() -> Option<Vec<Value>> {
    Some(
        adapters()?
            .into_iter()
            .map(|a| json!({"id":a.id,"name":a.name,"on":a.on}))
            .collect(),
    )
}

fn find(id: &str) -> Option<Adapter> {
    adapters()?.into_iter().find(|a| a.id == id)
}

fn set(a: &Adapter, up: bool) -> Result<(), String> {
    let mut current = MIB_IF_ROW2 {
        InterfaceIndex: a.index,
        ..Default::default()
    };
    unsafe { GetIfEntry2(&mut current) }
        .ok()
        .map_err(|_| STALE)?;
    if !physical(&current).is_some_and(|v| v.id == a.id && v.on == a.on) {
        return Err(STALE.into());
    }
    let info = MIB_IFROW {
        dwIndex: a.index,
        dwAdminStatus: if up {
            MIB_IF_ADMIN_STATUS_UP
        } else {
            MIB_IF_ADMIN_STATUS_DOWN
        },
        ..Default::default()
    };
    let code = unsafe { SetIfEntry(&info) };
    if code != 0 {
        return Err(format!("Windows did not change this adapter. Code {code}."));
    }
    Ok(())
}

fn recover(id: &str) -> Result<(), String> {
    for _ in 0..30 {
        if let Some(a) = find(id) {
            if a.on {
                return Ok(());
            }
            let _ = set(&a, true);
        }
        thread::sleep(Duration::from_secs(1));
    }
    Err("Windows could not confirm the adapter is back on. Check it on the PC.".into())
}

// Only the enable direction is available to the backup process.
pub(super) fn backup(id: &str) -> Result<(), String> {
    if id.len() != 16
        || !id.bytes().all(|b| b.is_ascii_hexdigit())
        || !find(id).is_some_and(|a| a.on)
    {
        return Err(STALE.into());
    }
    println!("ready");
    thread::sleep(Duration::from_secs(12));
    recover(id)
}

pub(super) fn change(r: &RepairRequest) -> Answer {
    let a = find(&r.id).ok_or(STALE)?;
    if r.action == RepairAction::Enable && !a.on {
        set(&a, true)?;
        recover(&a.id)?;
        return Ok("The adapter is enabled.".into());
    }
    if r.action != RepairAction::Cycle || !a.on {
        return Err(STALE.into());
    }
    // Use the local id from the latest inventory. In particular, no command line comes from the phone.
    let mut child = Command::new(std::env::current_exe().map_err(|_| STALE)?)
        .arg("restore-network")
        .arg(&a.id)
        .creation_flags(CREATE_NO_WINDOW.0)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|_| "Cannot arm adapter recovery")?;
    let result = (|| {
        use std::io::{BufRead, BufReader};
        let mut ready = String::new();
        BufReader::new(child.stdout.take().ok_or(STALE)?)
            .read_line(&mut ready)
            .map_err(|_| STALE)?;
        if ready.trim() != "ready" || child.try_wait().map_err(|_| STALE)?.is_some() {
            return Err("Automatic recovery was not available.".to_string());
        }
        set(&a, false)?;
        thread::sleep(Duration::from_secs(5));
        recover(&a.id)?;
        Ok("The network adapter is back on. Windows may still be reconnecting.".into())
    })();
    let backup = child.wait();
    if backup.is_ok_and(|s| s.success()) && find(&a.id).is_some_and(|v| v.on) {
        return result;
    }
    recover(&a.id)?;
    result
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn repair_adapters_skip_tunnels_and_non_hardware() {
        let mut row = MIB_IF_ROW2 {
            Type: IF_TYPE_ETHERNET_CSMACD,
            AdminStatus: NET_IF_ADMIN_STATUS_UP,
            ..Default::default()
        };
        assert!(physical(&row).is_none());
        row.InterfaceAndOperStatusFlags._bitfield = 1;
        assert!(physical(&row).unwrap().on);
        row.AdminStatus = NET_IF_ADMIN_STATUS_DOWN;
        assert!(!physical(&row).unwrap().on);
        row.Type = 131;
        assert!(physical(&row).is_none());
    }
}
