//! Keeps the tray helper running in the session of whoever is signed in at the PC's own screen: started at
//! sign-in, started again if it stops, moved when another user takes the screen.

use windows::Win32::Foundation::{CloseHandle, HANDLE, WAIT_OBJECT_0};
use windows::Win32::System::Environment::{CreateEnvironmentBlock, DestroyEnvironmentBlock};
use windows::Win32::System::RemoteDesktop::{WTSGetActiveConsoleSessionId, WTSQueryUserToken};
use windows::Win32::System::Threading::{
    CREATE_NO_WINDOW, CREATE_UNICODE_ENVIRONMENT, CreateEventW, CreateProcessAsUserW, INFINITE,
    PROCESS_INFORMATION, STARTUPINFOW, SetEvent, TerminateProcess, WaitForMultipleObjects,
    WaitForSingleObject,
};
use windows::core::PWSTR;

pub struct Supervisor {
    /// Set by the service's control handler on every session change, and on stop.
    pub wake: HANDLE,
    stop: std::sync::atomic::AtomicBool,
}

unsafe impl Send for Supervisor {}
unsafe impl Sync for Supervisor {}

fn launch(session: u32) -> Result<HANDLE, String> {
    unsafe {
        let mut token = HANDLE::default();
        WTSQueryUserToken(session, &mut token)
            .map_err(|e| format!("no user in session {session}: {e}"))?;
        let mut env = std::ptr::null_mut();
        let env_ok = CreateEnvironmentBlock(&mut env, Some(token), false).is_ok();
        let exe = std::env::current_exe().map_err(|e| e.to_string())?;
        let mut cmd = super::wide(&format!("\"{}\" helper", exe.display()));
        let mut desktop = super::wide("winsta0\\default");
        let si = STARTUPINFOW {
            cb: size_of::<STARTUPINFOW>() as u32,
            lpDesktop: PWSTR(desktop.as_mut_ptr()),
            ..Default::default()
        };
        let mut pi = PROCESS_INFORMATION::default();
        let r = CreateProcessAsUserW(
            Some(token),
            None,
            Some(PWSTR(cmd.as_mut_ptr())),
            None,
            None,
            false,
            CREATE_NO_WINDOW | CREATE_UNICODE_ENVIRONMENT,
            if env_ok { Some(env) } else { None },
            None,
            &si,
            &mut pi,
        );
        if env_ok {
            let _ = DestroyEnvironmentBlock(env);
        }
        let _ = CloseHandle(token);
        r.map_err(|e| e.to_string())?;
        let _ = CloseHandle(pi.hThread);
        Ok(pi.hProcess)
    }
}

impl Supervisor {
    pub fn new() -> Result<Supervisor, String> {
        let wake = unsafe { CreateEventW(None, false, false, None) }.map_err(|e| e.to_string())?;
        Ok(Supervisor {
            wake,
            stop: false.into(),
        })
    }

    pub fn poke(&self) {
        unsafe {
            let _ = SetEvent(self.wake);
        }
    }

    pub fn stop(&self) {
        self.stop.store(true, std::sync::atomic::Ordering::SeqCst);
        self.poke();
    }

    pub fn run(&self) {
        let mut helper: Option<(HANDLE, u32)> = None;
        let mut quick_exits = 0u32;
        while !self.stop.load(std::sync::atomic::Ordering::SeqCst) {
            let session = unsafe { WTSGetActiveConsoleSessionId() };
            // A helper left in a session that no longer has the screen goes, so the new one can take the pipes.
            if let Some((p, s)) = helper
                && s != session
            {
                unsafe {
                    let _ = TerminateProcess(p, 0);
                    let _ = CloseHandle(p);
                }
                helper = None;
            }
            if helper.is_none() && session != u32::MAX {
                match launch(session) {
                    Ok(p) => helper = Some((p, session)),
                    Err(e) => crate::log(&format!("helper not started: {e}")),
                }
            }
            match helper {
                Some((p, _)) => {
                    let started = std::time::Instant::now();
                    let r = unsafe { WaitForMultipleObjects(&[p, self.wake], false, INFINITE) };
                    if r == WAIT_OBJECT_0 {
                        unsafe {
                            let _ = CloseHandle(p);
                        }
                        helper = None;
                        // The helper stopped by itself: start it again, more slowly if it keeps failing.
                        quick_exits = if started.elapsed().as_secs() < 30 {
                            quick_exits + 1
                        } else {
                            0
                        };
                        let pause = 1000 * u32::min(1 << quick_exits.min(6), 60);
                        unsafe { WaitForSingleObject(self.wake, pause) };
                    }
                }
                None => unsafe {
                    WaitForSingleObject(self.wake, INFINITE);
                },
            }
        }
        if let Some((p, _)) = helper {
            unsafe {
                let _ = TerminateProcess(p, 0);
                let _ = CloseHandle(p);
            }
        }
    }
}
