//! Display (SPEC.md 1.5), in the user's session: the screen off and on, HDR, the refresh rate and night light.
//! Changes arrive as window messages (WM_DISPLAYCHANGE, the console display state) and a registry notification
//! for night light; nothing is polled.

use super::tray::{Post, Poster};
use super::{pcwstr, wide};
use crate::nightlight;
use crate::proto::Display;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Mutex, OnceLock};
use windows::Win32::Devices::Display::*;
use windows::Win32::Foundation::{ERROR_SUCCESS, LUID};
use windows::Win32::Graphics::Gdi::*;
use windows::Win32::System::Registry::*;
use windows::Win32::UI::Input::KeyboardAndMouse::{
    INPUT, INPUT_0, INPUT_MOUSE, MOUSEEVENTF_MOVE, MOUSEINPUT, SendInput,
};
use windows::core::PCWSTR;

const NIGHT_KEY: &str = r"Software\Microsoft\Windows\CurrentVersion\CloudStore\Store\DefaultAccount\Current\default$windows.data.bluelightreduction.bluelightreductionstate\windows.data.bluelightreduction.bluelightreductionstate";

// Windows 11 24H2's HDR interface, newer than the `windows` crate's tables.
const GET_ADVANCED_COLOR_INFO_2: i32 = 15;
const SET_HDR_STATE: i32 = 16;
const COLOR_MODE_HDR: i32 = 2;
const HDR_SUPPORTED: u32 = 1 << 4;

#[repr(C)]
struct AdvancedColorInfo2 {
    header: DISPLAYCONFIG_DEVICE_INFO_HEADER,
    flags: u32,
    color_encoding: i32,
    bits_per_color_channel: u32,
    active_color_mode: i32,
}

#[repr(C)]
struct SetHdrState {
    header: DISPLAYCONFIG_DEVICE_INFO_HEADER,
    enable: u32,
}

struct Shared {
    poster: Poster,
    notify: Box<dyn Fn(Display) + Send + Sync>,
    screen_on: AtomicBool,
    last: Mutex<Option<Display>>,
}

static SHARED: OnceLock<Shared> = OnceLock::new();

/// The monitor the desktop starts on: its adapter and target for DisplayConfig, its GDI name for modes.
struct Monitor {
    adapter: LUID,
    target: u32,
    source: u32,
    gdi: [u16; 32],
    name: String,
}

fn header(kind: i32, size: usize, adapter: LUID, id: u32) -> DISPLAYCONFIG_DEVICE_INFO_HEADER {
    DISPLAYCONFIG_DEVICE_INFO_HEADER {
        r#type: DISPLAYCONFIG_DEVICE_INFO_TYPE(kind),
        size: size as u32,
        adapterId: adapter,
        id,
    }
}

fn utf16(s: &[u16]) -> String {
    String::from_utf16_lossy(&s[..s.iter().position(|&c| c == 0).unwrap_or(s.len())])
}

fn primary() -> Result<Monitor, String> {
    unsafe {
        let (mut np, mut nm) = (0u32, 0u32);
        GetDisplayConfigBufferSizes(QDC_ONLY_ACTIVE_PATHS, &mut np, &mut nm)
            .ok()
            .map_err(|e| e.to_string())?;
        let mut paths = vec![DISPLAYCONFIG_PATH_INFO::default(); np as usize];
        let mut modes = vec![DISPLAYCONFIG_MODE_INFO::default(); nm as usize];
        QueryDisplayConfig(
            QDC_ONLY_ACTIVE_PATHS,
            &mut np,
            paths.as_mut_ptr(),
            &mut nm,
            modes.as_mut_ptr(),
            None,
        )
        .ok()
        .map_err(|e| e.to_string())?;
        paths.truncate(np as usize);
        let at_origin = |p: &DISPLAYCONFIG_PATH_INFO| {
            let i = p.sourceInfo.Anonymous.modeInfoIdx as usize;
            modes.get(i).is_some_and(|m| {
                m.infoType == DISPLAYCONFIG_MODE_INFO_TYPE_SOURCE && {
                    let pos = m.Anonymous.sourceMode.position;
                    pos.x == 0 && pos.y == 0
                }
            })
        };
        let path = paths
            .iter()
            .find(|p| at_origin(p))
            .or(paths.first())
            .ok_or("No monitor is connected")?;
        let mut source = DISPLAYCONFIG_SOURCE_DEVICE_NAME {
            header: header(
                DISPLAYCONFIG_DEVICE_INFO_GET_SOURCE_NAME.0,
                size_of::<DISPLAYCONFIG_SOURCE_DEVICE_NAME>(),
                path.sourceInfo.adapterId,
                path.sourceInfo.id,
            ),
            ..Default::default()
        };
        if DisplayConfigGetDeviceInfo(&mut source.header) != 0 {
            return Err("Cannot read the monitor's source".into());
        }
        let mut target = DISPLAYCONFIG_TARGET_DEVICE_NAME {
            header: header(
                DISPLAYCONFIG_DEVICE_INFO_GET_TARGET_NAME.0,
                size_of::<DISPLAYCONFIG_TARGET_DEVICE_NAME>(),
                path.targetInfo.adapterId,
                path.targetInfo.id,
            ),
            ..Default::default()
        };
        let name = if DisplayConfigGetDeviceInfo(&mut target.header) == 0 {
            utf16(&target.monitorFriendlyDeviceName)
        } else {
            String::new()
        };
        Ok(Monitor {
            adapter: path.targetInfo.adapterId,
            target: path.targetInfo.id,
            source: path.sourceInfo.id,
            gdi: source.viewGdiDeviceName,
            name: if name.is_empty() {
                "Monitor".into()
            } else {
                name
            },
        })
    }
}

pub(super) fn color_context() -> Result<(LUID, u32, String, bool), String> {
    let m = primary()?;
    let active = hdr(&m).unwrap_or(false);
    Ok((m.adapter, m.source, m.name, active))
}

fn hdr(m: &Monitor) -> Option<bool> {
    let mut info = AdvancedColorInfo2 {
        header: header(
            GET_ADVANCED_COLOR_INFO_2,
            size_of::<AdvancedColorInfo2>(),
            m.adapter,
            m.target,
        ),
        flags: 0,
        color_encoding: 0,
        bits_per_color_channel: 0,
        active_color_mode: 0,
    };
    let ok = unsafe { DisplayConfigGetDeviceInfo(&mut info.header) } == 0;
    (ok && info.flags & HDR_SUPPORTED != 0).then_some(info.active_color_mode == COLOR_MODE_HDR)
}

fn devmode() -> DEVMODEW {
    DEVMODEW {
        dmSize: size_of::<DEVMODEW>() as u16,
        ..Default::default()
    }
}

fn current_mode(m: &Monitor) -> Result<DEVMODEW, String> {
    let mut dm = devmode();
    unsafe { EnumDisplaySettingsW(PCWSTR(m.gdi.as_ptr()), ENUM_CURRENT_SETTINGS, &mut dm) }
        .ok()
        .map_err(|_| "Cannot read the display mode".to_string())?;
    Ok(dm)
}

/// The refresh rates offered at the current resolution and colour depth, lowest first.
fn rates(m: &Monitor, cur: &DEVMODEW) -> Vec<u32> {
    let mut out = vec![];
    for i in 0.. {
        let mut dm = devmode();
        if !unsafe {
            EnumDisplaySettingsW(
                PCWSTR(m.gdi.as_ptr()),
                ENUM_DISPLAY_SETTINGS_MODE(i),
                &mut dm,
            )
        }
        .as_bool()
        {
            break;
        }
        let interlaced = unsafe { dm.Anonymous2.dmDisplayFlags } & 2 != 0;
        if dm.dmPelsWidth == cur.dmPelsWidth
            && dm.dmPelsHeight == cur.dmPelsHeight
            && dm.dmBitsPerPel == cur.dmBitsPerPel
            && !interlaced
            && dm.dmDisplayFrequency > 1
        {
            out.push(dm.dmDisplayFrequency);
        }
    }
    out.push(cur.dmDisplayFrequency);
    out.sort_unstable();
    out.dedup();
    out
}

fn night_blob() -> Option<Vec<u8>> {
    let key = wide(NIGHT_KEY);
    let mut buf = vec![0u8; 4096];
    let mut len = buf.len() as u32;
    let r = unsafe {
        RegGetValueW(
            HKEY_CURRENT_USER,
            pcwstr(&key),
            windows::core::w!("Data"),
            RRF_RT_REG_BINARY,
            None,
            Some(buf.as_mut_ptr() as _),
            Some(&mut len),
        )
    };
    (r == ERROR_SUCCESS).then(|| {
        buf.truncate(len as usize);
        buf
    })
}

fn read(screen_on: bool) -> Result<Display, String> {
    let m = primary()?;
    let cur = current_mode(&m)?;
    Ok(Display {
        monitor: m.name.clone(),
        screen_on,
        hdr: hdr(&m),
        width: cur.dmPelsWidth,
        height: cur.dmPelsHeight,
        refresh: cur.dmDisplayFrequency,
        rates: rates(&m, &cur),
        night_light: night_blob().as_deref().and_then(nightlight::read),
    })
}

/// Reads the display again and tells the service when anything differs from the last report. Off the UI thread.
pub fn changed() {
    std::thread::spawn(|| {
        let Some(s) = SHARED.get() else { return };
        match read(s.screen_on.load(Ordering::SeqCst)) {
            Ok(d) => {
                let mut last = s.last.lock().unwrap_or_else(|e| e.into_inner());
                if last.as_ref() != Some(&d) {
                    *last = Some(d.clone());
                    drop(last);
                    (s.notify)(d);
                }
            }
            Err(e) => crate::log(&format!("display: {e}")),
        }
    });
}

/// The console display went off (`false`) or came on.
pub fn screen_state(on: bool) {
    if let Some(s) = SHARED.get()
        && s.screen_on.swap(on, Ordering::SeqCst) != on
    {
        changed();
    }
}

fn set_hdr(on: bool) -> Result<(), String> {
    let m = primary()?;
    if hdr(&m).is_none() {
        return Err("This monitor has no HDR".into());
    }
    let set = SetHdrState {
        header: header(SET_HDR_STATE, size_of::<SetHdrState>(), m.adapter, m.target),
        enable: on as u32,
    };
    match unsafe { DisplayConfigSetDeviceInfo(&set.header) } {
        0 => Ok(()),
        e => Err(format!("Windows refused HDR ({e})")),
    }
}

fn set_refresh(hz: u32) -> Result<(), String> {
    let m = primary()?;
    let mut dm = current_mode(&m)?;
    if !rates(&m, &dm).contains(&hz) {
        return Err("The monitor does not offer this rate".into());
    }
    dm.dmDisplayFrequency = hz;
    dm.dmFields = DM_DISPLAYFREQUENCY | DM_PELSWIDTH | DM_PELSHEIGHT | DM_BITSPERPEL;
    match unsafe {
        ChangeDisplaySettingsExW(
            PCWSTR(m.gdi.as_ptr()),
            Some(&dm),
            None,
            CDS_UPDATEREGISTRY,
            None,
        )
    } {
        DISP_CHANGE_SUCCESSFUL => Ok(()),
        e => Err(format!("Windows refused the rate ({})", e.0)),
    }
}

fn set_night_light(on: bool) -> Result<(), String> {
    let old = night_blob().ok_or("Night light was never set up on this PC")?;
    let new = nightlight::write(&old, on, super::now_unix())
        .ok_or("Windows keeps night light in a new format; PC Agent leaves it alone")?;
    let key = wide(NIGHT_KEY);
    let r = unsafe {
        RegSetKeyValueW(
            HKEY_CURRENT_USER,
            pcwstr(&key),
            windows::core::w!("Data"),
            REG_BINARY.0,
            Some(new.as_ptr() as _),
            new.len() as u32,
        )
    };
    if r == ERROR_SUCCESS {
        Ok(())
    } else {
        Err(format!("Cannot write night light ({})", r.0))
    }
}

/// Any input turns a monitor in standby back on: a one-pixel move there and back, which nobody sees.
fn wake_screen() -> Result<(), String> {
    let mv = |dx: i32| INPUT {
        r#type: INPUT_MOUSE,
        Anonymous: INPUT_0 {
            mi: MOUSEINPUT {
                dx,
                dy: 0,
                dwFlags: MOUSEEVENTF_MOVE,
                ..Default::default()
            },
        },
    };
    let inputs = [mv(1), mv(-1)];
    match unsafe { SendInput(&inputs, size_of::<INPUT>() as i32) } {
        2 => Ok(()),
        _ => Err("Windows did not take the input".into()),
    }
}

pub fn request(op: &str, args: &serde_json::Value) -> Result<(), String> {
    let s = SHARED.get().ok_or("The display is not ready")?;
    let on = || args["on"].as_bool().ok_or("On or off?");
    match op {
        "display.screen" => {
            if on()? {
                wake_screen()?;
            } else {
                s.poster.post(Post::ScreenOff);
            }
        }
        "display.hdr" => set_hdr(on()?)?,
        "display.refresh" => set_refresh(
            args["hz"]
                .as_u64()
                .and_then(|v| u32::try_from(v).ok())
                .ok_or("Which rate?")?,
        )?,
        "display.nightlight" => set_night_light(on()?)?,
        _ => return Err(format!("unknown request {op}")),
    }
    changed();
    Ok(())
}

/// Starts watching night light and sends the first report.
pub fn start(poster: Poster, notify: impl Fn(Display) + Send + Sync + 'static) {
    let _ = SHARED.set(Shared {
        poster,
        notify: Box::new(notify),
        screen_on: AtomicBool::new(true),
        last: Mutex::new(None),
    });
    std::thread::spawn(|| {
        let key = wide(NIGHT_KEY);
        let mut h = HKEY::default();
        if unsafe { RegOpenKeyExW(HKEY_CURRENT_USER, pcwstr(&key), None, KEY_NOTIFY, &mut h) }
            != ERROR_SUCCESS
        {
            crate::log("display: night light was never set up; its switch stays hidden");
            return;
        }
        // Blocks until the value changes: no CPU between changes.
        while unsafe { RegNotifyChangeKeyValue(h, false, REG_NOTIFY_CHANGE_LAST_SET, None, false) }
            == ERROR_SUCCESS
        {
            changed();
        }
    });
    changed();
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_this_pc() {
        // The runner may have no monitor; when it has one, the report must hold together.
        if let Ok(d) = read(true) {
            eprintln!("{d:?}");
            assert!(d.width > 0 && d.height > 0);
            assert!(d.rates.contains(&d.refresh), "{d:?}");
            assert!(d.rates.windows(2).all(|w| w[0] < w[1]));
        }
    }

    #[test]
    fn structs_match_windows() {
        assert_eq!(size_of::<AdvancedColorInfo2>(), 20 + 16);
        assert_eq!(size_of::<SetHdrState>(), 20 + 4);
    }
}
