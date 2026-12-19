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
