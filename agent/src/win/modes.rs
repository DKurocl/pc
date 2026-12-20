//! Windows display modes. A change is provisional until a phone confirms that specific preview.
use super::display;
use serde::Deserialize;
use serde_json::{Value, json};
use std::collections::BTreeSet;
use std::sync::Mutex;
use std::time::{Duration, Instant};
use windows::Win32::Devices::Display::*;
use windows::Win32::Foundation::{LUID, POINT};
use windows::Win32::Graphics::Gdi::*;
use windows::Win32::UI::HiDpi::{GetDpiForMonitor, MDT_EFFECTIVE_DPI};
use windows::core::PCWSTR;

const PREVIEW: Duration = Duration::from_secs(20);
static TRIAL: Mutex<Option<Trial>> = Mutex::new(None);

#[derive(Deserialize, Debug, PartialEq)]
#[serde(tag = "action", rename_all = "camelCase", deny_unknown_fields)]
enum Change {
    Resolution { width: u32, height: u32 },
    Rotation { degrees: u32 },
    Scale { percent: i32 },
    Projection { mode: String },
    Confirm { id: String, keep: bool },
}

#[derive(Clone, Copy)]
struct Source {
    adapter: LUID,
    id: u32,
}

impl Source {
    fn header<T>(self, kind: i32) -> DISPLAYCONFIG_DEVICE_INFO_HEADER {
        DISPLAYCONFIG_DEVICE_INFO_HEADER {
            r#type: DISPLAYCONFIG_DEVICE_INFO_TYPE(kind),
            size: size_of::<T>() as u32,
            adapterId: self.adapter,
            id: self.id,
        }
    }

    fn gdi(self) -> Result<[u16; 32], String> {
        let mut name = DISPLAYCONFIG_SOURCE_DEVICE_NAME {
            header: self.header::<DISPLAYCONFIG_SOURCE_DEVICE_NAME>(
                DISPLAYCONFIG_DEVICE_INFO_GET_SOURCE_NAME.0,
            ),
            ..Default::default()
        };
        if unsafe { DisplayConfigGetDeviceInfo(&mut name.header) } != 0 {
            return Err("Cannot read the main display name".into());
        }
        Ok(name.viewGdiDeviceName)
    }
}

struct Desktop {
    paths: Vec<DISPLAYCONFIG_PATH_INFO>,
    modes: Vec<DISPLAYCONFIG_MODE_INFO>,
    topology: DISPLAYCONFIG_TOPOLOGY_ID,
}

impl Desktop {
    fn read(flags: QUERY_DISPLAY_CONFIG_FLAGS) -> Result<Self, String> {
        let (mut np, mut nm) = (0, 0);
        unsafe { GetDisplayConfigBufferSizes(flags, &mut np, &mut nm) }
            .ok()
            .map_err(|e| e.to_string())?;
        let mut paths = vec![DISPLAYCONFIG_PATH_INFO::default(); np as usize];
        let mut modes = vec![DISPLAYCONFIG_MODE_INFO::default(); nm as usize];
        let mut topology = DISPLAYCONFIG_TOPOLOGY_ID::default();
        unsafe {
            QueryDisplayConfig(
                flags,
                &mut np,
                paths.as_mut_ptr(),
                &mut nm,
                modes.as_mut_ptr(),
                (flags == QDC_DATABASE_CURRENT).then_some(&mut topology),
            )
        }
        .ok()
        .map_err(|e| e.to_string())?;
        paths.truncate(np as usize);
        modes.truncate(nm as usize);
        Ok(Self {
            paths,
            modes,
            topology,
        })
    }

    fn primary(&self) -> Result<Source, String> {
        for p in &self.paths {
            let index = unsafe { p.sourceInfo.Anonymous.modeInfoIdx } as usize;
            if let Some(m) = self.modes.get(index)
                && m.infoType == DISPLAYCONFIG_MODE_INFO_TYPE_SOURCE
            {
                let position = unsafe { m.Anonymous.sourceMode.position };
                if position.x == 0 && position.y == 0 {
                    return Ok(Source {
                        adapter: p.sourceInfo.adapterId,
                        id: p.sourceInfo.id,
                    });
                }
            }
        }
        Err("No main display".into())
    }

    fn multiple() -> bool {
        Self::read(QDC_ALL_PATHS).is_ok_and(|d| {
            let mut targets = d
                .paths
                .iter()
                .filter(|p| p.targetInfo.targetAvailable.as_bool())
                .map(|p| (p.targetInfo.adapterId, p.targetInfo.id));
            targets
                .next()
                .is_some_and(|first| targets.any(|t| first != t))
        })
    }

    fn save(&self) -> Result<(), String> {
        let result = unsafe {
            SetDisplayConfig(
                Some(&self.paths),
                Some(&self.modes),
                SDC_USE_SUPPLIED_DISPLAY_CONFIG | SDC_APPLY | SDC_SAVE_TO_DATABASE,
            )
        };
        if result == 0 {
            Ok(())
        } else {
            Err(format!(
                "Windows could not apply the display layout ({result})"
            ))
        }
    }
}

fn project(mode: &str) -> Result<(), String> {
    let topology = match mode {
        "internal" => SDC_TOPOLOGY_INTERNAL,
        "clone" => SDC_TOPOLOGY_CLONE,
        "extend" => SDC_TOPOLOGY_EXTEND,
        "external" => SDC_TOPOLOGY_EXTERNAL,
        _ => return Err("Unknown projection".into()),
    };
    if !Desktop::multiple() {
        return Err("Connect a second display first".into());
    }
    for step in [SDC_VALIDATE, SDC_APPLY] {
        let result = unsafe { SetDisplayConfig(None, None, topology | step) };
        if result != 0 {
            return Err(format!("Windows refused this projection ({result})"));
        }
    }
    Ok(())
}

fn projection() -> Option<&'static str> {
    match Desktop::read(QDC_DATABASE_CURRENT).ok()?.topology {
        DISPLAYCONFIG_TOPOLOGY_INTERNAL => Some("internal"),
        DISPLAYCONFIG_TOPOLOGY_CLONE => Some("clone"),
        DISPLAYCONFIG_TOPOLOGY_EXTEND => Some("extend"),
        DISPLAYCONFIG_TOPOLOGY_EXTERNAL => Some("external"),
        _ => None,
    }
}

// Windows' per-source DPI requests are private. Check every field against the known scale
// steps and the public scale reading before offering any change. Never edit the registry.
const STEPS: [i32; 12] = [100, 125, 150, 175, 200, 225, 250, 300, 350, 400, 450, 500];

#[repr(C)]
struct ScaleQuery {
    header: DISPLAYCONFIG_DEVICE_INFO_HEADER,
    min: i32,
    current: i32,
    max: i32,
}

#[repr(C)]
struct ScaleSet {
    header: DISPLAYCONFIG_DEVICE_INFO_HEADER,
    step: i32,
}

fn steps(min: i32, current: i32, max: i32, actual: i32) -> Option<&'static [i32]> {
    if min > 0 || max < 0 || current < min || current > max {
        return None;
    }
    let available = STEPS.get(..=max.checked_sub(min)? as usize)?;
    (available[current.checked_sub(min)? as usize] == actual).then_some(available)
}

struct Scale {
    source: Source,
    current: i32,
    min: i32,
    available: &'static [i32],
}

impl Scale {
    fn read(source: Source) -> Option<Self> {
        let mut data = ScaleQuery {
            header: source.header::<ScaleQuery>(-3),
            min: i32::MAX,
            current: i32::MAX,
            max: i32::MAX,
        };
        if unsafe { DisplayConfigGetDeviceInfo(&mut data.header) } != 0 {
            return None;
        }
        let monitor = unsafe { MonitorFromPoint(POINT::default(), MONITOR_DEFAULTTOPRIMARY) };
        let (mut x, mut y) = (0, 0);
        unsafe { GetDpiForMonitor(monitor, MDT_EFFECTIVE_DPI, &mut x, &mut y) }.ok()?;
        if x != y || x > 480 || (x * 100) % 96 != 0 {
            return None;
        }
        let current = (x * 100 / 96) as i32;
        let available = steps(data.min, data.current, data.max, current)?;
        Some(Self {
            source,
            current,
            min: data.min,
            available,
        })
    }

    fn set(&self, percent: i32) -> Result<(), String> {
        let i = self
            .available
            .iter()
            .position(|&s| s == percent)
            .ok_or("Unsupported scale")?;
        let data = ScaleSet {
            header: self.source.header::<ScaleSet>(-4),
            step: self.min + i as i32,
        };
        let code = unsafe { DisplayConfigSetDeviceInfo(&data.header) };
        if code == 0 {
            Ok(())
        } else {
            Err(format!("Windows refused this scale ({code})"))
        }
    }
}

struct Modes {
    name: [u16; 32],
    current: DEVMODEW,
    sizes: BTreeSet<(u32, u32)>,
}

fn orientation(dm: &DEVMODEW) -> u32 {
    unsafe { dm.Anonymous1.Anonymous2.dmDisplayOrientation.0 }
}

fn rotate(dm: &mut DEVMODEW, degrees: u32) -> Result<(), String> {
    if !matches!(degrees, 0 | 90 | 180 | 270) {
        return Err("Unsupported rotation".into());
    }
    let quarter_turns = degrees / 90;
    if orientation(dm) % 2 != quarter_turns % 2 {
        std::mem::swap(&mut dm.dmPelsWidth, &mut dm.dmPelsHeight);
    }
    dm.Anonymous1.Anonymous2.dmDisplayOrientation = DEVMODE_DISPLAY_ORIENTATION(quarter_turns);
    Ok(())
}

impl Modes {
    fn read(source: Source) -> Result<Self, String> {
        let name = source.gdi()?;
        let read = |i| {
            let mut dm = DEVMODEW {
                dmSize: size_of::<DEVMODEW>() as u16,
                ..Default::default()
            };
            unsafe { EnumDisplaySettingsW(PCWSTR(name.as_ptr()), i, &mut dm) }
                .as_bool()
                .then_some(dm)
        };
        let current = read(ENUM_CURRENT_SETTINGS).ok_or("No display mode")?;
        let mut sizes = BTreeSet::from([(current.dmPelsWidth, current.dmPelsHeight)]);
        for index in 0.. {
            let Some(dm) = read(ENUM_DISPLAY_SETTINGS_MODE(index)) else {
                break;
            };
            if dm.dmBitsPerPel == current.dmBitsPerPel
                && unsafe { dm.Anonymous2.dmDisplayFlags } & 2 == 0
                && orientation(&dm) == orientation(&current)
                && dm.dmDisplayFrequency > 1
            {
                sizes.insert((dm.dmPelsWidth, dm.dmPelsHeight));
            }
        }
        Ok(Self {
            name,
            current,
            sizes,
        })
    }

    fn apply(&self, change: &Change) -> Result<(), String> {
        let mut dm = self.current;
        dm.dmFields = DM_PELSWIDTH
            | DM_PELSHEIGHT
            | DM_BITSPERPEL
            | DM_DISPLAYORIENTATION
            | DM_DISPLAYFREQUENCY;
        match *change {
            Change::Resolution { width, height } if self.sizes.contains(&(width, height)) => {
                (dm.dmPelsWidth, dm.dmPelsHeight) = (width, height)
            }
            Change::Rotation { degrees } => rotate(&mut dm, degrees)?,
            _ => return Err("Unsupported resolution".into()),
        }
        let switch = |mode: &DEVMODEW, flags| unsafe {
            ChangeDisplaySettingsExW(PCWSTR(self.name.as_ptr()), Some(mode), None, flags, None)
        };
        // A different resolution can require a different refresh rate. Try the current rate first.
        if switch(&dm, CDS_TEST) != DISP_CHANGE_SUCCESSFUL {
            dm.dmFields &= !DM_DISPLAYFREQUENCY;
            if switch(&dm, CDS_TEST) != DISP_CHANGE_SUCCESSFUL {
                return Err("Windows does not offer this display mode".into());
            }
        }
        let result = switch(&dm, CDS_TYPE(0));
        if result == DISP_CHANGE_SUCCESSFUL {
            Ok(())
        } else {
            Err(format!("Windows refused this mode ({})", result.0))
        }
    }
}

enum Restore {
    Desktop(Desktop),
    Scale(Scale),
    #[cfg(test)]
    Probe(std::sync::mpsc::Sender<bool>),
}

impl Restore {
    fn revert(&self) -> Result<(), String> {
        match self {
            Self::Desktop(d) => d.save(),
            Self::Scale(s) => s.set(s.current),
            #[cfg(test)]
            Self::Probe(tx) => tx.send(false).map_err(|e| e.to_string()),
        }
    }

    fn keep(&self) -> Result<(), String> {
        #[cfg(test)]
        if let Self::Probe(tx) = self {
            return tx.send(true).map_err(|e| e.to_string());
        }
        // Scale is applied immediately. Save the temporary GDI mode or projection only on confirmation.
        if matches!(self, Self::Desktop(_)) {
            Desktop::read(QDC_ONLY_ACTIVE_PATHS)?.save()?;
        }
        Ok(())
    }
}

struct Trial {
    id: String,
    due: Instant,
    before: Restore,
}

fn finish(pending: &mut Option<Trial>, id: &str, keep: bool) -> Result<(), String> {
    let t = pending
        .as_ref()
        .filter(|t| t.id == id)
        .ok_or("This preview has ended")?;
    let expired = Instant::now() >= t.due;
    if keep && !expired {
        t.before.keep()?;
    } else {
        t.before.revert()?;
    }
    *pending = None;
    display::changed();
    if keep && expired {
        return Err("This preview has ended".into());
    }
    Ok(())
}

fn rollback(id: Option<&str>) {
    for attempt in 0..3 {
        let mut pending = TRIAL.lock().unwrap_or_else(|e| e.into_inner());
        let Some(t) = &*pending else { return };
        if id.is_some_and(|i| i != t.id) {
            return;
        }
        let id = t.id.clone();
        let Err(e) = finish(&mut pending, &id, false) else {
            return;
        };
        if attempt == 2 {
            // Unplugging a monitor can make the previous layout impossible. Ask Windows for
            // a saved layout matching the currently attached monitors, then allow new commands.
            if matches!(pending.take().map(|t| t.before), Some(Restore::Desktop(_))) {
                let _ =
                    unsafe { SetDisplayConfig(None, None, SDC_USE_DATABASE_CURRENT | SDC_APPLY) };
            }
            crate::log(&format!("Display rollback failed: {e}"));
            return;
        }
        drop(pending);
        std::thread::sleep(Duration::from_millis(500));
    }
}

pub fn disconnect() {
    rollback(None)
}

pub fn stable(f: impl FnOnce() -> Result<(), String>) -> Result<(), String> {
    let pending = TRIAL.lock().unwrap_or_else(|e| e.into_inner());
    if pending.is_some() {
        return Err("Confirm or revert the display preview first".into());
    }
    f()
}

fn preview(change: Change, pending: &mut Option<Trial>) -> Result<(), String> {
    if pending.is_some() {
        return Err("Confirm or revert the display preview first".into());
    }
    let desktop = Desktop::read(QDC_ONLY_ACTIVE_PATHS)?;
    let source = desktop.primary()?;
    let before = match change {
        Change::Scale { percent } => {
            let scale = Scale::read(source).ok_or("This display does not offer scale settings")?;
            scale.set(percent)?;
            Restore::Scale(scale)
        }
        Change::Projection { mode } => {
            project(&mode)?;
            Restore::Desktop(desktop)
        }
        _ => {
            Modes::read(source)?.apply(&change)?;
            Restore::Desktop(desktop)
        }
    };
    let id = crate::proto::hex(&crate::pairing::random::<8>());
    *pending = Some(Trial {
        id: id.clone(),
        due: Instant::now() + PREVIEW,
        before,
    });
    let timer_id = id.clone();
    if std::thread::Builder::new()
        .spawn(move || {
            std::thread::sleep(PREVIEW);
            rollback(Some(&timer_id));
        })
        .is_err()
    {
        finish(pending, &id, false)?;
        return Err("Cannot start the display preview".into());
    }
    display::changed();
    Ok(())
}

pub fn request(args: &Value) -> Result<Value, String> {
    let mut pending = TRIAL.lock().unwrap_or_else(|e| e.into_inner());
    if !args.is_null() {
        match serde_json::from_value::<Change>(args.clone())
            .map_err(|_| "Invalid display change")?
        {
            Change::Confirm { id, keep } => finish(&mut pending, &id, keep)?,
            change => preview(change, &mut pending)?,
        }
    }
    let source = Desktop::read(QDC_ONLY_ACTIVE_PATHS)?.primary()?;
    let modes = Modes::read(source)?;
    let current = &modes.current;
    let scale = Scale::read(source);
    let multiple = Desktop::multiple();
    Ok(json!({
        "width":current.dmPelsWidth,"height":current.dmPelsHeight,"hz":current.dmDisplayFrequency,
        "rotation":orientation(current)*90,
        "resolutions":modes.sizes.iter().rev().collect::<Vec<_>>(),
        "scale":scale.as_ref().map(|s|s.current),
        "scales":scale.map(|s|s.available).unwrap_or(&[]),
        "multiple":multiple,
        "projection":if multiple {projection()} else {None},
        "trial":pending.as_ref().map(|t|json!({"id": t.id, "remainingMs":t.due.saturating_duration_since(Instant::now()).as_millis()})),
    }))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stale_and_expired_confirmations_cannot_keep_a_mode() {
        let (tx, rx) = std::sync::mpsc::channel();
        let make = |due| {
            Some(Trial {
                id: "new".into(),
                due,
                before: Restore::Probe(tx.clone()),
            })
        };
        let mut p = make(Instant::now() + PREVIEW);
        assert!(finish(&mut p, "old", true).is_err());
        assert!(rx.try_recv().is_err());
        finish(&mut p, "new", true).unwrap();
        assert!(rx.try_recv().unwrap());
        assert!(p.is_none());
        p = make(Instant::now());
        assert!(finish(&mut p, "new", true).is_err());
        assert!(!rx.try_recv().unwrap());
        assert!(p.is_none());
        p = make(Instant::now() + PREVIEW);
        finish(&mut p, "new", false).unwrap();
        assert!(!rx.try_recv().unwrap());
    }

    #[test]
    fn rotations_swap_dimensions_only_across_landscape_and_portrait() {
        let mut mode = DEVMODEW {
            dmPelsWidth: 2560,
            dmPelsHeight: 1440,
            ..Default::default()
        };
        for degrees in [90, 270, 180, 0] {
            rotate(&mut mode, degrees).unwrap();
            assert_eq!(orientation(&mode) * 90, degrees);
            assert_eq!(
                mode.dmPelsWidth,
                if matches!(degrees, 90 | 270) {
                    1440
                } else {
                    2560
                }
            );
        }
        assert!(rotate(&mut mode, 45).is_err());
    }

    #[test]
    fn refuses_unknown_scale_formats() {
        assert_eq!(size_of::<ScaleQuery>(), 32);
        assert_eq!(size_of::<ScaleSet>(), 24);
        assert_eq!(steps(-1, 0, 2, 125), Some(&[100, 125, 150, 175][..]));
        assert!(steps(-1, 0, 2, 100).is_none());
        assert!(steps(i32::MIN, 0, 4, 100).is_none());
        assert!(steps(0, 1, 20, 125).is_none());
        assert!(steps(0, 7, 5, 125).is_none());
    }

    #[test]
    fn reads_shared_requests() {
        let r: Change = serde_json::from_str(include_str!(
            "../../../protocol/fixtures/display-modes-change.json"
        ))
        .unwrap();
        assert_eq!(
            r,
            Change::Resolution {
                width: 1920,
                height: 1080
            }
        );
        let c: Change = serde_json::from_str(include_str!(
            "../../../protocol/fixtures/display-modes-confirm.json"
        ))
        .unwrap();
        assert_eq!(
            c,
            Change::Confirm {
                id: "a43b78186a006080".into(),
                keep: true
            }
        );
        assert!(
            serde_json::from_str::<Change>(r#"{"action":"scale","percent":125,"keep":true}"#)
                .is_err()
        );
    }

    #[test]
    fn queries_this_display_if_present() {
        use windows::Win32::UI::HiDpi::{
            DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2, SetThreadDpiAwarenessContext,
        };
        // Match the DPI awareness that tray::create sets before helper requests arrive.
        let previous =
            unsafe { SetThreadDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2) };
        if let Ok(v) = request(&Value::Null) {
            eprintln!("{v}");
            assert!(
                v["resolutions"]
                    .as_array()
                    .unwrap()
                    .contains(&json!([v["width"], v["height"]]))
            );
            assert!(v["trial"].is_null());
        }
        let _ = unsafe { SetThreadDpiAwarenessContext(previous) };
    }
}
