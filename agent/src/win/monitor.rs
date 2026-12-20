//! DDC/CI for each physical monitor. Read only on request. Never let a phone send raw VCP codes.

use aws_lc_rs::digest::{SHA256, digest};
use serde::Serialize;
use serde_json::{Value, json};
use std::sync::Mutex;
use windows::Win32::Devices::Display::{
    CapabilitiesRequestAndCapabilitiesReply, DestroyPhysicalMonitors, GetCapabilitiesStringLength,
    GetNumberOfPhysicalMonitorsFromHMONITOR, GetPhysicalMonitorsFromHMONITOR,
    GetVCPFeatureAndVCPFeatureReply, PHYSICAL_MONITOR, SetVCPFeature,
};
use windows::Win32::Foundation::{HANDLE, LPARAM, RECT};
use windows::Win32::Graphics::Gdi::{
    DISPLAY_DEVICEW, EnumDisplayDevicesW, EnumDisplayMonitors, GetMonitorInfoW, HDC, HMONITOR,
    MONITORINFOEXW,
};
use windows::Win32::UI::WindowsAndMessaging::EDD_GET_DEVICE_INTERFACE_NAME;
use windows::core::{BOOL, PCWSTR};

static DDC: Mutex<()> = Mutex::new(());
const LIGHT: u8 = 0x10;
const CONTRAST: u8 = 0x12;
const INPUT: u8 = 0x60;
const POWER: u8 = 0xd6;

#[derive(Serialize)]
struct Level {
    value: u32,
    max: u32,
}

#[derive(Serialize)]
struct Reading {
    id: String,
    name: String,
    brightness: Option<Level>,
    contrast: Option<Level>,
    input: Option<u32>,
    inputs: Vec<u32>,
    // None means the monitor offers no reversible standby.
    asleep: Option<bool>,
    #[serde(skip)]
    standby: Option<u32>,
}

impl Reading {
    fn command(&self, control: &str, value: u32) -> Option<(u8, u32)> {
        match control {
            "brightness" if value <= self.brightness.as_ref()?.max => Some((LIGHT, value)),
            "contrast" if value <= self.contrast.as_ref()?.max => Some((CONTRAST, value)),
            "input" if self.inputs.contains(&value) => Some((INPUT, value)),
            "sleep" if self.asleep.is_some() && value <= 1 => {
                Some((POWER, if value == 1 { self.standby? } else { 1 }))
            }
            _ => None,
        }
    }
}

// Parse direct children of vcp(...). A value inside a different capability is not a feature.
// Some screens append named fields inside vcp, or omit the final closing parenthesis.
fn values(caps: &str, code: u8) -> Vec<u32> {
    let Some((_, mut rest)) = caps.split_once("vcp(") else {
        return vec![];
    };
    loop {
        rest = rest.trim_start();
        let Some(word) = rest.get(..2) else { break };
        let Ok(feature) = u8::from_str_radix(word, 16) else {
            break;
        };
        rest = rest[2..].trim_start();
        let Some(group) = rest.strip_prefix('(') else {
            continue;
        };
        let Some((choices, tail)) = group.split_once(')') else {
            break;
        };
        if choices.contains('(') {
            break;
        }
        if feature == code {
            let mut result = vec![];
            for token in choices.split_ascii_whitespace() {
                let Ok(n) = u8::from_str_radix(token, 16) else {
                    return vec![];
                };
                if n != 0 && !result.contains(&(n as u32)) {
                    result.push(n as u32);
                }
            }
            return result;
        }
        rest = tail;
    }
    vec![]
}

fn capabilities(h: HANDLE) -> String {
    let mut len = 0;
    unsafe {
        if GetCapabilitiesStringLength(h, &mut len) != 0 && (1..=65536).contains(&len) {
            let mut buf = vec![0; len as usize];
            if CapabilitiesRequestAndCapabilitiesReply(h, &mut buf) != 0 {
                return String::from_utf8_lossy(&buf).to_ascii_lowercase();
            }
        }
    }
    String::new()
}

fn get(h: HANDLE, code: u8) -> Option<Level> {
    let mut level = Level { value: 0, max: 0 };
    let ok = unsafe {
        GetVCPFeatureAndVCPFeatureReply(h, code, None, &mut level.value, Some(&mut level.max))
    };
    (ok != 0).then_some(level)
}

fn read(
    id: String,
    name: String,
    caps: &str,
    mut query: impl FnMut(u8) -> Option<Level>,
) -> Reading {
    let valid = |l: &Level| (1..=65535).contains(&l.max) && l.value <= l.max;
    let brightness = query(LIGHT).filter(valid);
    let contrast = query(CONTRAST).filter(valid);
    let mut inputs = values(caps, INPUT);
    let input = if inputs.is_empty() {
        None
    } else {
        query(INPUT).map(|l| l.value).filter(|v| inputs.contains(v))
    };
    if input.is_none() {
        inputs.clear();
    }
    let modes = values(caps, POWER);
    // MCCS D6 02 = standby, 03 = suspend. Never issue 04/05 (power off).
    let standby = [2, 3]
        .into_iter()
        .find(|v| modes.contains(v) && modes.contains(&1));
    let asleep = standby
        .and_then(|_| query(POWER))
        .and_then(|l| match l.value {
            1 => Some(false),
            2 | 3 => Some(true),
            _ => None,
        });
    Reading {
        id,
        name,
        brightness,
        contrast,
        input,
        inputs,
        asleep,
        standby,
    }
}

fn utf16(text: &[u16]) -> String {
    String::from_utf16_lossy(text.split(|c| *c == 0).next().unwrap_or_default())
}

struct Physical(Vec<PHYSICAL_MONITOR>);

impl Drop for Physical {
    fn drop(&mut self) {
        unsafe {
            let _ = DestroyPhysicalMonitors(&self.0);
        }
    }
}

fn displays() -> Result<Vec<HMONITOR>, String> {
    unsafe extern "system" fn collect(h: HMONITOR, _: HDC, _: *mut RECT, data: LPARAM) -> BOOL {
        // EnumDisplayMonitors calls this synchronously with the address of the local vector.
        unsafe { (*(data.0 as *mut Vec<HMONITOR>)).push(h) };
        BOOL(1)
    }
    let mut result: Vec<HMONITOR> = Vec::new();
    unsafe {
        EnumDisplayMonitors(
            None,
            None,
            Some(collect),
            LPARAM((&mut result as *mut Vec<HMONITOR>) as isize),
        )
        .ok()
        .map_err(|e| e.to_string())?;
    }
    Ok(result)
}

fn physical(h: HMONITOR) -> Option<(MONITORINFOEXW, Physical)> {
    let mut info = MONITORINFOEXW::default();
    info.monitorInfo.cbSize = size_of::<MONITORINFOEXW>() as u32;
    let mut n = 0;
    unsafe {
        GetMonitorInfoW(h, &mut info.monitorInfo).ok().ok()?;
        GetNumberOfPhysicalMonitorsFromHMONITOR(h, &mut n).ok()?;
        if !(1..=64).contains(&n) {
            return None;
        }
        let mut monitors = vec![PHYSICAL_MONITOR::default(); n as usize];
        GetPhysicalMonitorsFromHMONITOR(h, &mut monitors).ok()?;
        Some((info, Physical(monitors)))
    }
}

pub fn request(op: &str, args: &Value) -> Result<Value, String> {
    let _guard = DDC
        .try_lock()
        .map_err(|_| "The monitors are busy. Try again.")?;
    let write = op == "monitor.set";
    let mut result = vec![];
    for h in displays()? {
        let Some((info, monitors)) = physical(h) else {
            continue;
        };
        let device = utf16(&info.szDevice);
        let label = device.strip_prefix(r"\\.\DISPLAY").unwrap_or(&device);
        for (index, p) in monitors.0.iter().enumerate() {
            let mut child = DISPLAY_DEVICEW {
                cb: size_of::<DISPLAY_DEVICEW>() as u32,
                ..Default::default()
            };
            unsafe {
                let _ = EnumDisplayDevicesW(
                    PCWSTR(info.szDevice.as_ptr()),
                    index as u32,
                    &mut child,
                    EDD_GET_DEVICE_INTERFACE_NAME,
                );
            }
            let desc = p.szPhysicalMonitorDescription;
            let key = format!(
                "{}:{}:{}:{}",
                device,
                index,
                utf16(&child.DeviceID),
                utf16(&desc)
            );
            let id = crate::proto::hex(&digest(&SHA256, key.as_bytes()).as_ref()[..8]);
            if write && args["id"] != id {
                continue;
            }
            let name = if monitors.0.len() > 1 {
                format!("Display {label}.{}", index + 1)
            } else {
                format!("Display {label}")
            };
            let handle = p.hPhysicalMonitor;
            let reading = read(id, name, &capabilities(handle), |code| get(handle, code));
            if write {
                let control = args["control"].as_str().ok_or("Which control?")?;
                let value = args["value"]
                    .as_u64()
                    .and_then(|v| u32::try_from(v).ok())
                    .ok_or("Which value?")?;
                let (code, v) = reading
                    .command(control, value)
                    .ok_or("The monitor does not offer that setting")?;
                if unsafe { SetVCPFeature(handle, code, v) } == 0 {
                    return Err("The monitor refused the change. Check DDC/CI in its menu.".into());
                }
                return Ok(json!({}));
            }
            result.push(reading);
        }
    }
    if write {
        return Err("That monitor is no longer connected".into());
    }
    Ok(json!({"monitors":result}))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn observed_levels_and_inputs() {
        let expected: Value =
            serde_json::from_str(include_str!("../../../protocol/fixtures/monitor-ddc.json"))
                .unwrap();
        let m = read(
            "ef3421ac3af45331".into(),
            "Display 1".into(),
            "(prot(monitor)vcp(02 04 05 08 10 12 14(05 08 0b 0c) 16 18 1a 52 60(11 0f ) 62 87 8d cc mswhql(1)mccs_ver(2.0)))",
            |code| match code {
                LIGHT => Some(Level { value: 50, max: 50 }),
                CONTRAST => Some(Level { value: 30, max: 50 }),
                INPUT => Some(Level { value: 15, max: 17 }),
                _ => None,
            },
        );
        assert_eq!(json!(&m), expected["monitors"][0]);
        assert_eq!(m.command("brightness", 50), Some((LIGHT, 50)));
        assert_eq!(m.command("contrast", 51), None);
        assert_eq!(m.command("input", 17), Some((INPUT, 17)));
        assert_eq!(m.command("input", 16), None);
        assert_eq!(m.command("sleep", 1), None);
        assert_eq!(m.command("power", 5), None);
    }

    #[test]
    fn only_reversible_sleep_and_known_inputs() {
        assert!(values("vcp(14(60 0f) 62 d6(01 05))", INPUT).is_empty());
        assert!(values("vcp(60(0f zz))", INPUT).is_empty());
        assert!(values("vcp(60(0f 11", INPUT).is_empty());
        let query = |code| {
            Some(Level {
                value: if code == POWER { 1 } else { 0 },
                max: 0,
            })
        };
        let unsupported = read(
            "a".into(),
            "b".into(),
            "vcp(10 12 60(0f 11) d6(01 04 05))",
            query,
        );
        assert!(unsupported.input.is_none() && unsupported.inputs.is_empty());
        assert!(unsupported.brightness.is_none() && unsupported.contrast.is_none());
        assert_eq!(unsupported.command("sleep", 1), None);
        let sleep = read("a".into(), "b".into(), "vcp(d6(01 03 02 05))", query);
        assert_eq!(sleep.command("sleep", 1), Some((POWER, 2)));
        assert_eq!(sleep.command("sleep", 0), Some((POWER, 1)));
        assert_eq!(sleep.command("sleep", 5), None);
    }

    #[test]
    #[ignore = "reads a physical monitor over DDC/CI"]
    fn read_connected_monitors() {
        let state = request("monitor.list", &json!({})).unwrap();
        println!("{state}");
        assert!(!state["monitors"].as_array().unwrap().is_empty());
    }
}
