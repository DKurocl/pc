//! Read devices from the signed-in session. Action ids always resolve to current local objects.
use super::{audio, pcwstr, wide};
use aws_lc_rs::digest::{SHA256, digest};
use serde_json::{Value, json};
use std::ptr::null_mut;
use windows::Win32::Devices::Bluetooth::*;
use windows::Win32::Devices::FunctionDiscovery::PKEY_Device_FriendlyName;
use windows::Win32::Foundation::{HLOCAL, LocalFree};
use windows::Win32::Graphics::{Gdi::*, Printing::*};
use windows::Win32::Media::{Audio::*, KernelStreaming::*};
use windows::Win32::System::{
    Com::*,
    Power::*,
    SystemServices::{
        GUID_BATTERY_DISCHARGE_ACTION_0, GUID_BATTERY_DISCHARGE_LEVEL_0, GUID_BATTERY_SUBGROUP,
    },
};
use windows::core::{GUID, PCWSTR, PWSTR};

const STALE: &str = "This device or its state changed. Refresh and try again.";

fn id(group: &str, key: &str) -> String {
    crate::proto::hex(&digest(&SHA256, format!("{group}\0{key}").as_bytes()).as_ref()[..8])
}

fn utf16(s: &[u16]) -> String {
    String::from_utf16_lossy(s.split(|c| *c == 0).next().unwrap_or_default())
}

fn bluetooth() -> Vec<Value> {
    let mut rows = vec![];
    let query = BLUETOOTH_DEVICE_SEARCH_PARAMS {
        dwSize: size_of::<BLUETOOTH_DEVICE_SEARCH_PARAMS>() as u32,
        fReturnAuthenticated: true.into(),
        fReturnRemembered: true.into(),
        fReturnConnected: true.into(),
        ..Default::default()
    };
    let mut info = BLUETOOTH_DEVICE_INFO {
        dwSize: size_of::<BLUETOOTH_DEVICE_INFO>() as u32,
        ..Default::default()
    };
    unsafe {
        if let Ok(handle) = BluetoothFindFirstDevice(&query, &mut info) {
            loop {
                let name = utf16(&info.szName);
                if !name.trim().is_empty() {
                    rows.push(json!({"name":name,"detail":if info.fConnected.as_bool(){"Connected"}else{"Saved"}}));
                }
                if rows.len() >= 128 || BluetoothFindNextDevice(handle, &mut info).is_err() {
                    break;
                }
            }
            let _ = BluetoothFindDeviceClose(handle);
        }
    }
    rows
}

// The property targets the adapter behind the audio endpoint. BASIC SUPPORT never initiates a connection.
fn bluetooth_control(
    e: &IMMDeviceEnumerator,
    d: &IMMDevice,
    connected: bool,
) -> Option<(IKsControl, KSIDENTIFIER)> {
    unsafe {
        let topology: IDeviceTopology = d.Activate(CLSCTX_ALL, None).ok()?;
        let adapter = topology
            .GetConnector(0)
            .ok()?
            .GetDeviceIdConnectedTo()
            .ok()?;
        let device = e.GetDevice(PCWSTR(adapter.0));
        CoTaskMemFree(Some(adapter.0.cast()));
        let ks: IKsControl = device.ok()?.Activate(CLSCTX_ALL, None).ok()?;
        let property = if connected {
            KSPROPERTY_ONESHOT_DISCONNECT
        } else {
            KSPROPERTY_ONESHOT_RECONNECT
        };
        let mut p = KSIDENTIFIER {
            Anonymous: KSIDENTIFIER_0 {
                Anonymous: KSIDENTIFIER_0_0 {
                    Set: KSPROPSETID_BtAudio,
                    Id: property.0 as u32,
                    Flags: KSPROPERTY_TYPE_BASICSUPPORT,
                },
            },
        };
        let mut access = 0u32;
        let mut used = 0;
        ks.KsProperty(
            &p,
            size_of_val(&p) as u32,
            (&raw mut access).cast(),
            4,
            &mut used,
        )
        .ok()?;
        if used < 4 || access & KSPROPERTY_TYPE_GET == 0 {
            return None;
        }
        p.Anonymous.Anonymous.Flags = KSPROPERTY_TYPE_GET;
        Some((ks, p))
    }
}

fn endpoints(args: &Value) -> Result<Vec<Value>, String> {
    unsafe {
        let e: IMMDeviceEnumerator =
            CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL).map_err(|e| e.to_string())?;
        let mut rows = vec![];
        for flow in [eRender, eCapture] {
            let Ok(list) = e.EnumAudioEndpoints(
                flow,
                DEVICE_STATE(DEVICE_STATE_ACTIVE.0 | DEVICE_STATE_UNPLUGGED.0),
            ) else {
                continue;
            };
            let default = e
                .GetDefaultAudioEndpoint(flow, eConsole)
                .and_then(|d| audio::device_id(&d))
                .ok();
            for i in 0..list.GetCount().unwrap_or(0).min(256) {
                let Ok(d) = list.Item(i) else { continue };
                let Ok(key) = audio::device_id(&d) else {
                    continue;
                };
                let Ok(state) = d.GetState() else { continue };
                let active = state == DEVICE_STATE_ACTIVE;
                let control = if flow == eRender && (active || state == DEVICE_STATE_UNPLUGGED) {
                    bluetooth_control(&e, &d, active)
                } else {
                    None
                };
                if !active && control.is_none() {
                    continue;
                }
                let uid = id("audio", &key);
                let action = control
                    .as_ref()
                    .map(|_| if active { "disconnect" } else { "connect" });
                if args["id"] == uid {
                    let Some((ks, property)) = control else {
                        return Err(STALE.into());
                    };
                    if args["action"].as_str() != action {
                        return Err(STALE.into());
                    }
                    ks.KsProperty(
                        &property,
                        size_of_val(&property) as u32,
                        null_mut(),
                        0,
                        &mut 0,
                    )
                    .map_err(|_| "Bluetooth audio did not accept the request")?;
                    return Ok(vec![]);
                }
                let Ok(name) = d
                    .OpenPropertyStore(STGM_READ)
                    .and_then(|p| p.GetValue(&PKEY_Device_FriendlyName))
                else {
                    continue;
                };
                let mut detail = if action.is_some() {
                    if active {
                        "Bluetooth output · Connected"
                    } else {
                        "Bluetooth output · Disconnected"
                    }
                } else if flow == eRender {
                    "Output"
                } else {
                    "Microphone"
                }
                .to_string();
                if default.as_ref() == Some(&key) {
                    detail.push_str(" · Default");
                }
                rows.push(
                    json!({"id":uid,"name":name.to_string(),"detail":detail,"action":action}),
                );
            }
        }
        if args.get("id").is_some() {
            return Err(STALE.into());
        }
        Ok(rows)
    }
}

fn audio_rows(args: &Value) -> Result<Vec<Value>, String> {
    unsafe {
        CoInitializeEx(None, COINIT_MULTITHREADED)
            .ok()
            .map_err(|e| e.to_string())?;
        let result = endpoints(args);
        CoUninitialize();
        result
    }
}

fn displays() -> Vec<Value> {
    let mut rows = vec![];
    let blank = || DISPLAY_DEVICEW {
        cb: size_of::<DISPLAY_DEVICEW>() as u32,
        ..Default::default()
    };
    unsafe {
        for i in 0..128 {
            let mut adapter = blank();
            if !EnumDisplayDevicesW(None, i, &mut adapter, 0).as_bool() {
                break;
            }
            if !adapter
                .StateFlags
                .contains(DISPLAY_DEVICE_ATTACHED_TO_DESKTOP)
            {
                continue;
            }
            let source = pcwstr(&adapter.DeviceName);
            let mut mode = DEVMODEW {
                dmSize: size_of::<DEVMODEW>() as u16,
                ..Default::default()
            };
            let mut detail = utf16(&adapter.DeviceString);
            if EnumDisplaySettingsW(source, ENUM_CURRENT_SETTINGS, &mut mode).as_bool() {
                detail = format!(
                    "{} × {} · {} Hz · {detail}",
                    mode.dmPelsWidth, mode.dmPelsHeight, mode.dmDisplayFrequency
                );
            }
            if adapter.StateFlags.contains(DISPLAY_DEVICE_PRIMARY_DEVICE) {
                detail.push_str(" · Primary");
            }
            for j in 0..32 {
                let mut monitor = blank();
                if !EnumDisplayDevicesW(source, j, &mut monitor, 0).as_bool() {
                    break;
                }
                if monitor.StateFlags.contains(DISPLAY_DEVICE_ACTIVE) {
                    rows.push(json!({"name":utf16(&monitor.DeviceString),"detail":detail}));
                }
            }
        }
    }
    rows
}

fn printer_state(status: u32) -> &'static str {
    for (mask, label) in [
        (PRINTER_STATUS_OFFLINE, "Offline"),
        (PRINTER_STATUS_PAPER_JAM, "Paper jam"),
        (PRINTER_STATUS_PAPER_OUT, "Out of paper"),
        (PRINTER_STATUS_PAUSED, "Paused"),
        (PRINTER_STATUS_NO_TONER, "Out of toner"),
        (PRINTER_STATUS_ERROR, "Error"),
        (PRINTER_STATUS_NOT_AVAILABLE, "Unavailable"),
        (PRINTER_STATUS_PRINTING, "Printing"),
        (PRINTER_STATUS_BUSY, "Busy"),
        (PRINTER_STATUS_TONER_LOW, "Low toner"),
    ] {
        if status & mask != 0 {
            return label;
        }
    }
    if status == 0 {
        "Ready"
    } else {
        "Check printer"
    }
}

fn printers(args: &Value) -> Result<Vec<Value>, String> {
    let mut rows = vec![];
    unsafe {
        let mut need = 0;
        let mut count = 0;
        let first = EnumPrintersW(PRINTER_ENUM_LOCAL, None, 2, None, &mut need, &mut count);
        if need == 0 {
            return if first.is_ok() && args.get("id").is_none() {
                Ok(rows)
            } else {
                Err("Cannot read local printers".into())
            };
        }
        if need > 16 * 1024 * 1024 {
            return Err("Too many printers".into());
        }
        // EnumPrinters writes structures followed by strings in the same aligned buffer.
        let mut data = vec![0u64; (need as usize).div_ceil(8)];
        let bytes = std::slice::from_raw_parts_mut(data.as_mut_ptr().cast(), need as usize);
        EnumPrintersW(
            PRINTER_ENUM_LOCAL,
            None,
            2,
            Some(bytes),
            &mut need,
            &mut count,
        )
        .map_err(|e| e.to_string())?;
        if count as usize > size_of_val(data.as_slice()) / size_of::<PRINTER_INFO_2W>() {
            return Err("Invalid printer list".into());
        }
        let items =
            std::slice::from_raw_parts(data.as_ptr().cast::<PRINTER_INFO_2W>(), count as usize);
        let mut buffer = vec![0u16; 32768];
        let default = if GetDefaultPrinterW(Some(PWSTR(buffer.as_mut_ptr())), &mut 32768).as_bool()
        {
            utf16(&buffer)
        } else {
            String::new()
        };
        for p in items.iter().take(256) {
            if p.pPrinterName.is_null() {
                continue;
            }
            let Ok(name) = p.pPrinterName.to_string() else {
                continue;
            };
            if name.is_empty() {
                continue;
            }
            let uid = id("printer", &name);
            let selected = name.eq_ignore_ascii_case(&default);
            let can_set = !selected
                && !name.starts_with(r"\\")
                && p.Status & PRINTER_STATUS_PENDING_DELETION == 0;
            if args["id"] == uid {
                if !can_set || args["action"] != "defaultPrinter" {
                    return Err(STALE.into());
                }
                SetDefaultPrinterW(pcwstr(&wide(&name)))
                    .ok()
                    .map_err(|_| "Windows could not set the default printer")?;
                return Ok(vec![]);
            }
            let mut detail = format!(
                "{} · {} {}",
                printer_state(p.Status),
                p.cJobs,
                if p.cJobs == 1 { "job" } else { "jobs" }
            );
            if selected {
                detail.push_str(" · Default");
            }
            rows.push(json!({"id":uid,"name":name,"detail":detail,"action":can_set.then_some("defaultPrinter")}));
        }
    }
    if args.get("id").is_some() {
        return Err(STALE.into());
    }
    Ok(rows)
}

fn scheme() -> Option<GUID> {
    let mut ptr = null_mut();
    unsafe {
        PowerGetActiveScheme(None, &mut ptr).ok().ok()?;
        let guid = *ptr.as_ref()?;
        let _ = LocalFree(Some(HLOCAL(ptr.cast())));
        Some(guid)
    }
}

fn read_policy(plan: &GUID, setting: &GUID) -> Option<u32> {
    let mut value = 0;
    let code = unsafe {
        PowerReadDCValueIndex(
            None,
            Some(plan),
            Some(&GUID_BATTERY_SUBGROUP),
            Some(setting),
            &mut value,
        )
    };
    (code == 0).then_some(value)
}

fn change_policy(plan: &GUID, current: u32, next: u32) -> Result<(), String> {
    let write = |v| unsafe {
        PowerWriteDCValueIndex(
            None,
            plan,
            Some(&GUID_BATTERY_SUBGROUP),
            Some(&GUID_BATTERY_DISCHARGE_ACTION_0),
            v,
        )
    };
    if scheme().as_ref() != Some(plan)
        || read_policy(plan, &GUID_BATTERY_DISCHARGE_ACTION_0) != Some(current)
    {
        return Err(STALE.into());
    }
    if write(next) != 0 {
        return Err("Windows did not allow this power plan change".into());
    }
    if scheme().as_ref() != Some(plan) || unsafe { PowerSetActiveScheme(None, Some(plan)) }.is_err()
    {
        let _ = write(current);
        return Err("Check the active power plan on the PC".into());
    }
    Ok(())
}

fn power_detail(s: &SYSTEM_POWER_STATUS) -> String {
    let mut parts = vec![
        match s.ACLineStatus {
            1 => "On mains",
            0 => "On battery",
            _ => "Power source unknown",
        }
        .to_string(),
    ];
    if s.BatteryLifePercent <= 100 {
        parts.push(format!("{}% charged", s.BatteryLifePercent));
    }
    if s.BatteryLifeTime != u32::MAX {
        parts.push(format!("About {} min left", s.BatteryLifeTime.div_ceil(60)));
    }
    parts.join(" · ")
}

fn ups(args: &Value) -> Result<Vec<Value>, String> {
    let mut caps = SYSTEM_POWER_CAPABILITIES::default();
    let mut status = SYSTEM_POWER_STATUS::default();
    if unsafe { GetPwrCapabilities(&mut caps) } == 0
        || unsafe { GetSystemPowerStatus(&mut status) }.is_err()
    {
        return Err("Windows could not read the power supply".into());
    }
    let mut rows = vec![];
    if caps.UpsPresent != 0 || caps.BatteriesAreShortTerm != 0 {
        rows.push(json!({"name":"UPS · System battery","detail":power_detail(&status)}));
        if let Some(plan) = scheme()
            && let Some(level @ 0..=100) = read_policy(&plan, &GUID_BATTERY_DISCHARGE_LEVEL_0)
            && let Some(current @ 0..=3) = read_policy(&plan, &GUID_BATTERY_DISCHARGE_ACTION_0)
        {
            let uid = id("ups", &format!("{plan:?}/{current}/{level}"));
            let action = if status.ACLineStatus != 1 {
                None
            } else if current != 3 {
                Some("autoShutdown")
            } else if caps.SystemS4 != 0 && caps.HiberFilePresent != 0 {
                Some("autoHibernate")
            } else {
                None
            };
            if args["id"] == uid {
                if action.is_none() || args["action"].as_str() != action {
                    return Err(STALE.into());
                }
                change_policy(&plan, current, if current == 3 { 2 } else { 3 })?;
                return Ok(vec![]);
            }
            let state = ["Do nothing", "Sleep", "Hibernate", "Shut down"][current as usize];
            let mut detail = format!("{state} at {level}% · Active power plan");
            if status.ACLineStatus != 1 {
                detail.push_str(" · Edit on mains power");
            }
            rows.push(
                json!({"id":uid,"name":"Critical battery action","detail":detail,"action":action}),
            );
        }
    }
    if args.get("id").is_some() {
        return Err(STALE.into());
    }
    Ok(rows)
}

fn section(list: Result<Vec<Value>, String>) -> Value {
    match list {
        Ok(rows) => json!(rows),
        Err(_) => Value::Null,
    }
}

pub fn request(args: &Value) -> Result<Value, String> {
    if args.get("id").is_none() {
        return Ok(json!({
            "bluetooth":bluetooth(),
            "audio":section(audio_rows(args)),
            "printers":section(printers(args)),
            "ups":section(ups(args)),
            "displays":displays()
        }));
    }
    match args["action"].as_str() {
        Some("connect" | "disconnect") => audio_rows(args)?,
        Some("defaultPrinter") => printers(args)?,
        Some("autoShutdown" | "autoHibernate") => ups(args)?,
        _ => return Err(STALE.into()),
    };
    Ok(Value::Null)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn device_data_handles_unknown_estimates_and_faults() {
        let mut status = SYSTEM_POWER_STATUS {
            ACLineStatus: 0,
            BatteryLifePercent: 255,
            BatteryLifeTime: u32::MAX,
            ..Default::default()
        };
        assert_eq!(power_detail(&status), "On battery");
        status.BatteryLifePercent = 65;
        status.BatteryLifeTime = 901;
        assert_eq!(
            power_detail(&status),
            "On battery · 65% charged · About 16 min left"
        );
        assert_eq!(
            printer_state(PRINTER_STATUS_PRINTING | PRINTER_STATUS_PAPER_JAM),
            "Paper jam"
        );
        assert_eq!(printer_state(PRINTER_STATUS_OFFLINE), "Offline");
        assert_ne!(id("printer", "USB"), id("audio", "USB"));
        assert!(request(&json!({"id":"arbitrary","action":"enable"})).is_err());
    }

    #[test]
    #[ignore = "Read-only inventory of the local Windows session"]
    fn read_local_devices() {
        let inventory = request(&json!({})).unwrap();
        for key in ["audio", "bluetooth", "ups", "displays", "printers"] {
            println!("{key} count {:?}", inventory[key].as_array().map(Vec::len));
        }
        assert!(inventory["displays"].is_array());
        assert!(inventory["audio"].is_array());
    }
}
