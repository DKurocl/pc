//! Sleep, Restart and Shut down (in the service) and Lock (in the user's session).

use crate::proto::TimerAction;
use windows::Win32::Foundation::{CloseHandle, HANDLE, LUID};
use windows::Win32::Security::{
    AdjustTokenPrivileges, LookupPrivilegeValueW, SE_PRIVILEGE_ENABLED, SE_SHUTDOWN_NAME,
    TOKEN_ADJUST_PRIVILEGES, TOKEN_PRIVILEGES, TOKEN_QUERY,
};
use windows::Win32::System::Power::SetSuspendState;
use windows::Win32::System::Shutdown::{
    InitiateShutdownW, LockWorkStation, SHTDN_REASON_FLAG_PLANNED, SHTDN_REASON_MAJOR_OTHER,
    SHUTDOWN_FORCE_OTHERS, SHUTDOWN_FORCE_SELF, SHUTDOWN_GRACE_OVERRIDE, SHUTDOWN_POWEROFF,
    SHUTDOWN_RESTART,
};
use windows::Win32::System::Threading::{GetCurrentProcess, OpenProcessToken};
use windows::core::PCWSTR;

fn enable_shutdown_privilege() -> Result<(), String> {
    unsafe {
        let mut token = HANDLE::default();
        OpenProcessToken(
            GetCurrentProcess(),
            TOKEN_ADJUST_PRIVILEGES | TOKEN_QUERY,
            &mut token,
        )
        .map_err(|e| e.to_string())?;
        let mut luid = LUID::default();
        let r = LookupPrivilegeValueW(PCWSTR::null(), SE_SHUTDOWN_NAME, &mut luid).and_then(|_| {
            let mut tp = TOKEN_PRIVILEGES {
                PrivilegeCount: 1,
                ..Default::default()
            };
            tp.Privileges[0].Luid = luid;
            tp.Privileges[0].Attributes = SE_PRIVILEGE_ENABLED;
            AdjustTokenPrivileges(token, false, Some(&tp), 0, None, None)
        });
        let _ = CloseHandle(token);
        r.map_err(|e| e.to_string())
    }
}

pub fn run(action: TimerAction) -> Result<(), String> {
    enable_shutdown_privilege()?;
    match action {
        TimerAction::Sleep => {
            // Not hibernate, not forced, wake events stay enabled (Wake-on-LAN must be able to wake it).
            if unsafe { SetSuspendState(0, 0, 0) } == 0 {
                return Err(windows::core::Error::from_thread().to_string());
            }
            Ok(())
        }
        TimerAction::Shutdown | TimerAction::Restart => {
            // Open apps are closed without waiting for them (SPEC.md 1.1): nobody is at the PC to answer them.
            let kind = if action == TimerAction::Restart {
                SHUTDOWN_RESTART
            } else {
                SHUTDOWN_POWEROFF
            };
            let flags =
                kind | SHUTDOWN_FORCE_OTHERS | SHUTDOWN_FORCE_SELF | SHUTDOWN_GRACE_OVERRIDE;
            let r = unsafe {
                InitiateShutdownW(
                    PCWSTR::null(),
                    PCWSTR::null(),
                    0,
                    flags,
                    SHTDN_REASON_MAJOR_OTHER | SHTDN_REASON_FLAG_PLANNED,
                )
            };
            if r == 0 {
                Ok(())
            } else {
                Err(windows::core::Error::from_hresult(
                    windows::Win32::Foundation::WIN32_ERROR(r).to_hresult(),
                )
                .to_string())
            }
        }
    }
}

pub fn lock() -> Result<(), String> {
    unsafe { LockWorkStation() }.map_err(|e| e.to_string())
}

// ---- Keep awake, power plans, sessions, firmware (M11a) ----

/// The power request held while the phone keeps the PC awake (its raw handle).
static AWAKE: std::sync::Mutex<Option<isize>> = std::sync::Mutex::new(None);

/// A power request, so `powercfg /requests` shows who holds the PC awake: "PC Agent: kept awake from the phone".
pub fn keep_awake(on: bool) -> Result<(), String> {
    use windows::Win32::System::Power::{
        PowerClearRequest, PowerCreateRequest, PowerRequestSystemRequired, PowerSetRequest,
    };
    use windows::Win32::System::Threading::{
        POWER_REQUEST_CONTEXT_SIMPLE_STRING, REASON_CONTEXT, REASON_CONTEXT_0,
    };
    let mut held = AWAKE.lock().unwrap_or_else(|e| e.into_inner());
    if on == held.is_some() {
        return Ok(());
    }
    unsafe {
        if let Some(raw) = held.take() {
            let h = HANDLE(raw as *mut _);
            let _ = PowerClearRequest(h, PowerRequestSystemRequired);
            let _ = CloseHandle(h);
            return Ok(());
        }
        let mut reason: Vec<u16> = "PC Agent: kept awake from the phone\0"
            .encode_utf16()
            .collect();
        let ctx = REASON_CONTEXT {
            Version: windows::Win32::System::SystemServices::POWER_REQUEST_CONTEXT_VERSION,
            Flags: POWER_REQUEST_CONTEXT_SIMPLE_STRING,
            Reason: REASON_CONTEXT_0 {
                SimpleReasonString: windows::core::PWSTR(reason.as_mut_ptr()),
            },
        };
        let h = PowerCreateRequest(&ctx).map_err(|e| e.to_string())?;
        if let Err(e) = PowerSetRequest(h, PowerRequestSystemRequired) {
            let _ = CloseHandle(h);
            return Err(e.to_string());
        }
        *held = Some(h.0 as isize);
    }
    Ok(())
}

fn guid_text(g: &windows::core::GUID) -> String {
    format!("{g:?}").to_lowercase()
}

/// Windows' power plans by their own names, and the active one.
pub fn plans() -> (Vec<crate::proto::PowerPlan>, Option<String>) {
    use windows::Win32::System::Power::{
        ACCESS_SCHEME, PowerEnumerate, PowerGetActiveScheme, PowerReadFriendlyName,
    };
    let mut out = Vec::new();
    unsafe {
        for i in 0..64u32 {
            let mut g = windows::core::GUID::zeroed();
            let mut size = std::mem::size_of::<windows::core::GUID>() as u32;
            let r = PowerEnumerate(
                None,
                None,
                None,
                ACCESS_SCHEME,
                i,
                Some(&mut g as *mut _ as *mut u8),
                &mut size,
            );
            if r.is_err() {
                break;
            }
            let mut len = 0u32;
            let _ = PowerReadFriendlyName(None, Some(&g), None, None, None, &mut len);
            let mut buf = vec![0u8; len as usize];
            let name = if len > 0
                && PowerReadFriendlyName(
                    None,
                    Some(&g),
                    None,
                    None,
                    Some(buf.as_mut_ptr()),
                    &mut len,
                )
                .is_ok()
            {
                let wide: Vec<u16> = buf
                    .as_chunks::<2>()
                    .0
                    .iter()
                    .map(|c| u16::from_le_bytes(*c))
                    .take_while(|&c| c != 0)
                    .collect();
                String::from_utf16_lossy(&wide)
            } else {
                guid_text(&g)
            };
            out.push(crate::proto::PowerPlan {
                id: guid_text(&g),
                name,
            });
        }
        let mut active: *mut windows::core::GUID = std::ptr::null_mut();
        let id = if PowerGetActiveScheme(None, &mut active).is_ok() && !active.is_null() {
            let t = guid_text(&*active);
            let _ = windows::Win32::Foundation::LocalFree(Some(
                windows::Win32::Foundation::HLOCAL(active as *mut _),
            ));
            Some(t)
        } else {
            None
        };
        (out, id)
    }
}

pub fn set_plan(id: &str) -> Result<(), String> {
    use windows::Win32::System::Power::PowerSetActiveScheme;
    let g = windows::core::GUID::try_from(id).map_err(|_| "not a plan id".to_string())?;
    unsafe { PowerSetActiveScheme(None, Some(&g)) }
        .ok()
        .map_err(|e| e.to_string())
}

/// Sign out or switch user on the console session, from the service.
pub fn session(action: crate::proto::SessionAction) -> Result<(), String> {
    use windows::Win32::System::RemoteDesktop::{
        WTS_CURRENT_SERVER_HANDLE, WTSDisconnectSession, WTSGetActiveConsoleSessionId,
        WTSLogoffSession,
    };
    let id = unsafe { WTSGetActiveConsoleSessionId() };
    if id == u32::MAX {
        return Err("no console session".into());
    }
    match action {
        crate::proto::SessionAction::SignOut => unsafe {
            WTSLogoffSession(Some(WTS_CURRENT_SERVER_HANDLE), id, false)
        },
        crate::proto::SessionAction::Switch => unsafe {
            WTSDisconnectSession(Some(WTS_CURRENT_SERVER_HANDLE), id, false)
        },
    }
    .map_err(|e| e.to_string())
}

/// Restarts into the UEFI settings (`shutdown /r /fw`), the one way Windows offers it.
pub fn firmware() -> Result<(), String> {
    use std::os::windows::process::CommandExt;
    let status = std::process::Command::new("shutdown")
        .args(["/r", "/fw", "/t", "0"])
        .creation_flags(0x0800_0000)
        .status()
        .map_err(|e| e.to_string())?;
    if status.success() {
        Ok(())
    } else {
        Err(format!("shutdown /fw exited with {status}"))
    }
}

/// Windows' offset from UTC now, in seconds east, daylight saving included.
pub fn utc_offset() -> i64 {
    use windows::Win32::System::Time::{GetTimeZoneInformation, TIME_ZONE_INFORMATION};
    let mut tz = TIME_ZONE_INFORMATION::default();
    // 2 is TIME_ZONE_ID_DAYLIGHT; 0 and 1 use the standard bias.
    let id = unsafe { GetTimeZoneInformation(&mut tz) };
    let extra = if id == 2 {
        tz.DaylightBias
    } else {
        tz.StandardBias
    };
    -i64::from(tz.Bias + extra) * 60
}

/// Seconds since the user of this session last touched the mouse or keyboard (in the user's session).
pub fn idle_seconds() -> Result<u64, String> {
    use windows::Win32::System::SystemInformation::GetTickCount;
    use windows::Win32::UI::Input::KeyboardAndMouse::{GetLastInputInfo, LASTINPUTINFO};
    let mut info = LASTINPUTINFO {
        cbSize: std::mem::size_of::<LASTINPUTINFO>() as u32,
        dwTime: 0,
    };
    if !unsafe { GetLastInputInfo(&mut info) }.as_bool() {
        return Err("GetLastInputInfo failed".into());
    }
    Ok(u64::from(unsafe { GetTickCount() }.wrapping_sub(info.dwTime)) / 1000)
}

#[cfg(test)]
mod tests {
    /// On a real Windows: the plans read, the active one among them, and keep awake shows in `powercfg /requests`.
    /// Run by hand: `cargo test --bin pc-agent win::power -- --ignored --nocapture`.
    #[test]
    #[ignore]
    fn reads_plans_and_holds_awake() {
        let (plans, active) = super::plans();
        println!("{plans:?} active {active:?}");
        assert!(!plans.is_empty());
        assert!(plans.iter().any(|p| Some(&p.id) == active.as_ref()));
        super::keep_awake(true).unwrap();
        let out = std::process::Command::new("powercfg")
            .arg("/requests")
            .output()
            .unwrap();
        println!("{}", String::from_utf8_lossy(&out.stdout));
        super::keep_awake(false).unwrap();
        println!(
            "offset {} idle {:?}",
            super::utc_offset(),
            super::idle_seconds()
        );
        assert!(super::idle_seconds().is_ok());
    }
}
