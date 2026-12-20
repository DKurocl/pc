//! The main display's ICC profile and the NVIDIA driver's sync settings, read only on demand.
use serde_json::{Value, json};
use windows::Win32::Foundation::{HLOCAL, LUID, LocalFree};
use windows::Win32::UI::ColorSystem::*;
use windows::core::{PCWSTR, PWSTR};

struct Display {
    adapter: LUID,
    source: u32,
    name: String,
    hdr: bool,
}

impl Display {
    fn subtype(&self) -> COLORPROFILESUBTYPE {
        if self.hdr {
            CPST_EXTENDED_DISPLAY_COLOR_MODE
        } else {
            CPST_STANDARD_DISPLAY_COLOR_MODE
        }
    }

    fn profiles(&self, scope: WCS_PROFILE_MANAGEMENT_SCOPE) -> windows::core::Result<Vec<String>> {
        let mut list: *mut PWSTR = std::ptr::null_mut();
        let mut count = 0;
        unsafe {
            ColorProfileGetDisplayList(scope, self.adapter, self.source, &mut list, &mut count)?;
            if list.is_null() {
                return Ok(vec![]);
            }
            let mut names = std::slice::from_raw_parts(list, count as usize)
                .iter()
                .filter(|name| !name.is_null())
                .filter_map(|p| p.to_string().ok())
                .filter(|name| icc(name))
                .collect::<Vec<_>>();
            let _ = LocalFree(Some(HLOCAL(list.cast())));
            names.sort();
            names.dedup();
            Ok(names)
        }
    }

    fn current(&self, scope: WCS_PROFILE_MANAGEMENT_SCOPE) -> Option<String> {
        unsafe {
            let p = ColorProfileGetDisplayDefault(
                scope,
                self.adapter,
                self.source,
                CPT_ICC,
                self.subtype(),
            )
            .ok()?;
            if p.is_null() {
                return None;
            }
            let name = p.to_string().ok();
            let _ = LocalFree(Some(HLOCAL(p.0.cast())));
            name.filter(|n| !n.is_empty())
        }
    }

    fn select(&self, scope: WCS_PROFILE_MANAGEMENT_SCOPE, name: &str) -> Result<(), String> {
        let wide: Vec<_> = name.encode_utf16().chain(Some(0)).collect();
        unsafe {
            ColorProfileSetDisplayDefaultAssociation(
                scope,
                PCWSTR(wide.as_ptr()),
                CPT_ICC,
                self.subtype(),
                self.adapter,
                self.source,
            )
        }
        .map_err(|_| {
            "Windows refused this profile. Check the color settings for this display and user."
                .to_string()
        })?;
        if self.current(scope).as_deref() != Some(name) {
            return Err("Windows did not confirm the new profile".into());
        }
        Ok(())
    }
}

fn icc(name: &str) -> bool {
    let lower = name.to_ascii_lowercase();
    !name.contains(['\\', '/', ':', '\0']) && (lower.ends_with(".icc") || lower.ends_with(".icm"))
}

fn selected<'a>(
    args: &Value,
    monitor: &str,
    hdr: bool,
    names: &'a [String],
) -> Result<&'a str, String> {
    if args["monitor"] != monitor || args["hdr"] != hdr {
        return Err("The main display changed. Refresh and try again.".into());
    }
    names
        .iter()
        .find(|name| args["profile"] == name.as_str())
        .map(String::as_str)
        .ok_or_else(|| "This profile is not associated with the main display".into())
}

pub fn request(args: &Value) -> Result<Value, String> {
    let (adapter, source, name, hdr) = super::display::color_context()?;
    let d = Display {
        adapter,
        source,
        name,
        hdr,
    };
    let scope = unsafe { ColorProfileGetDisplayUserScope(adapter, source) }.ok();
    let profiles = scope.and_then(|s| d.profiles(s).ok());
    if !args.is_null() {
        let name = selected(args, &d.name, hdr, profiles.as_deref().unwrap_or_default())?;
        super::modes::stable(|| {
            d.select(scope.ok_or("Cannot read Windows color settings")?, name)
        })?;
    }
    let current = scope.and_then(|s| d.current(s));
    let sync = nvidia::read();
    Ok(
        json!({"monitor":d.name,"hdr":hdr,"current":current,"profiles":profiles,
        "gsync":sync.gsync,"vsync":sync.vsync,"vrr":sync.vrr}),
    )
}

// Only the function IDs exported in NVIDIA/nvapi's nvapi_interface.h. No driver setting writes.
mod nvidia {
    use std::ffi::c_void;
    use windows::Win32::Foundation::FreeLibrary;
    use windows::Win32::System::LibraryLoader::{
        GetProcAddress, LOAD_LIBRARY_SEARCH_SYSTEM32, LoadLibraryExW,
    };
    use windows::core::{s, w};

    type Handle = *mut c_void;
    type Query = unsafe extern "C" fn(u32) -> Option<unsafe extern "C" fn()>;
    type Status = unsafe extern "C" fn() -> i32;

    #[derive(Default)]
    pub(super) struct Settings {
        pub gsync: Option<&'static str>,
        pub vsync: Option<&'static str>,
        pub vrr: Option<&'static str>,
    }

    // NVDRS_SETTING_V1 has 4-byte packing. Both unions hold a 4096-byte blob and its size.
    #[repr(C)]
    struct DriverSetting {
        version: u32,
        name: [u16; 2048],
        id: u32,
        kind: u32,
        location: u32,
        predefined: u32,
        valid: u32,
        default_value: [u32; 1025],
        current_value: [u32; 1025],
    }

    #[repr(C)]
    struct VrrInfo {
        version: u32,
        flags: u32,
        reserved: [u32; 4],
    }

    fn version<T>() -> u32 {
        (1 << 16) | size_of::<T>() as u32
    }

    fn vrr(q: Query) -> Option<&'static str> {
        unsafe {
            let primary: unsafe extern "C" fn(*mut u32) -> i32 =
                std::mem::transmute(q(0x1e9d8a31)?);
            let info: unsafe extern "C" fn(u32, *mut VrrInfo) -> i32 =
                std::mem::transmute(q(0xdf8fda57)?);
            let mut id = 0;
            let mut v = VrrInfo {
                version: version::<VrrInfo>(),
                flags: 0,
                reserved: [0; 4],
            };
            if primary(&mut id) != 0 || info(id, &mut v) != 0 {
                return None;
            }
            Some(if v.flags & 16 != 0 {
                "active"
            } else if v.flags & 1 != 0 {
                "enabled"
            } else if v.flags & 2 != 0 {
                "off"
            } else {
                "unsupported"
            })
        }
    }

    pub(super) fn vsync(value: u32) -> Option<&'static str> {
        Some(match value {
            0x60925292 => "app",
            0x08416747 => "off",
            0x47814940 => "on",
            0x32610244 => "half",
            0x71271021 => "third",
            0x13245256 => "quarter",
            0x18888888 => "fast",
            _ => return None,
        })
    }

    fn global(q: Query, settings: &mut Settings) -> Option<()> {
        unsafe {
            let create: unsafe extern "C" fn(*mut Handle) -> i32 =
                std::mem::transmute(q(0x0694d52e)?);
            let load: unsafe extern "C" fn(Handle) -> i32 = std::mem::transmute(q(0x375dbd6b)?);
            let global: unsafe extern "C" fn(Handle, *mut Handle) -> i32 =
                std::mem::transmute(q(0x617bff9f)?);
            let get: unsafe extern "C" fn(Handle, Handle, u32, *mut DriverSetting) -> i32 =
                std::mem::transmute(q(0x73bf8338)?);
            let destroy: unsafe extern "C" fn(Handle) -> i32 = std::mem::transmute(q(0xdad9cff8)?);
            let mut session = std::ptr::null_mut();
            let mut profile = std::ptr::null_mut();
            if create(&mut session) != 0 {
                return None;
            }
            if load(session) == 0 && global(session, &mut profile) == 0 {
                let setting = |id| {
                    let mut v: DriverSetting = std::mem::zeroed();
                    v.version = version::<DriverSetting>();
                    (get(session, profile, id, &mut v) == 0 && v.kind == 0)
                        .then_some(v.current_value[0])
                };
                settings.gsync = match setting(0x1194f158) {
                    Some(0) => Some("off"),
                    Some(1) => Some("fullscreen"),
                    Some(2) => Some("windowed"),
                    _ => None,
                };
                settings.vsync = setting(0x00a879cf).and_then(vsync);
            }
            destroy(session);
            Some(())
        }
    }

    pub(super) fn read() -> Settings {
        let mut settings = Settings::default();
        unsafe {
            let Ok(lib) = LoadLibraryExW(w!("nvapi64.dll"), None, LOAD_LIBRARY_SEARCH_SYSTEM32)
            else {
                return settings;
            };
            if let Some(entry) = GetProcAddress(lib, s!("nvapi_QueryInterface")) {
                let q: Query = std::mem::transmute(entry);
                if let (Some(init), Some(unload)) = (q(0x0150e828), q(0xd22bdd7e)) {
                    let init: Status = std::mem::transmute(init);
                    let unload: Status = std::mem::transmute(unload);
                    if init() == 0 {
                        settings.vrr = vrr(q);
                        let _ = global(q, &mut settings);
                        unload();
                    }
                }
            }
            let _ = FreeLibrary(lib);
        }
        settings
    }

    #[test]
    fn driver_abi_and_values() {
        assert_eq!(size_of::<DriverSetting>(), 12320);
        assert_eq!(size_of::<VrrInfo>(), 24);
        assert_eq!(vsync(0x60925292), Some("app"));
        assert_eq!(vsync(0x08416747), Some("off"));
        assert_eq!(vsync(0x47814940), Some("on"));
        assert_eq!(vsync(0), None);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn only_current_display_profiles() {
        let mut choice: Value = serde_json::from_str(include_str!(
            "../../../protocol/fixtures/display-color-change.json"
        ))
        .unwrap();
        let list = vec!["sRGB Color Space Profile.icm".to_string()];
        assert_eq!(
            selected(&choice, "Odyssey G5", false, &list).unwrap(),
            list[0]
        );
        assert!(selected(&choice, "Other", false, &list).is_err());
        assert!(selected(&choice, "Odyssey G5", true, &list).is_err());
        choice["profile"] = json!("other.icm");
        assert!(selected(&choice, "Odyssey G5", false, &list).is_err());
        assert!(!icc(r"..\a.icm") && !icc("printer.exe") && icc("Display.ICC"));
    }

    #[test]
    fn read_local_color_if_present() {
        if let Ok(v) = request(&Value::Null) {
            eprintln!("{v}");
            assert!(v["monitor"].is_string());
            assert!(v["profiles"].is_null() || v["profiles"].is_array());
        }
    }
}
