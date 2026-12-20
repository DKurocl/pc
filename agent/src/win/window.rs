//! Manage only visible top-level windows of the active, unlocked desktop.
use crate::window::{Action, Change};
use serde_json::{Value, json};
use std::{ptr, time::Duration};
use windows::Win32::Foundation::{HWND, LPARAM, RECT, WPARAM};
use windows::Win32::Graphics::{
    Dwm::{DWMWA_CLOAKED, DWMWA_EXTENDED_FRAME_BOUNDS, DwmGetWindowAttribute},
    Gdi::{
        EnumDisplayMonitors, GetMonitorInfoW, HDC, HMONITOR, MONITOR_DEFAULTTONEAREST,
        MONITORINFOEXW, MonitorFromWindow,
    },
};
use windows::Win32::UI::{
    HiDpi::{DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2, SetThreadDpiAwarenessContext},
    WindowsAndMessaging::*,
};
use windows::core::BOOL;

const GONE: &str = "That window is no longer available";
const BLOCKED: &str = "Windows or the app refused the window change";

struct Display {
    handle: HMONITOR,
    id: String,
    work: RECT,
    primary: bool,
}

fn displays() -> Result<Vec<Display>, String> {
    unsafe extern "system" fn collect(h: HMONITOR, _: HDC, _: *mut RECT, data: LPARAM) -> BOOL {
        let mut info = MONITORINFOEXW::default();
        info.monitorInfo.cbSize = size_of::<MONITORINFOEXW>() as u32;
        if unsafe { GetMonitorInfoW(h, &mut info.monitorInfo) }.as_bool() {
            let name = String::from_utf16_lossy(
                info.szDevice.split(|&u| u == 0).next().unwrap_or_default(),
            );
            let id = name.rsplit('\\').next().unwrap_or_default().to_owned();
            let work = info.monitorInfo.rcWork;
            if !id.is_empty() && work.right > work.left && work.bottom > work.top {
                let list = unsafe { &mut *(data.0 as *mut Vec<Display>) };
                list.push(Display {
                    handle: h,
                    id,
                    work,
                    primary: info.monitorInfo.dwFlags & MONITORINFOF_PRIMARY != 0,
                });
            }
        }
        BOOL(1)
    }
    let mut list = Vec::<Display>::new();
    unsafe {
        EnumDisplayMonitors(
            None,
            None,
            Some(collect),
            LPARAM(ptr::from_mut(&mut list) as isize),
        )
    }
    .ok()
    .map_err(|e| e.to_string())?;
    if list.is_empty() {
        return Err("No display is available".into());
    }
    list.sort_by(|a, b| a.id.cmp(&b.id));
    Ok(list)
}

struct Window {
    hwnd: HWND,
    id: String,
    pid: u32,
    title: String,
    style: u32,
}

fn inspect(hwnd: HWND) -> Option<Window> {
    unsafe {
        let mut pid = 0;
        if !IsWindowVisible(hwnd).as_bool()
            || GetAncestor(hwnd, GA_ROOT) != hwnd
            || hwnd == GetShellWindow()
            || hwnd == GetDesktopWindow()
            || GetWindowThreadProcessId(hwnd, Some(&mut pid)) == 0
            || pid == 0
            || pid == std::process::id()
        {
            return None;
        }
        let ex = GetWindowLongW(hwnd, GWL_EXSTYLE) as u32;
        if ex & WS_EX_TOOLWINDOW.0 != 0 || ex & WS_EX_NOACTIVATE.0 != 0 {
            return None;
        }
        let mut hidden = 0u32;
        if DwmGetWindowAttribute(hwnd, DWMWA_CLOAKED, ptr::from_mut(&mut hidden).cast(), 4).is_err()
            || hidden != 0
        {
            return None;
        }
        let mut buf = [0u16; 512];
        let len = GetWindowTextW(hwnd, &mut buf);
        if len <= 0 {
            return None;
        }
        let title = String::from_utf16_lossy(&buf[..len as usize]);
        let style = GetWindowLongW(hwnd, GWL_STYLE) as u32;
        Some(Window {
            hwnd,
            id: format!("{}:{pid}", hwnd.0 as usize),
            pid,
            title,
            style,
        })
    }
}

fn windows() -> Result<Vec<Window>, String> {
    unsafe extern "system" fn collect(hwnd: HWND, data: LPARAM) -> BOOL {
        let list = unsafe { &mut *(data.0 as *mut Vec<Window>) };
        if list.len() < 256
            && let Some(window) = inspect(hwnd)
        {
            list.push(window);
        }
        BOOL(1)
    }
    let mut list = Vec::<Window>::new();
    unsafe { EnumWindows(Some(collect), LPARAM(ptr::from_mut(&mut list) as isize)) }
        .map_err(|e| e.to_string())?;
    Ok(list)
}

pub(super) fn studio_windows(app: &str) -> Result<Vec<(HWND, u32, String)>, String> {
    let mut visible = vec![];
    for item in windows()? {
        let Some((path, _)) = super::audio::program(item.pid) else {
            continue;
        };
        let name = path.rsplit('\\').next().unwrap_or_default();
        if matches!(
            (app, name),
            (
                "discord",
                "discord.exe" | "discordptb.exe" | "discordcanary.exe"
            ) | ("obs", "obs64.exe" | "obs32.exe")
        ) {
            visible.push((item.hwnd, item.pid, item.id));
        }
    }
    Ok(visible)
}

fn snapshot(displays: &[Display]) -> Result<Value, String> {
    let monitors: Vec<_> = displays
        .iter()
        .map(|d| {
            let number = d.id.strip_prefix("DISPLAY").unwrap_or(&d.id);
            json!({"id":d.id,"name":format!("Display {number}"),"primary":d.primary})
        })
        .collect();
    let mut names = std::collections::HashMap::new();
    let mut items = Vec::new();
    for window in windows()? {
        let hwnd = window.hwnd;
        let h = unsafe { MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST) };
        let monitor = displays.iter().find(|d| d.handle == h).map(|d| &d.id);
        let app = names.entry(window.pid).or_insert_with(|| {
            super::audio::program(window.pid)
                .map(|(_, name)| name)
                .unwrap_or_default()
        });
        items.push(json!({
            "id":window.id, "title":window.title, "app":app, "monitor":monitor,
            "focused":unsafe { GetForegroundWindow() == hwnd },
            "minimized":unsafe { IsIconic(hwnd).as_bool() },
            "maximized":unsafe { IsZoomed(hwnd).as_bool() },
            "canSnap":window.style & WS_THICKFRAME.0 != 0,
            "canMinimize":window.style & WS_MINIMIZEBOX.0 != 0,
            "canMaximize":window.style & WS_MAXIMIZEBOX.0 != 0,
        }));
    }
    super::mirror::available()?;
    Ok(json!({"windows":items, "monitors":monitors}))
}

/// Use the work area, including negative origins on secondary monitors, leaving the taskbar free.
fn tile(mut work: RECT, action: Action) -> RECT {
    let mid_x = work.left + (work.right - work.left) / 2;
    let mid_y = work.top + (work.bottom - work.top) / 2;
    if matches!(action, Action::Left | Action::TopLeft | Action::BottomLeft) {
        work.right = mid_x;
    } else {
        work.left = mid_x;
    }
    match action {
        Action::TopLeft | Action::TopRight => work.bottom = mid_y,
        Action::BottomLeft | Action::BottomRight => work.top = mid_y,
        _ => {}
    }
    work
}

fn centered(work: RECT, rect: RECT) -> RECT {
    let w = (rect.right - rect.left).min(work.right - work.left);
    let h = (rect.bottom - rect.top).min(work.bottom - work.top);
    let left = work.left + (work.right - work.left - w) / 2;
    let top = work.top + (work.bottom - work.top - h) / 2;
    RECT {
        left,
        top,
        right: left + w,
        bottom: top + h,
    }
}

fn wait(ready: impl Fn() -> bool) -> Result<(), String> {
    for _ in 0..40 {
        if ready() {
            return Ok(());
        }
        std::thread::sleep(Duration::from_millis(20));
    }
    Err(BLOCKED.into())
}

fn show(hwnd: HWND, cmd: SHOW_WINDOW_CMD) -> Result<(), String> {
    unsafe {
        if !ShowWindowAsync(hwnd, cmd).as_bool() {
            return Err(BLOCKED.into());
        }
        wait(|| match cmd {
            SW_MINIMIZE => IsIconic(hwnd).as_bool(),
            SW_MAXIMIZE => !IsIconic(hwnd).as_bool() && IsZoomed(hwnd).as_bool(),
            _ => !IsIconic(hwnd).as_bool(),
        })
    }
}

fn bounds(hwnd: HWND) -> Result<RECT, String> {
    let mut r = RECT::default();
    unsafe { GetWindowRect(hwnd, &mut r) }.map_err(|_| GONE)?;
    Ok(r)
}

fn position(w: &Window, action: Action, display: &Display) -> Result<(), String> {
    let hwnd = w.hwnd;
    let moving = action == Action::Move;
    if !moving && w.style & WS_THICKFRAME.0 == 0 {
        return Err("This window cannot resize".into());
    }
    unsafe {
        if IsIconic(hwnd).as_bool() {
            show(hwnd, SW_RESTORE)?;
        }
        let maximized = IsZoomed(hwnd).as_bool();
        if maximized {
            show(hwnd, SW_RESTORE)?;
            wait(|| !IsZoomed(hwnd).as_bool())?;
        }
        let original = bounds(hwnd)?;
        let mut dest = if moving {
            centered(display.work, original)
        } else {
            tile(display.work, action)
        };
        // GetWindowRect includes invisible resize margins. Align the visible frame with the tile.
        let mut visible = RECT::default();
        if !moving
            && DwmGetWindowAttribute(
                hwnd,
                DWMWA_EXTENDED_FRAME_BOUNDS,
                ptr::from_mut(&mut visible).cast(),
                size_of::<RECT>() as u32,
            )
            .is_ok()
            && visible.left >= original.left
            && visible.top >= original.top
            && visible.right <= original.right
            && visible.bottom <= original.bottom
        {
            dest.left += original.left - visible.left;
            dest.top += original.top - visible.top;
            dest.right += original.right - visible.right;
            dest.bottom += original.bottom - visible.bottom;
        }
        if inspect(hwnd).is_none_or(|now| now.id != w.id) {
            return Err(GONE.into());
        }
        super::mirror::available()?;
        let mut flags = SWP_NOACTIVATE | SWP_NOZORDER | SWP_NOOWNERZORDER | SWP_ASYNCWINDOWPOS;
        if moving && w.style & WS_THICKFRAME.0 == 0 {
            flags |= SWP_NOSIZE;
        }
        SetWindowPos(
            hwnd,
            None,
            dest.left,
            dest.top,
            dest.right - dest.left,
            dest.bottom - dest.top,
            flags,
        )
        .map_err(|_| BLOCKED)?;
        wait(|| {
            MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST) == display.handle
                && bounds(hwnd).is_ok_and(|now| now != original || original == dest)
        })?;
        if moving && maximized {
            show(hwnd, SW_MAXIMIZE)?;
        }
    }
    Ok(())
}

fn change(command: Change, displays: &[Display]) -> Result<(), String> {
    let w = windows()?
        .into_iter()
        .find(|w| w.id == command.id)
        .ok_or(GONE)?;
    let hwnd = w.hwnd;
    super::mirror::available()?;
    unsafe {
        match command.action {
            Action::Close => {
                // Request an ordinary close. The app still owns all unsaved-work prompts.
                PostMessageW(Some(hwnd), WM_CLOSE, WPARAM(0), LPARAM(0)).map_err(|_| BLOCKED)?;
                std::thread::sleep(Duration::from_millis(150));
                Ok(())
            }
            Action::Focus => {
                if IsIconic(hwnd).as_bool() {
                    show(hwnd, SW_RESTORE)?;
                }
                if GetForegroundWindow() != hwnd && !SetForegroundWindow(hwnd).as_bool() {
                    return Err("Windows kept another app in front".into());
                }
                wait(|| GetForegroundWindow() == hwnd)
            }
            Action::Restore => show(hwnd, SW_RESTORE),
            Action::Minimize if w.style & WS_MINIMIZEBOX.0 != 0 => show(hwnd, SW_MINIMIZE),
            Action::Maximize if w.style & WS_MAXIMIZEBOX.0 != 0 => show(hwnd, SW_MAXIMIZE),
            Action::Minimize | Action::Maximize => Err(BLOCKED.into()),
            action => {
                let current = MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST);
                let target = displays
                    .iter()
                    .find(|d| match &command.monitor {
                        Some(id) => &d.id == id,
                        None => d.handle == current,
                    })
                    .ok_or("That display is no longer connected")?;
                position(&w, action, target)
            }
        }
    }
}

pub fn request(args: Value) -> Result<Value, String> {
    super::mirror::available()?;
    unsafe {
        SetThreadDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    }
    let screens = displays()?;
    if !args.is_null() {
        change(
            serde_json::from_value(args).map_err(|_| "Invalid window action")?,
            &screens,
        )?;
    }
    snapshot(&screens)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn opposite_halves_and_quarters_share_edges_without_covering_the_taskbar() {
        let area = RECT {
            left: -1921,
            top: -100,
            right: 0,
            bottom: 941,
        };
        let left = tile(area, Action::Left);
        let right = tile(area, Action::Right);
        assert_eq!(
            (left.left, left.right, right.left, right.right),
            (-1921, -961, -961, 0)
        );
        assert_eq!(
            tile(area, Action::TopLeft).bottom,
            tile(area, Action::BottomRight).top
        );
        assert_eq!(tile(area, Action::BottomLeft).bottom, 941);
        assert_eq!(tile(area, Action::TopRight).top, -100);
    }

    #[test]
    fn changing_monitors_keeps_a_small_size_and_fits_an_oversized_window() {
        let area = RECT {
            left: 1920,
            top: 40,
            right: 3200,
            bottom: 760,
        };
        let small = RECT {
            left: 0,
            top: 0,
            right: 640,
            bottom: 360,
        };
        assert_eq!(
            centered(area, small),
            RECT {
                left: 2240,
                top: 220,
                right: 2880,
                bottom: 580
            }
        );
        assert_eq!(centered(small, area), small);
    }
}
