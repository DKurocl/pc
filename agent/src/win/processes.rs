//! Per-user activity and control. Never ask the system service to open a process.
use crate::processes::{Command, Priority, identity};
use serde_json::{Value, json};
use std::{
    collections::HashMap,
    ptr,
    time::{Duration, Instant},
};
use windows::Win32::{
    Foundation::{CloseHandle, FILETIME, HANDLE, HWND, LPARAM, WAIT_TIMEOUT, WPARAM},
    Graphics::Dwm::{DWMWA_CLOAKED, DwmGetWindowAttribute},
    Security::{
        EqualSid, GetTokenInformation, PSID, TOKEN_QUERY, TOKEN_USER, TokenElevation,
        TokenSessionId, TokenUser,
    },
    System::{
        ProcessStatus::{K32EnumProcesses, K32GetProcessMemoryInfo, PROCESS_MEMORY_COUNTERS},
        SystemInformation::GetWindowsDirectoryW,
        Threading::*,
    },
    UI::WindowsAndMessaging::*,
};
use windows::core::{BOOL, PWSTR};

const GONE: &str = "This process has ended or is protected. Refresh the list.";
const NO_WINDOW: &str = "The app no longer has an open window";

struct Owned(HANDLE);
impl Drop for Owned {
    fn drop(&mut self) {
        let _ = unsafe { CloseHandle(self.0) };
    }
}

// The token's SID points into the TokenUser result. Keep that storage at a stable address.
struct Owner {
    user: Box<[usize; 32]>,
    session: u32,
    elevated: u32,
}
impl Owner {
    fn read(h: HANDLE) -> Option<Self> {
        let mut raw = HANDLE::default();
        let mut len = 0;
        unsafe {
            OpenProcessToken(h, TOKEN_QUERY, &mut raw).ok()?;
            let token = Owned(raw);
            let mut user = Box::new([0usize; 32]);
            GetTokenInformation(
                token.0,
                TokenUser,
                Some(user.as_mut_ptr().cast()),
                size_of_val(user.as_ref()) as u32,
                &mut len,
            )
            .ok()?;
            let mut session = 0u32;
            let mut elevated = 0u32;
            GetTokenInformation(
                token.0,
                TokenSessionId,
                Some(ptr::from_mut(&mut session).cast()),
                4,
                &mut len,
            )
            .ok()?;
            GetTokenInformation(
                token.0,
                TokenElevation,
                Some(ptr::from_mut(&mut elevated).cast()),
                4,
                &mut len,
            )
            .ok()?;
            Some(Self {
                user,
                session,
                elevated,
            })
        }
    }
    fn sid(&self) -> PSID {
        unsafe { (*self.user.as_ptr().cast::<TOKEN_USER>()).User.Sid }
    }
    fn allows(&self, other: &Self) -> bool {
        self.session != 0
            && self.session == other.session
            && other.elevated == 0
            && unsafe { EqualSid(self.sid(), other.sid()) }.is_ok()
    }
}

pub(super) fn same_user(pid: u32) -> bool {
    let Some(me) = Owner::read(unsafe { GetCurrentProcess() }) else {
        return false;
    };
    let Ok(h) = (unsafe { OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid) }) else {
        return false;
    };
    let peer = Owned(h);
    Owner::read(peer.0).is_some_and(|o| me.allows(&o))
}

fn app_name<'a>(path: &'a str, windows: &str) -> Option<&'a str> {
    let lower = path.to_lowercase();
    let name = path.rsplit('\\').next()?;
    if !lower.ends_with(".exe")
        || lower.starts_with(windows)
        || lower.contains("\\windowsapps\\microsoftwindows.")
        || lower.contains("\\windows defender\\")
        || lower.contains("\\windows security\\")
        || lower.contains("\\microsoft\\windows defender\\")
        || matches!(
            name.to_ascii_lowercase().as_str(),
            "explorer.exe"
                | "pc-agent.exe"
                | "winlogon.exe"
                | "csrss.exe"
                | "lsass.exe"
                | "dwm.exe"
                | "sihost.exe"
                | "services.exe"
                | "smss.exe"
                | "svchost.exe"
                | "wininit.exe"
                | "taskmgr.exe"
                | "conhost.exe"
                | "ctfmon.exe"
        )
    {
        return None;
    }
    Some(name)
}

struct Session {
    owner: Owner,
    windows: String,
}

impl Session {
    fn current() -> Result<Self, String> {
        super::mirror::available()?;
        let owner = Owner::read(unsafe { GetCurrentProcess() })
            .ok_or("Cannot read the signed-in account")?;
        let mut path = [0u16; 512];
        let n = unsafe { GetWindowsDirectoryW(Some(&mut path)) } as usize;
        if n == 0 || n >= path.len() {
            return Err("Cannot identify the Windows directory".into());
        }
        Ok(Self {
            owner,
            windows: format!("{}\\", String::from_utf16_lossy(&path[..n]).to_lowercase()),
        })
    }

    fn inspect(&self, pid: u32, rights: PROCESS_ACCESS_RIGHTS) -> Option<App> {
        if pid <= 4 || pid == std::process::id() {
            return None;
        }
        unsafe {
            let h = Owned(
                OpenProcess(
                    PROCESS_QUERY_LIMITED_INFORMATION | PROCESS_SYNCHRONIZE | rights,
                    false,
                    pid,
                )
                .ok()?,
            );
            let mut critical = BOOL::default();
            IsProcessCritical(h.0, &mut critical).ok()?;
            if critical.as_bool() || !self.owner.allows(&Owner::read(h.0)?) {
                return None;
            }
            let mut path = [0u16; 2048];
            let mut len = path.len() as u32;
            QueryFullProcessImageNameW(h.0, PROCESS_NAME_WIN32, PWSTR(path.as_mut_ptr()), &mut len)
                .ok()?;
            let path = String::from_utf16_lossy(&path[..len as usize]);
            let name = app_name(&path, &self.windows)?.to_string();
            let (start, cpu) = times(h.0)?;
            Some(App {
                h,
                pid,
                start,
                cpu,
                name,
                read: Instant::now(),
            })
        }
    }

    fn get(&self, id: &str, rights: PROCESS_ACCESS_RIGHTS) -> Result<App, String> {
        let (pid, start) = identity(id).ok_or(GONE)?;
        self.inspect(pid, rights)
            .filter(|a| a.start == start && a.running())
            .ok_or_else(|| GONE.into())
    }

    fn snapshot(&self) -> Result<Vec<Value>, String> {
        let mut pids = vec![0u32; 1024];
        loop {
            let mut bytes = 0;
            let cap = size_of_val(pids.as_slice()) as u32;
            unsafe { K32EnumProcesses(pids.as_mut_ptr(), cap, &mut bytes) }
                .ok()
                .map_err(|_| "Cannot read processes")?;
            if bytes < cap {
                pids.truncate(bytes as usize / 4);
                break;
            }
            if pids.len() >= 65536 {
                return Err("Too many processes".into());
            }
            pids.resize(pids.len() * 2, 0);
        }
        let samples: Vec<_> = pids
            .into_iter()
            .filter_map(|pid| self.inspect(pid, PROCESS_ACCESS_RIGHTS(0)))
            .collect();
        if samples.len() > 4096 {
            return Err("Too many user processes".into());
        }
        std::thread::sleep(Duration::from_millis(350));
        let wins = windows()?;
        let cores = unsafe { GetActiveProcessorCount(ALL_PROCESSOR_GROUPS) }.max(1);
        let mut out = Vec::new();
        for app in samples {
            if !app.running() {
                continue;
            }
            let Some((_, now)) = times(app.h.0) else {
                continue;
            };
            let cpu = load(now.saturating_sub(app.cpu), app.read.elapsed(), cores);
            let mut mem = PROCESS_MEMORY_COUNTERS {
                cb: size_of::<PROCESS_MEMORY_COUNTERS>() as u32,
                ..Default::default()
            };
            let cb = mem.cb;
            let memory = unsafe { K32GetProcessMemoryInfo(app.h.0, &mut mem, cb) }
                .as_bool()
                .then_some(mem.WorkingSetSize / 1048576);
            let class = PROCESS_CREATION_FLAGS(unsafe { GetPriorityClass(app.h.0) });
            let priority = match class {
                IDLE_PRIORITY_CLASS => Some(Priority::Low),
                BELOW_NORMAL_PRIORITY_CLASS => Some(Priority::BelowNormal),
                NORMAL_PRIORITY_CLASS => Some(Priority::Normal),
                ABOVE_NORMAL_PRIORITY_CLASS => Some(Priority::AboveNormal),
                _ => None,
            };
            let app_windows = wins.get(&app.pid).map(Vec::as_slice).unwrap_or_default();
            let hung = app_windows
                .iter()
                .any(|&hwnd| unsafe { IsHungAppWindow(hwnd) }.as_bool());
            out.push(json!({"id":format!("{}:{}",app.pid,app.start),"name":app.name,
                "cpu":cpu,"memory":memory,"priority":priority,"windows":app_windows.len(),"hung":hung}));
        }
        super::mirror::available()?;
        Ok(out)
    }

    fn act(&self, cmd: Command) -> Result<String, String> {
        match cmd {
            Command::Priority { id, level } => {
                let app = self.get(&id, PROCESS_SET_INFORMATION)?;
                let class = match level {
                    Priority::Low => IDLE_PRIORITY_CLASS,
                    Priority::BelowNormal => BELOW_NORMAL_PRIORITY_CLASS,
                    Priority::Normal => NORMAL_PRIORITY_CLASS,
                    Priority::AboveNormal => ABOVE_NORMAL_PRIORITY_CLASS,
                };
                unsafe { SetPriorityClass(app.h.0, class) }
                    .map_err(|_| "Windows refused this priority")?;
                Ok(format!("Priority changed for {}", app.name))
            }
            Command::Close { id } => {
                let app = self.get(&id, PROCESS_ACCESS_RIGHTS(0))?;
                if !app.close(&windows()?) {
                    return Err(NO_WINDOW.into());
                }
                Ok(format!("Asked {} to close", app.name))
            }
            Command::EndHung { id } => {
                let app = self.get(&id, PROCESS_TERMINATE)?;
                let wins = windows()?;
                if !wins.get(&app.pid).is_some_and(|list| {
                    list.iter().any(|&w| {
                        window_pid(w) == Some(app.pid) && unsafe { IsHungAppWindow(w) }.as_bool()
                    })
                }) {
                    return Err("Windows no longer reports the app as unresponsive".into());
                }
                unsafe { TerminateProcess(app.h.0, 1) }
                    .map_err(|_| "Windows refused to end this process")?;
                Ok(format!("Asked Windows to end {}", app.name))
            }
            Command::CloseOthers { id, targets } => {
                let keep = self.get(&id, PROCESS_ACCESS_RIGHTS(0))?;
                let wins = windows()?;
                if !wins.contains_key(&keep.pid) {
                    return Err(NO_WINDOW.into());
                }
                let mut n = 0;
                for other in &targets {
                    if !keep.running() {
                        break;
                    }
                    if let Ok(app) = self.get(other, PROCESS_ACCESS_RIGHTS(0))
                        && !app.name.eq_ignore_ascii_case(&keep.name)
                        && app.close(&wins)
                    {
                        n += 1;
                    }
                }
                Ok(format!(
                    "Sent close requests to {n} of {} processes",
                    targets.len()
                ))
            }
        }
    }
}

fn load(ticks: u64, elapsed: Duration, cores: u32) -> f64 {
    let percent = ticks as f64 / (elapsed.as_secs_f64() * 100_000.0 * cores as f64);
    (percent.clamp(0.0, 100.0) * 10.0).round() / 10.0
}

fn times(h: HANDLE) -> Option<(u64, u64)> {
    let mut t = [FILETIME::default(); 4];
    let [start, exit, kernel, user] = &mut t;
    unsafe { GetProcessTimes(h, start, exit, kernel, user) }.ok()?;
    let ticks = |f: &FILETIME| (u64::from(f.dwHighDateTime) << 32) | u64::from(f.dwLowDateTime);
    Some((ticks(start), ticks(kernel) + ticks(user)))
}

struct App {
    h: Owned,
    pid: u32,
    start: u64,
    cpu: u64,
    name: String,
    read: Instant,
}
impl App {
    fn running(&self) -> bool {
        unsafe { WaitForSingleObject(self.h.0, 0) == WAIT_TIMEOUT }
    }
    fn close(&self, wins: &Windows) -> bool {
        let mut sent = false;
        for &w in wins.get(&self.pid).into_iter().flatten() {
            if self.running()
                && window_pid(w) == Some(self.pid)
                && unsafe { PostMessageW(Some(w), WM_CLOSE, WPARAM(0), LPARAM(0)) }.is_ok()
            {
                sent = true;
            }
        }
        sent
    }
}

type Windows = HashMap<u32, Vec<HWND>>;
fn window_pid(w: HWND) -> Option<u32> {
    unsafe {
        if !IsWindowVisible(w).as_bool()
            || w == GetShellWindow()
            || GetWindow(w, GW_OWNER).is_ok()
            || GetWindowLongW(w, GWL_EXSTYLE) as u32 & WS_EX_TOOLWINDOW.0 != 0
        {
            return None;
        }
        let mut cloaked = 0u32;
        DwmGetWindowAttribute(w, DWMWA_CLOAKED, ptr::from_mut(&mut cloaked).cast(), 4).ok()?;
        if cloaked != 0 {
            return None;
        }
        let mut pid = 0;
        (GetWindowThreadProcessId(w, Some(&mut pid)) != 0 && pid > 4).then_some(pid)
    }
}

fn windows() -> Result<Windows, String> {
    unsafe extern "system" fn visit(w: HWND, param: LPARAM) -> BOOL {
        let out = unsafe { &mut *(param.0 as *mut Windows) };
        if let Some(pid) = window_pid(w) {
            out.entry(pid).or_default().push(w);
        }
        BOOL(1)
    }
    let mut out = Windows::new();
    unsafe { EnumWindows(Some(visit), LPARAM(ptr::from_mut(&mut out) as isize)) }
        .map_err(|_| "Cannot read app windows")?;
    Ok(out)
}

pub fn request(args: Value) -> Result<Value, String> {
    let session = Session::current()?;
    let message = if args.is_null() {
        None
    } else {
        Some(session.act(Command::checked(args)?)?)
    };
    Ok(json!({"items":session.snapshot()?,"message":message}))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn excludes_system_and_agent() {
        for path in [
            r"C:\Windows\System32\calc.exe",
            r"D:\Apps\pc-agent.exe",
            r"C:\Other\explorer.exe",
            r"D:\Games\game.dll",
        ] {
            assert!(app_name(path, "c:\\windows\\").is_none());
        }
        assert_eq!(
            app_name(r"C:\Games\Arcade.exe", "c:\\windows\\"),
            Some("Arcade.exe")
        );
    }

    #[test]
    fn cpu_is_a_share_of_the_whole_machine() {
        assert_eq!(load(5_000_000, Duration::from_millis(500), 8), 12.5);
        assert_eq!(load(1_000_000, Duration::from_millis(250), 16), 2.5);
        assert_eq!(load(100_000_000, Duration::from_millis(100), 4), 100.0);
    }

    #[test]
    fn read_own_session_if_available() {
        if let Ok(session) = Session::current() {
            let list = session.snapshot().unwrap();
            eprintln!(
                "{} user processes, {} with windows",
                list.len(),
                list.iter()
                    .filter(|v| v["windows"].as_u64().unwrap() > 0)
                    .count()
            );
            assert!(list.iter().all(|v| {
                identity(v["id"].as_str().unwrap())
                    .is_some_and(|(pid, _)| pid != std::process::id())
            }));
        }
    }
}
