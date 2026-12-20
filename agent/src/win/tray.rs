//! The tray helper's face: the tray icon and its menu, the Pair a phone window (QR code) and the timer's window.
//! Plain Win32 and GDI, drawn by hand in the Windows 11 light or dark colours; no UI framework.

use crate::link::Link;
use crate::proto::{Note, NoteKind, Timer, TimerAction};
use qrcodegen::{QrCode, QrCodeEcc};
use serde_json::{Value, json};
use std::cell::RefCell;
use std::sync::Arc;
use windows::Win32::Foundation::{COLORREF, HWND, LPARAM, LRESULT, POINT, RECT, WPARAM};
use windows::Win32::Graphics::Dwm::{DWMWA_USE_IMMERSIVE_DARK_MODE, DwmSetWindowAttribute};
use windows::Win32::Graphics::Gdi::*;
use windows::Win32::System::LibraryLoader::GetModuleHandleW;
use windows::Win32::System::Power::{POWERBROADCAST_SETTING, RegisterPowerSettingNotification};
use windows::Win32::System::Registry::{HKEY_CURRENT_USER, RRF_RT_REG_DWORD, RegGetValueW};
use windows::Win32::System::SystemServices::GUID_CONSOLE_DISPLAY_STATE;
use windows::Win32::UI::HiDpi::{
    AdjustWindowRectExForDpi, DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2, GetDpiForWindow,
    GetSystemMetricsForDpi, SetProcessDpiAwarenessContext,
};
use windows::Win32::UI::Shell::{
    NIF_ICON, NIF_MESSAGE, NIF_TIP, NIM_ADD, NIM_DELETE, NIM_MODIFY, NIM_SETVERSION,
    NOTIFYICON_VERSION_4, NOTIFYICONDATAW, Shell_NotifyIconW,
};
use windows::Win32::UI::WindowsAndMessaging::*;
use windows::core::{PCWSTR, w};

const WM_TRAY: u32 = WM_APP + 1;
const NIN_SELECT: u32 = WM_USER;
const NIN_KEYSELECT: u32 = WM_USER + 1;
const WM_POST: u32 = WM_APP + 2;
const ID_PAIR: usize = 1;
const ID_CANCEL_TIMER: usize = 2;
const ID_LOG_SHORT: usize = 3;
const ID_LOG_FULL: usize = 4;
const ID_PHONE: usize = 100;
const TIMER_TICK: usize = 1;
const TIMER_CLOSE: usize = 2;
const TIMER_NOTE: usize = 3;

pub enum Post {
    TimerWarn(Timer),
    TimerClear,
    /// A message, reminder or countdown from the phone (M13b).
    Note(Note),
    NoteCancel(String),
    PairDone(String),
    /// Put the monitor in standby (SPEC.md 1.5).
    ScreenOff,
    Quit,
}

/// Sends messages to the UI thread from any thread.
#[derive(Clone, Copy)]
pub struct Poster(isize);

impl Poster {
    pub(super) fn clipboard_owner(&self) -> HWND {
        HWND(self.0 as _)
    }

    pub fn post(&self, p: Post) {
        let raw = Box::into_raw(Box::new(p));
        if unsafe {
            PostMessageW(
                Some(HWND(self.0 as _)),
                WM_POST,
                WPARAM(0),
                LPARAM(raw as isize),
            )
        }
        .is_err()
        {
            drop(unsafe { Box::from_raw(raw) });
        }
    }
}

#[derive(Clone, Copy)]
struct Theme {
    dark: bool,
}

impl Theme {
    fn read() -> Theme {
        Theme {
            dark: reg_dword(w!("AppsUseLightTheme")) == Some(0),
        }
    }
    fn bg(&self) -> COLORREF {
        if self.dark {
            rgb(0x20, 0x20, 0x20)
        } else {
            rgb(0xf3, 0xf3, 0xf3)
        }
    }
    fn text(&self) -> COLORREF {
        if self.dark {
            rgb(0xff, 0xff, 0xff)
        } else {
            rgb(0x1b, 0x1b, 0x1b)
        }
    }
    fn dim(&self) -> COLORREF {
        if self.dark {
            rgb(0xc5, 0xc5, 0xc5)
        } else {
            rgb(0x5d, 0x5d, 0x5d)
        }
    }
    fn button(&self) -> COLORREF {
        if self.dark {
            rgb(0x37, 0x37, 0x37)
        } else {
            rgb(0xfb, 0xfb, 0xfb)
        }
    }
    fn stroke(&self) -> COLORREF {
        if self.dark {
            rgb(0x45, 0x45, 0x45)
        } else {
            rgb(0xd5, 0xd5, 0xd5)
        }
    }
}

fn rgb(r: u8, g: u8, b: u8) -> COLORREF {
    COLORREF(r as u32 | (g as u32) << 8 | (b as u32) << 16)
}

fn reg_dword(name: PCWSTR) -> Option<u32> {
    let mut v = 0u32;
    let mut len = 4u32;
    unsafe {
        RegGetValueW(
            HKEY_CURRENT_USER,
            w!(r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize"),
            name,
            RRF_RT_REG_DWORD,
            None,
            Some(&mut v as *mut u32 as _),
            Some(&mut len),
        )
    }
    .ok()
    .ok()?;
    Some(v)
}

struct PairWin {
    hwnd: HWND,
    info: Value,
    qr: Option<QrCode>,
    left: i64,
    done: Option<String>,
}

struct TimerWin {
    hwnd: HWND,
    timer: Timer,
    buttons: [RECT; 2],
}

/// The note window shows the first of `queue`; Close shows the next.
struct NoteWin {
    hwnd: HWND,
    close: RECT,
    /// Countdowns that reached zero, so the chime plays once.
    rang: Vec<String>,
}

struct Ui {
    main: HWND,
    notes: Vec<Note>,
    note: Option<NoteWin>,
    link: Arc<Link>,
    taskbar_created: u32,
    icon: HICON,
    pair: Option<PairWin>,
    timer: Option<TimerWin>,
}

thread_local! {
    // The lint misreads a `const` initializer of a type with a destructor.
    #[allow(clippy::missing_const_for_thread_local)]
    static UI: RefCell<Option<Ui>> = const { RefCell::new(None) };
}

fn with_ui<R>(f: impl FnOnce(&mut Ui) -> R) -> Option<R> {
    UI.with(|u| u.try_borrow_mut().ok().and_then(|mut u| u.as_mut().map(f)))
}

fn scale(hwnd: HWND, v: i32) -> i32 {
    let dpi = unsafe { GetDpiForWindow(hwnd) }.max(96) as i32;
    v * dpi / 96
}

// ---- The tray icon: the launcher's monitor with a power symbol, drawn at the exact tray size, white on a dark
// taskbar, black on a light one ----

fn sd_round_rect(px: f32, py: f32, x0: f32, y0: f32, x1: f32, y1: f32, r: f32) -> f32 {
    // Signed distance to a rounded rectangle: negative inside.
    let (cx, cy) = ((x0 + x1) / 2.0, (y0 + y1) / 2.0);
    let (hx, hy) = ((x1 - x0) / 2.0 - r, (y1 - y0) / 2.0 - r);
    let (qx, qy) = ((px - cx).abs() - hx, (py - cy).abs() - hy);
    (qx.max(0.0).powi(2) + qy.max(0.0).powi(2)).sqrt() + qx.max(qy).min(0.0) - r
}

/// Signed distance to the launcher's glyph (`ic_launcher_monochrome.xml`), in its 108-unit viewport: the monitor,
/// its neck and foot, minus the power symbol's bar and open ring cut out of the screen.
fn sd_glyph(x: f32, y: f32) -> f32 {
    let body = sd_round_rect(x, y, 29.0, 33.0, 79.0, 68.0, 9.0);
    let neck = sd_round_rect(x, y, 50.0, 67.0, 58.0, 72.0, 0.0);
    let foot = sd_round_rect(x, y, 38.0, 71.0, 70.0, 77.0, 3.0);
    let solid = body.min(neck).min(foot);
    // The bar: a capsule from (54, 41) to (54, 49), 2 wide on each side.
    let by = y.clamp(41.0, 49.0);
    let bar = ((x - 54.0).powi(2) + (y - by).powi(2)).sqrt() - 2.0;
    // The ring: radius 8, 2 wide on each side, open by 44 degrees each side of the top, with round ends.
    let (qx, qy) = (x - 54.0, y - 50.3);
    let gap = 44f32.to_radians();
    let ring = if qx.atan2(-qy).abs() >= gap {
        ((qx * qx + qy * qy).sqrt() - 8.0).abs() - 2.0
    } else {
        let (ex, ey) = (8.0 * gap.sin(), -8.0 * gap.cos());
        ((qx.abs() - ex).powi(2) + (qy - ey).powi(2)).sqrt() - 2.0
    };
    solid.max(-bar.min(ring))
}

/// Alpha of the glyph at each pixel of a `size` x `size` icon.
pub fn glyph(size: usize) -> Vec<f32> {
    // The glyph spans 29..79 by 33..77 of the viewport: scale its 52-unit box to the icon, centred.
    let k = size as f32 / 52.0;
    let (ox, oy) = (54.0 - 26.0, 55.0 - 26.0);
    let mut a = vec![0.0; size * size];
    for y in 0..size {
        for x in 0..size {
            let (vx, vy) = (ox + (x as f32 + 0.5) / k, oy + (y as f32 + 0.5) / k);
            // One pixel of anti-aliasing.
            a[y * size + x] = (0.5 - sd_glyph(vx, vy) * k).clamp(0.0, 1.0);
        }
    }
    a
}

fn make_icon(size: i32, light_taskbar: bool) -> HICON {
    unsafe {
        let bmi = BITMAPINFO {
            bmiHeader: BITMAPINFOHEADER {
                biSize: size_of::<BITMAPINFOHEADER>() as u32,
                biWidth: size,
                biHeight: -size,
                biPlanes: 1,
                biBitCount: 32,
                biCompression: BI_RGB.0,
                ..Default::default()
            },
            ..Default::default()
        };
        let mut bits = std::ptr::null_mut();
        let Ok(color) = CreateDIBSection(None, &bmi, DIB_RGB_COLORS, &mut bits, None, 0) else {
            return HICON::default();
        };
        let px = std::slice::from_raw_parts_mut(bits as *mut u32, (size * size) as usize);
        let c: u32 = if light_taskbar { 0x000000 } else { 0xffffff };
        for (p, a) in px.iter_mut().zip(glyph(size as usize)) {
            *p = ((a * 255.0).round() as u32) << 24 | c;
        }
        let mask = CreateBitmap(size, size, 1, 1, None);
        let info = ICONINFO {
            fIcon: true.into(),
            hbmMask: mask,
            hbmColor: color,
            ..Default::default()
        };
        let icon = CreateIconIndirect(&info).unwrap_or_default();
        let _ = DeleteObject(color.into());
        let _ = DeleteObject(mask.into());
        icon
    }
}

fn tray_data(main: HWND, icon: HICON) -> NOTIFYICONDATAW {
    let mut nid = NOTIFYICONDATAW {
        cbSize: size_of::<NOTIFYICONDATAW>() as u32,
        hWnd: main,
        uID: 1,
        uFlags: NIF_ICON | NIF_MESSAGE | NIF_TIP,
        uCallbackMessage: WM_TRAY,
        hIcon: icon,
        ..Default::default()
    };
    let tip: Vec<u16> = format!("PC Agent {}", crate::agent::VERSION)
        .encode_utf16()
        .collect();
    nid.szTip[..tip.len()].copy_from_slice(&tip);
    nid
}

fn add_tray(ui: &mut Ui) {
    let dpi = unsafe { GetDpiForWindow(ui.main) }.max(96);
    let size = unsafe { GetSystemMetricsForDpi(SM_CXSMICON, dpi) };
    let light = reg_dword(w!("SystemUsesLightTheme")) == Some(1);
    let old = ui.icon;
    ui.icon = make_icon(size, light);
    let mut nid = tray_data(ui.main, ui.icon);
    unsafe {
        if !Shell_NotifyIconW(NIM_MODIFY, &nid).as_bool() {
            let _ = Shell_NotifyIconW(NIM_ADD, &nid);
            nid.Anonymous.uVersion = NOTIFYICON_VERSION_4;
            let _ = Shell_NotifyIconW(NIM_SETVERSION, &nid);
        }
        if !old.is_invalid() {
            let _ = DestroyIcon(old);
        }
    }
}

// ---- The menu ----

fn when(due: i64) -> String {
    let left = (due - super::now_unix()).max(0);
    if left < 3600 {
        format!("in {} min", (left + 59) / 60)
    } else {
        format!("in {} h {} min", left / 3600, left % 3600 / 60)
    }
}

fn action_words(a: TimerAction) -> (&'static str, &'static str) {
    match a {
        TimerAction::Sleep => ("Sleep", "Going to sleep"),
        TimerAction::Shutdown => ("Shut down", "Shutting down"),
        TimerAction::Restart => ("Restart", "Restarting"),
    }
}

fn ago(secs: i64) -> String {
    match secs.max(0) {
        s if s < 120 => "just now".into(),
        s if s < 7200 => format!("{} min ago", s / 60),
        s if s < 172_800 => format!("{} h ago", s / 3600),
        s => format!("{} days ago", s / 86_400),
    }
}

/// The state of everything (SPEC.md 1.11), one line each, from the service's `status` answer.
fn status_lines(s: &Value) -> Vec<String> {
    let now = s["now"].as_i64().unwrap_or(0);
    let mut v = vec![format!(
        "Service {} running, tray helper connected",
        s["version"].as_str().unwrap_or("?")
    )];
    let home = s["addresses"]["home"].as_str().unwrap_or("no home address");
    v.push(format!("Port {} at {home}", s["port"]));
    v.push(match s["wake"]["ready"].as_bool() {
        Some(true) => "Wake: ready".into(),
        _ => format!(
            "Wake: not set up ({})",
            s["wake"]["missing"][0].as_str().unwrap_or("unknown")
        ),
    });
    v.push(match s["addresses"]["tailscale"].as_str() {
        Some(t) => format!("Tailscale: {t}"),
        None => "Tailscale: not on a tailnet".into(),
    });
    let phones: Vec<&str> = s["phones"]
        .as_array()
        .map(|a| a.iter().filter_map(|p| p.as_str()).collect())
        .unwrap_or_default();
    v.push(if phones.is_empty() {
        "Paired phones: none".into()
    } else {
        format!("Paired phones: {}", phones.join(", "))
    });
    v.push(format!("Phones watching now: {}", s["listening"]));
    v.push(match serde_json::from_value::<Timer>(s["timer"].clone()) {
        Ok(t) => format!("Timer: {} {}", action_words(t.action).0, when(t.due_unix)),
        Err(_) => "Timer: none".into(),
    });
    v.push(match s["relay"]["name"].as_str() {
        Some(n) => format!(
            "Relay: {n}, seen {}",
            ago(now - s["relay"]["seenUnix"].as_i64().unwrap_or(0))
        ),
        None => "Relay: no phone has reported one".into(),
    });
    v
}

/// Copy log: the state, then the service's and this helper's logs, ready to paste to a coding agent.
fn copy_log(hwnd: HWND, link: &Link, full: bool) {
    let status = link.call("status", json!({})).unwrap_or(json!({}));
    let service = link
        .call("log", json!({"full": full}))
        .ok()
        .and_then(|v| v["text"].as_str().map(str::to_string))
        .unwrap_or_else(|| "(the service did not answer)\n".into());
    let text = format!(
        "PC Agent {} {} log, copied at unix time {}\n{}\n\n== Service (agent.log, lines start with unix time) ==\n{}\n== Tray helper (helper.log) ==\n{}",
        crate::agent::VERSION,
        if full { "full" } else { "short" },
        super::now_unix(),
        status_lines(&status).join("\n"),
        service,
        crate::log_text(full),
    )
    .replace('\n', "\r\n");
    let w: Vec<u16> = text.encode_utf16().chain([0]).collect();
    unsafe {
        use windows::Win32::System::DataExchange::{
            CloseClipboard, EmptyClipboard, OpenClipboard, SetClipboardData,
        };
        use windows::Win32::System::Memory::{
            GMEM_MOVEABLE, GlobalAlloc, GlobalLock, GlobalUnlock,
        };
        if OpenClipboard(Some(hwnd)).is_err() {
            return;
        }
        let _ = EmptyClipboard();
        if let Ok(h) = GlobalAlloc(GMEM_MOVEABLE, w.len() * 2) {
            let p = GlobalLock(h) as *mut u16;
            if !p.is_null() {
                std::ptr::copy_nonoverlapping(w.as_ptr(), p, w.len());
                let _ = GlobalUnlock(h);
                // CF_UNICODETEXT; the clipboard owns the memory from here.
                let _ = SetClipboardData(13, Some(windows::Win32::Foundation::HANDLE(h.0)));
            }
        }
        let _ = CloseClipboard();
    }
}

fn show_menu(hwnd: HWND) {
    let Some(link) = with_ui(|u| u.link.clone()) else {
        return;
    };
    let phones = link.call("phones", json!({})).unwrap_or(json!([]));
    let timer: Option<Timer> = link
        .call("timer", json!({}))
        .ok()
        .and_then(|v| serde_json::from_value(v).ok());
    let phones = phones.as_array().cloned().unwrap_or_default();
    let status = link.call("status", json!({})).ok();
    unsafe {
        let Ok(menu) = CreatePopupMenu() else { return };
        let Ok(sub) = CreatePopupMenu() else { return };
        match &status {
            Some(s) => {
                for line in status_lines(s) {
                    let w = super::wide(&line);
                    let _ = AppendMenuW(menu, MF_STRING | MF_GRAYED, 0, super::pcwstr(&w));
                }
            }
            None => {
                let _ = AppendMenuW(
                    menu,
                    MF_STRING | MF_GRAYED,
                    0,
                    w!("The service does not answer"),
                );
            }
        }
        let _ = AppendMenuW(menu, MF_SEPARATOR, 0, PCWSTR::null());
        let _ = AppendMenuW(menu, MF_STRING, ID_PAIR, w!("Pair a phone\u{2026}"));
        if phones.is_empty() {
            let _ = AppendMenuW(sub, MF_STRING | MF_GRAYED, 0, w!("No phones paired"));
        }
        for (i, p) in phones.iter().enumerate() {
            let label = super::wide(&format!(
                "Remove {}\u{2026}",
                p["name"].as_str().unwrap_or("phone")
            ));
            let _ = AppendMenuW(sub, MF_STRING, ID_PHONE + i, super::pcwstr(&label));
        }
        let _ = AppendMenuW(menu, MF_POPUP, sub.0 as usize, w!("Paired phones"));
        if let Some(t) = &timer {
            let label = super::wide(&format!(
                "Cancel timer: {} {}",
                action_words(t.action).0,
                when(t.due_unix)
            ));
            let _ = AppendMenuW(menu, MF_STRING, ID_CANCEL_TIMER, super::pcwstr(&label));
        }
        let _ = AppendMenuW(menu, MF_SEPARATOR, 0, PCWSTR::null());
        let _ = AppendMenuW(menu, MF_STRING, ID_LOG_SHORT, w!("Copy log (short)"));
        let _ = AppendMenuW(menu, MF_STRING, ID_LOG_FULL, w!("Copy log (full)"));
        let mut pt = POINT::default();
        let _ = GetCursorPos(&mut pt);
        let _ = SetForegroundWindow(hwnd);
        let cmd = TrackPopupMenu(
            menu,
            TPM_RETURNCMD | TPM_RIGHTBUTTON | TPM_BOTTOMALIGN,
            pt.x,
            pt.y,
            None,
            hwnd,
            None,
        )
        .0 as usize;
        let _ = PostMessageW(Some(hwnd), WM_NULL, WPARAM(0), LPARAM(0));
        let _ = DestroyMenu(menu);
        match cmd {
            ID_PAIR => open_pair(),
            ID_LOG_SHORT => copy_log(hwnd, &link, false),
            ID_LOG_FULL => copy_log(hwnd, &link, true),
            ID_CANCEL_TIMER => {
                let _ = link.call("timer.cancel", json!({}));
            }
            c if c >= ID_PHONE && c < ID_PHONE + phones.len() => {
                let p = &phones[c - ID_PHONE];
                let name = p["name"].as_str().unwrap_or("this phone");
                let text = super::wide(&format!(
                    "Remove {name}? It will have to pair again to control this PC."
                ));
                let r = MessageBoxW(
                    Some(hwnd),
                    super::pcwstr(&text),
                    w!("PC Agent"),
                    MB_YESNO | MB_ICONQUESTION,
                );
                if r == IDYES {
                    let _ = link.call("phones.remove", json!({"id": p["id"]}));
                }
            }
            _ => {}
        }
    }
}

// ---- Drawing helpers ----

fn font(hwnd: HWND, pt: i32, bold: bool) -> HFONT {
    let height = -scale(hwnd, pt * 96 / 72);
    unsafe {
        CreateFontW(
            height,
            0,
            0,
            0,
            if bold {
                FW_SEMIBOLD.0 as i32
            } else {
                FW_NORMAL.0 as i32
            },
            0,
            0,
            0,
            DEFAULT_CHARSET,
            OUT_DEFAULT_PRECIS,
            CLIP_DEFAULT_PRECIS,
            CLEARTYPE_QUALITY,
            0,
            w!("Segoe UI Variable Text"),
        )
    }
}

fn text(dc: HDC, f: HFONT, color: COLORREF, s: &str, rect: &mut RECT, flags: DRAW_TEXT_FORMAT) {
    let mut w: Vec<u16> = s.encode_utf16().collect();
    unsafe {
        let old = SelectObject(dc, f.into());
        SetTextColor(dc, color);
        SetBkMode(dc, TRANSPARENT);
        DrawTextW(dc, &mut w, rect, flags | DT_NOPREFIX);
        SelectObject(dc, old);
    }
}

fn fill(dc: HDC, r: RECT, c: COLORREF) {
    unsafe {
        let b = CreateSolidBrush(c);
        FillRect(dc, &r, b);
        let _ = DeleteObject(b.into());
    }
}

fn round_rect(dc: HDC, r: RECT, radius: i32, fill_c: COLORREF, stroke: COLORREF) {
    unsafe {
        let b = CreateSolidBrush(fill_c);
        let p = CreatePen(PS_SOLID, 1, stroke);
        let (ob, op) = (SelectObject(dc, b.into()), SelectObject(dc, p.into()));
        let _ = RoundRect(dc, r.left, r.top, r.right, r.bottom, radius, radius);
        SelectObject(dc, ob);
        SelectObject(dc, op);
        let _ = DeleteObject(b.into());
        let _ = DeleteObject(p.into());
    }
}

/// Paints through an off-screen bitmap so the window never flickers.
fn paint(hwnd: HWND, draw: impl FnOnce(HDC, RECT)) {
    unsafe {
        let mut ps = PAINTSTRUCT::default();
        let dc = BeginPaint(hwnd, &mut ps);
        let mut rc = RECT::default();
        let _ = GetClientRect(hwnd, &mut rc);
        let mem = CreateCompatibleDC(Some(dc));
        let bmp = CreateCompatibleBitmap(dc, rc.right, rc.bottom);
        let old = SelectObject(mem, bmp.into());
        draw(mem, rc);
        let _ = BitBlt(dc, 0, 0, rc.right, rc.bottom, Some(mem), 0, 0, SRCCOPY);
        SelectObject(mem, old);
        let _ = DeleteObject(bmp.into());
        let _ = DeleteDC(mem);
        let _ = EndPaint(hwnd, &ps);
    }
}

fn dark_frame(hwnd: HWND, theme: Theme) {
    let v: i32 = theme.dark as i32;
    unsafe {
        let _ = DwmSetWindowAttribute(
            hwnd,
            DWMWA_USE_IMMERSIVE_DARK_MODE,
            &v as *const i32 as _,
            4,
        );
    }
}

// ---- Pair a phone ----

fn open_pair() {
    if let Some(Some(h)) = with_ui(|u| u.pair.as_ref().map(|p| p.hwnd)) {
        unsafe {
            let _ = ShowWindow(h, SW_SHOWNORMAL);
            let _ = SetForegroundWindow(h);
        }
        return;
    }
    let Some(link) = with_ui(|u| u.link.clone()) else {
        return;
    };
    let info = match link.call("pair.open", json!({})) {
        Ok(v) => v,
        Err(e) => {
            let t = super::wide(&format!("Pairing is not available: {e}"));
            unsafe {
                MessageBoxW(
                    None,
                    super::pcwstr(&t),
                    w!("PC Agent"),
                    MB_OK | MB_ICONWARNING,
                )
            };
            return;
        }
    };
    unsafe {
        let inst = GetModuleHandleW(None).unwrap_or_default();
        let Ok(hwnd) = CreateWindowExW(
            WINDOW_EX_STYLE(0),
            w!("PCAgentPair"),
            w!("Pair a phone"),
            WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX,
            CW_USEDEFAULT,
            CW_USEDEFAULT,
            100,
            100,
            None,
            None,
            Some(inst.into()),
            None,
        ) else {
            return;
        };
        let (w_, h_) = (scale(hwnd, 380), scale(hwnd, 600));
        let mut wa = RECT::default();
        let _ = SystemParametersInfoW(
            SPI_GETWORKAREA,
            0,
            Some(&mut wa as *mut RECT as _),
            SYSTEM_PARAMETERS_INFO_UPDATE_FLAGS(0),
        );
        let mut r = RECT {
            left: 0,
            top: 0,
            right: w_,
            bottom: h_,
        };
        let _ = AdjustWindowRectExForDpi(
            &mut r,
            WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU,
            false,
            WINDOW_EX_STYLE(0),
            GetDpiForWindow(hwnd),
        );
        let (ww, wh) = (r.right - r.left, r.bottom - r.top);
        let _ = SetWindowPos(
            hwnd,
            None,
            (wa.left + wa.right - ww) / 2,
            (wa.top + wa.bottom - wh) / 2,
            ww,
            wh,
            SWP_NOZORDER,
        );
        dark_frame(hwnd, Theme::read());
        set_pair_info(hwnd, info);
        SetTimer(Some(hwnd), TIMER_TICK, 1000, None);
        let _ = ShowWindow(hwnd, SW_SHOWNORMAL);
        let _ = SetForegroundWindow(hwnd);
    }
}

fn set_pair_info(hwnd: HWND, info: Value) {
    let qr = info["uri"]
        .as_str()
        .and_then(|u| QrCode::encode_text(u, QrCodeEcc::Medium).ok());
    let left = info["expiresIn"].as_i64().unwrap_or(0);
    with_ui(|u| {
        u.pair = Some(PairWin {
            hwnd,
            info,
            qr,
            left,
            done: None,
        })
    });
    unsafe {
        let _ = InvalidateRect(Some(hwnd), None, false);
    }
}

fn group(hexs: &str) -> String {
    hexs.as_bytes()
        .chunks(4)
        .take(4)
        .map(|c| String::from_utf8_lossy(c).into_owned())
        .collect::<Vec<_>>()
        .join(" ")
}

fn paint_pair(hwnd: HWND) {
    let theme = Theme::read();
    let Some((info, qr, left, done)) = with_ui(|u| {
        u.pair
            .as_ref()
            .map(|p| (p.info.clone(), p.qr.clone(), p.left, p.done.clone()))
    })
    .flatten() else {
        return;
    };
    let (title_f, body_f, small_f) = (
        font(hwnd, 15, true),
        font(hwnd, 10, false),
        font(hwnd, 9, false),
    );
    paint(hwnd, |dc, rc| {
        fill(dc, rc, theme.bg());
        let pad = scale(hwnd, 24);
        let mut r = RECT {
            left: pad,
            top: pad,
            right: rc.right - pad,
            bottom: rc.bottom,
        };
        if let Some(name) = &done {
            r.top = rc.bottom / 2 - scale(hwnd, 30);
            text(
                dc,
                title_f,
                theme.text(),
                &format!("Paired with {name}"),
                &mut r,
                DT_CENTER | DT_SINGLELINE,
            );
            return;
        }
        text(
            dc,
            title_f,
            theme.text(),
            "Pair a phone",
            &mut r,
            DT_LEFT | DT_SINGLELINE,
        );
        r.top += scale(hwnd, 34);
        text(
            dc,
            body_f,
            theme.dim(),
            "Open PC on your phone and scan this code.",
            &mut r,
            DT_LEFT | DT_SINGLELINE,
        );
        r.top += scale(hwnd, 34);
        if let Some(qr) = &qr {
            let n = qr.size() + 8;
            let side = rc.right - 2 * pad;
            let m = (side / n).max(1);
            let x0 = (rc.right - m * n) / 2;
            let y0 = r.top;
            fill(
                dc,
                RECT {
                    left: x0,
                    top: y0,
                    right: x0 + m * n,
                    bottom: y0 + m * n,
                },
                rgb(255, 255, 255),
            );
            unsafe {
                let black = CreateSolidBrush(rgb(0, 0, 0));
                for y in 0..qr.size() {
                    for x in 0..qr.size() {
                        if qr.get_module(x, y) {
                            let (px, py) = (x0 + (x + 4) * m, y0 + (y + 4) * m);
                            FillRect(
                                dc,
                                &RECT {
                                    left: px,
                                    top: py,
                                    right: px + m,
                                    bottom: py + m,
                                },
                                black,
                            );
                        }
                    }
                }
                let _ = DeleteObject(black.into());
            }
            r.top = y0 + m * n + scale(hwnd, 18);
        }
        let port = info["port"].as_u64().unwrap_or(0);
        let lines = [
            info["name"].as_str().unwrap_or_default().to_string(),
            match info["home"].as_str() {
                Some(h) => format!("Home network: {h}:{port}"),
                None => "Home network: not connected".into(),
            },
            match info["tailscale"].as_str() {
                Some(t) => format!("Tailscale: {t}"),
                None => "Tailscale: not on this PC".into(),
            },
            format!(
                "Certificate: {}",
                group(info["fingerprint"].as_str().unwrap_or_default())
            ),
        ];
        for (i, l) in lines.iter().enumerate() {
            let f = if i == 0 { body_f } else { small_f };
            let c = if i == 0 { theme.text() } else { theme.dim() };
            text(
                dc,
                f,
                c,
                l,
                &mut r,
                DT_LEFT | DT_SINGLELINE | DT_END_ELLIPSIS,
            );
            r.top += scale(hwnd, if i == 0 { 26 } else { 22 });
        }
        r.top += scale(hwnd, 6);
        let m = left.max(0);
        text(
            dc,
            small_f,
            theme.dim(),
            &format!("A new code in {}:{:02}", m / 60, m % 60),
            &mut r,
            DT_LEFT | DT_SINGLELINE,
        );
    });
    unsafe {
        let _ = DeleteObject(title_f.into());
        let _ = DeleteObject(body_f.into());
        let _ = DeleteObject(small_f.into());
    }
}

fn pair_tick(hwnd: HWND) {
    let renew = with_ui(|u| {
        let p = u.pair.as_mut()?;
        if p.done.is_some() {
            return None;
        }
        p.left -= 1;
        Some((p.left <= 0, u.link.clone()))
    })
    .flatten();
    if let Some((true, link)) = renew {
        // The code ran out while the window is open: show a fresh one.
        if let Ok(info) = link.call("pair.open", json!({})) {
            set_pair_info(hwnd, info);
        }
    }
    unsafe {
        let _ = InvalidateRect(Some(hwnd), None, false);
    }
}

fn close_pair(hwnd: HWND) {
    let link = with_ui(|u| {
        let done = u.pair.as_ref().is_some_and(|p| p.done.is_some());
        u.pair = None;
        (!done).then(|| u.link.clone())
    })
    .flatten();
    if let Some(link) = link {
        std::thread::spawn(move || {
            let _ = link.call("pair.close", json!({}));
        });
    }
    unsafe {
        let _ = DestroyWindow(hwnd);
    }
}

// ---- The timer's window ----

fn open_timer(t: Timer) {
    close_timer();
    unsafe {
        let inst = GetModuleHandleW(None).unwrap_or_default();
        let Ok(hwnd) = CreateWindowExW(
            WS_EX_TOPMOST | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE,
            w!("PCAgentTimer"),
            w!("PC timer"),
            WS_POPUP | WS_BORDER,
            0,
            0,
            100,
            100,
            None,
            None,
            Some(inst.into()),
            None,
        ) else {
            return;
        };
        let (w_, h_) = (scale(hwnd, 360), scale(hwnd, 128));
        let mut wa = RECT::default();
        let _ = SystemParametersInfoW(
            SPI_GETWORKAREA,
            0,
            Some(&mut wa as *mut RECT as _),
            SYSTEM_PARAMETERS_INFO_UPDATE_FLAGS(0),
        );
        let m = scale(hwnd, 12);
        let _ = SetWindowPos(
            hwnd,
            Some(HWND_TOPMOST),
            wa.right - w_ - m,
            wa.bottom - h_ - m,
            w_,
            h_,
            SWP_NOACTIVATE,
        );
        let pad = scale(hwnd, 16);
        let (bw, bh) = (scale(hwnd, 152), scale(hwnd, 32));
        let top = h_ - pad - bh;
        let buttons = [
            RECT {
                left: pad,
                top,
                right: pad + bw,
                bottom: top + bh,
            },
            RECT {
                left: w_ - pad - bw,
                top,
                right: w_ - pad,
                bottom: top + bh,
            },
        ];
        with_ui(|u| {
            u.timer = Some(TimerWin {
                hwnd,
                timer: t,
                buttons,
            })
        });
        SetTimer(Some(hwnd), TIMER_TICK, 1000, None);
        let _ = ShowWindow(hwnd, SW_SHOWNOACTIVATE);
    }
}

fn close_timer() {
    if let Some(Some(h)) = with_ui(|u| u.timer.take().map(|t| t.hwnd)) {
        unsafe {
            let _ = DestroyWindow(h);
        }
    }
}

fn paint_timer(hwnd: HWND) {
    let theme = Theme::read();
    let Some((t, buttons)) =
        with_ui(|u| u.timer.as_ref().map(|t| (t.timer.clone(), t.buttons))).flatten()
    else {
        return;
    };
    let (big, small) = (font(hwnd, 12, true), font(hwnd, 10, false));
    paint(hwnd, |dc, rc| {
        fill(dc, rc, theme.bg());
        let pad = scale(hwnd, 16);
        let left = (t.due_unix - super::now_unix()).max(0);
        let mut r = RECT {
            left: pad,
            top: pad,
            right: rc.right - pad,
            bottom: rc.bottom,
        };
        let line = format!(
            "{} in {}:{:02}",
            action_words(t.action).1,
            left / 60,
            left % 60
        );
        text(
            dc,
            big,
            theme.text(),
            &line,
            &mut r,
            DT_LEFT | DT_SINGLELINE,
        );
        r.top += scale(hwnd, 26);
        text(
            dc,
            small,
            theme.dim(),
            "Set from PC on your phone.",
            &mut r,
            DT_LEFT | DT_SINGLELINE,
        );
        for (b, label) in buttons.iter().zip(["Cancel", "+15 min"]) {
            round_rect(dc, *b, scale(hwnd, 8), theme.button(), theme.stroke());
            let mut br = *b;
            text(
                dc,
                small,
                theme.text(),
                label,
                &mut br,
                DT_CENTER | DT_VCENTER | DT_SINGLELINE,
            );
        }
    });
    unsafe {
        let _ = DeleteObject(big.into());
        let _ = DeleteObject(small.into());
    }
}

fn timer_click(x: i32, y: i32) {
    let Some((buttons, link)) =
        with_ui(|u| u.timer.as_ref().map(|t| (t.buttons, u.link.clone()))).flatten()
    else {
        return;
    };
    let hit = |r: &RECT| x >= r.left && x < r.right && y >= r.top && y < r.bottom;
    let op = if hit(&buttons[0]) {
        "timer.cancel"
    } else if hit(&buttons[1]) {
        "timer.extend"
    } else {
        return;
    };
    close_timer();
    std::thread::spawn(move || {
        let _ = link.call(op, json!({}));
    });
}

// ---- Notes from the phone (M13b) ----

fn add_note(n: Note) {
    let first = with_ui(|u| {
        u.notes.retain(|o| o.id != n.id);
        u.notes.push(n);
        u.note.is_none()
    });
    unsafe {
        let _ = windows::Win32::System::Diagnostics::Debug::MessageBeep(MB_ICONASTERISK);
    }
    if first == Some(true) {
        open_note();
    } else {
        repaint_note();
    }
}

fn drop_note(id: &str) {
    let empty = with_ui(|u| {
        u.notes.retain(|n| n.id != id);
        u.notes.is_empty()
    });
    if empty == Some(true) {
        close_note_window();
    } else {
        repaint_note();
    }
}

fn repaint_note() {
    if let Some(Some(h)) = with_ui(|u| u.note.as_ref().map(|n| n.hwnd)) {
        unsafe {
            let _ = InvalidateRect(Some(h), None, false);
        }
    }
}

fn open_note() {
    unsafe {
        let inst = GetModuleHandleW(None).unwrap_or_default();
        let Ok(hwnd) = CreateWindowExW(
            WS_EX_TOPMOST | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE,
            w!("PCAgentNote"),
            w!("From PC"),
            WS_POPUP | WS_BORDER,
            0,
            0,
            100,
            100,
            None,
            None,
            Some(inst.into()),
            None,
        ) else {
            return;
        };
        let (w_, h_) = (scale(hwnd, 400), scale(hwnd, 176));
        let mut wa = RECT::default();
        let _ = SystemParametersInfoW(
            SPI_GETWORKAREA,
            0,
            Some(&mut wa as *mut RECT as _),
            SYSTEM_PARAMETERS_INFO_UPDATE_FLAGS(0),
        );
        let m = scale(hwnd, 12);
        // Above the timer's window, which sits in the corner.
        let below = scale(hwnd, 128) + m;
        let _ = SetWindowPos(
            hwnd,
            Some(HWND_TOPMOST),
            wa.right - w_ - m,
            wa.bottom - h_ - m - below,
            w_,
            h_,
            SWP_NOACTIVATE,
        );
        let pad = scale(hwnd, 16);
        let (bw, bh) = (scale(hwnd, 120), scale(hwnd, 32));
        let close = RECT {
            left: w_ - pad - bw,
            top: h_ - pad - bh,
            right: w_ - pad,
            bottom: h_ - pad,
        };
        with_ui(|u| {
            u.note = Some(NoteWin {
                hwnd,
                close,
                rang: Vec::new(),
            })
        });
        SetTimer(Some(hwnd), TIMER_NOTE, 1000, None);
        let _ = ShowWindow(hwnd, SW_SHOWNOACTIVATE);
    }
}

fn close_note_window() {
    if let Some(Some(h)) = with_ui(|u| u.note.take().map(|n| n.hwnd)) {
        unsafe {
            let _ = DestroyWindow(h);
        }
    }
}

/// The note window's heading and its big line.
fn note_lines(n: &Note, now: i64) -> (String, String) {
    match n.kind {
        NoteKind::Message => ("From your phone".into(), n.text.clone()),
        NoteKind::Reminder => ("Reminder".into(), n.text.clone()),
        NoteKind::Countdown => {
            let left = n.until.unwrap_or(now) - now;
            if left <= 0 {
                ("Time's up".into(), n.text.clone())
            } else {
                (
                    format!("{} {}", n.text, clock_left(left)),
                    format!(
                        "Until {}",
                        when(n.until.unwrap_or(now)).trim_start_matches("in ")
                    ),
                )
            }
        }
    }
}

fn clock_left(s: i64) -> String {
    if s >= 3600 {
        format!("{}:{:02}:{:02}", s / 3600, s / 60 % 60, s % 60)
    } else {
        format!("{}:{:02}", s / 60, s % 60)
    }
}

fn note_tick() {
    let now = super::now_unix();
    let ring = with_ui(|u| {
        let first = u.notes.first()?;
        let win = u.note.as_mut()?;
        let done = first.kind == NoteKind::Countdown && first.until.is_some_and(|t| t <= now);
        (done && !win.rang.contains(&first.id)).then(|| {
            win.rang.push(first.id.clone());
        })
    })
    .flatten();
    if ring.is_some() {
        unsafe {
            let _ = windows::Win32::System::Diagnostics::Debug::MessageBeep(MB_ICONEXCLAMATION);
        }
    }
    repaint_note();
}

fn paint_note(hwnd: HWND) {
    let theme = Theme::read();
    let Some((note, more, close)) = with_ui(|u| {
        Some((
            u.notes.first()?.clone(),
            u.notes.len() - 1,
            u.note.as_ref()?.close,
        ))
    })
    .flatten() else {
        return;
    };
    let (head, line) = note_lines(&note, super::now_unix());
    let (big, small) = (font(hwnd, 12, true), font(hwnd, 10, false));
    paint(hwnd, |dc, rc| {
        fill(dc, rc, theme.bg());
        let pad = scale(hwnd, 16);
        let mut r = RECT {
            left: pad,
            top: pad,
            right: rc.right - pad,
            bottom: close.top - scale(hwnd, 8),
        };
        let (first, second, first_font, second_font) = if note.kind == NoteKind::Countdown {
            (head.as_str(), line.as_str(), big, small)
        } else {
            (head.as_str(), line.as_str(), small, big)
        };
        text(
            dc,
            first_font,
            if note.kind == NoteKind::Countdown {
                theme.text()
            } else {
                theme.dim()
            },
            first,
            &mut r,
            DT_LEFT | DT_SINGLELINE | DT_END_ELLIPSIS,
        );
        r.top += scale(hwnd, 26);
        text(
            dc,
            second_font,
            if note.kind == NoteKind::Countdown {
                theme.dim()
            } else {
                theme.text()
            },
            second,
            &mut r,
            DT_LEFT | DT_WORDBREAK | DT_END_ELLIPSIS,
        );
        if more > 0 {
            let mut m = RECT {
                left: pad,
                top: close.top,
                right: close.left - pad,
                bottom: close.bottom,
            };
            text(
                dc,
                small,
                theme.dim(),
                &format!("{more} more"),
                &mut m,
                DT_LEFT | DT_VCENTER | DT_SINGLELINE,
            );
        }
        round_rect(dc, close, scale(hwnd, 8), theme.button(), theme.stroke());
        let mut br = close;
        text(
            dc,
            small,
            theme.text(),
            "Close",
            &mut br,
            DT_CENTER | DT_VCENTER | DT_SINGLELINE,
        );
    });
    unsafe {
        let _ = DeleteObject(big.into());
        let _ = DeleteObject(small.into());
    }
}

fn note_click(x: i32, y: i32) {
    let Some(close) = with_ui(|u| u.note.as_ref().map(|n| n.close)).flatten() else {
        return;
    };
    if x >= close.left && x < close.right && y >= close.top && y < close.bottom {
        let empty = with_ui(|u| {
            if !u.notes.is_empty() {
                u.notes.remove(0);
            }
            u.notes.is_empty()
        });
        if empty == Some(true) {
            close_note_window();
        } else {
            repaint_note();
        }
    }
}

unsafe extern "system" fn note_proc(hwnd: HWND, msg: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    match msg {
        WM_PAINT => {
            paint_note(hwnd);
            LRESULT(0)
        }
        WM_ERASEBKGND => LRESULT(1),
        WM_TIMER => {
            note_tick();
            LRESULT(0)
        }
        WM_MOUSEACTIVATE => LRESULT(MA_NOACTIVATE as isize),
        WM_LBUTTONUP => {
            let (x, y) = (
                (lp.0 & 0xffff) as i16 as i32,
                ((lp.0 >> 16) & 0xffff) as i16 as i32,
            );
            note_click(x, y);
            LRESULT(0)
        }
        WM_SETCURSOR => {
            unsafe {
                if let Ok(c) = LoadCursorW(None, IDC_ARROW) {
                    SetCursor(Some(c));
                }
            }
            LRESULT(1)
        }
        _ => unsafe { DefWindowProcW(hwnd, msg, wp, lp) },
    }
}

// ---- Window procedures ----

unsafe extern "system" fn main_proc(hwnd: HWND, msg: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    match msg {
        WM_TRAY => {
            let ev = (lp.0 & 0xffff) as u32;
            if ev == WM_CONTEXTMENU || ev == WM_LBUTTONUP || ev == NIN_SELECT || ev == NIN_KEYSELECT
            {
                show_menu(hwnd);
            }
            LRESULT(0)
        }
        WM_POST => {
            let p = unsafe { Box::from_raw(lp.0 as *mut Post) };
            match *p {
                Post::TimerWarn(t) => open_timer(t),
                Post::TimerClear => close_timer(),
                Post::Note(n) => add_note(n),
                Post::NoteCancel(id) => drop_note(&id),
                Post::PairDone(name) => {
                    if let Some(Some(h)) = with_ui(|u| {
                        u.pair.as_mut().map(|p| {
                            p.done = Some(name.clone());
                            p.hwnd
                        })
                    }) {
                        unsafe {
                            let _ = InvalidateRect(Some(h), None, false);
                            SetTimer(Some(h), TIMER_CLOSE, 2500, None);
                        }
                    }
                }
                Post::ScreenOff => unsafe {
                    DefWindowProcW(
                        hwnd,
                        WM_SYSCOMMAND,
                        WPARAM(SC_MONITORPOWER as usize),
                        LPARAM(2),
                    );
                },
                Post::Quit => unsafe { PostQuitMessage(0) },
            }
            LRESULT(0)
        }
        WM_SETTINGCHANGE | WM_DPICHANGED | WM_DISPLAYCHANGE => {
            with_ui(add_tray);
            if msg != WM_DPICHANGED {
                super::display::changed();
            }
            unsafe { DefWindowProcW(hwnd, msg, wp, lp) }
        }
        WM_POWERBROADCAST if wp.0 == PBT_POWERSETTINGCHANGE as usize && lp.0 != 0 => {
            let s = unsafe { &*(lp.0 as *const POWERBROADCAST_SETTING) };
            if s.PowerSetting == GUID_CONSOLE_DISPLAY_STATE && s.DataLength >= 1 {
                // 0 off, 1 on, 2 dimmed (still showing).
                super::display::screen_state(s.Data[0] != 0);
            }
            LRESULT(1)
        }
        WM_DESTROY => {
            with_ui(|u| unsafe {
                let _ = Shell_NotifyIconW(NIM_DELETE, &tray_data(u.main, u.icon));
            });
            unsafe { PostQuitMessage(0) };
            LRESULT(0)
        }
        _ => {
            if with_ui(|u| u.taskbar_created == msg && msg != 0) == Some(true) {
                // Explorer restarted: the icon must be added again.
                with_ui(|u| {
                    u.icon = HICON::default();
                    add_tray(u)
                });
                return LRESULT(0);
            }
            unsafe { DefWindowProcW(hwnd, msg, wp, lp) }
        }
    }
}

unsafe extern "system" fn pair_proc(hwnd: HWND, msg: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    match msg {
        WM_PAINT => {
            paint_pair(hwnd);
            LRESULT(0)
        }
        WM_ERASEBKGND => LRESULT(1),
        WM_TIMER if wp.0 == TIMER_TICK => {
            pair_tick(hwnd);
            LRESULT(0)
        }
        WM_TIMER if wp.0 == TIMER_CLOSE => {
            close_pair(hwnd);
            LRESULT(0)
        }
        WM_KEYDOWN if wp.0 == VK_ESCAPE_CODE => {
            close_pair(hwnd);
            LRESULT(0)
        }
        WM_CLOSE => {
            close_pair(hwnd);
            LRESULT(0)
        }
        WM_DPICHANGED => {
            let r = unsafe { &*(lp.0 as *const RECT) };
            unsafe {
                let _ = SetWindowPos(
                    hwnd,
                    None,
                    r.left,
                    r.top,
                    r.right - r.left,
                    r.bottom - r.top,
                    SWP_NOZORDER,
                );
            }
            LRESULT(0)
        }
        WM_SETTINGCHANGE => {
            dark_frame(hwnd, Theme::read());
            unsafe {
                let _ = InvalidateRect(Some(hwnd), None, false);
            }
            LRESULT(0)
        }
        _ => unsafe { DefWindowProcW(hwnd, msg, wp, lp) },
    }
}

const VK_ESCAPE_CODE: usize = 0x1b;

unsafe extern "system" fn timer_proc(hwnd: HWND, msg: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    match msg {
        WM_PAINT => {
            paint_timer(hwnd);
            LRESULT(0)
        }
        WM_ERASEBKGND => LRESULT(1),
        WM_TIMER => {
            unsafe {
                let _ = InvalidateRect(Some(hwnd), None, false);
            }
            LRESULT(0)
        }
        WM_MOUSEACTIVATE => LRESULT(MA_NOACTIVATE as isize),
        WM_LBUTTONUP => {
            let (x, y) = (
                (lp.0 & 0xffff) as i16 as i32,
                ((lp.0 >> 16) & 0xffff) as i16 as i32,
            );
            timer_click(x, y);
            LRESULT(0)
        }
        WM_SETCURSOR => {
            unsafe {
                if let Ok(c) = LoadCursorW(None, IDC_ARROW) {
                    SetCursor(Some(c));
                }
            }
            LRESULT(1)
        }
        _ => unsafe { DefWindowProcW(hwnd, msg, wp, lp) },
    }
}

fn register(name: PCWSTR, proc_: WNDPROC) {
    unsafe {
        let inst = GetModuleHandleW(None).unwrap_or_default();
        let wc = WNDCLASSEXW {
            cbSize: size_of::<WNDCLASSEXW>() as u32,
            style: CS_HREDRAW | CS_VREDRAW,
            lpfnWndProc: proc_,
            hInstance: inst.into(),
            hCursor: LoadCursorW(None, IDC_ARROW).unwrap_or_default(),
            lpszClassName: name,
            ..Default::default()
        };
        RegisterClassExW(&wc);
    }
}

/// Creates the tray icon and its hidden window on this thread.
pub fn create(link: Arc<Link>) -> Result<Poster, String> {
    unsafe {
        let _ = SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    }
    register(w!("PCAgentTray"), Some(main_proc));
    register(w!("PCAgentPair"), Some(pair_proc));
    register(w!("PCAgentTimer"), Some(timer_proc));
    register(w!("PCAgentNote"), Some(note_proc));
    let main = unsafe {
        CreateWindowExW(
            WINDOW_EX_STYLE(0),
            w!("PCAgentTray"),
            w!("PC Agent"),
            WS_OVERLAPPED,
            0,
            0,
            0,
            0,
            None,
            None,
            Some(GetModuleHandleW(None).unwrap_or_default().into()),
            None,
        )
    }
    .map_err(|e| e.to_string())?;
    let taskbar_created = unsafe { RegisterWindowMessageW(w!("TaskbarCreated")) };
    // The monitor going to standby and back arrives as WM_POWERBROADCAST, the current state at once.
    unsafe {
        let _ = RegisterPowerSettingNotification(
            windows::Win32::Foundation::HANDLE(main.0),
            &GUID_CONSOLE_DISPLAY_STATE,
            DEVICE_NOTIFY_WINDOW_HANDLE,
        );
    }
    UI.with(|u| {
        *u.borrow_mut() = Some(Ui {
            main,
            link,
            taskbar_created,
            icon: HICON::default(),
            pair: None,
            timer: None,
            notes: Vec::new(),
            note: None,
        });
    });
    with_ui(add_tray);
    Ok(Poster(main.0 as isize))
}

pub fn run_loop() {
    let mut msg = MSG::default();
    unsafe {
        while GetMessageW(&mut msg, None, 0, 0).as_bool() {
            let _ = TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }
    with_ui(|u| unsafe {
        let _ = Shell_NotifyIconW(NIM_DELETE, &tray_data(u.main, u.icon));
    });
}

/// Draws the tray glyph at a size as ASCII, for the tests.
#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn glyph_is_the_launchers_monitor_with_a_power_symbol() {
        for size in [16usize, 20, 24, 32, 64] {
            let a = glyph(size);
            // Viewport units to this icon's pixels.
            let at = |vx: f32, vy: f32| {
                let k = size as f32 / 52.0;
                let (x, y) = (((vx - 28.0) * k) as usize, ((vy - 29.0) * k) as usize);
                a[y.min(size - 1) * size + x.min(size - 1)]
            };
            assert!(at(34.0, 50.0) > 0.9, "screen filled at {size}");
            assert!(at(54.0, 74.0) > 0.9, "foot at {size}");
            assert!(
                at(20.0, 20.0) < 0.1 && at(85.0, 85.0) < 0.1,
                "corners at {size}"
            );
            if size >= 32 {
                assert!(at(54.0, 45.0) < 0.2, "power bar cut out at {size}");
                assert!(at(46.5, 52.0) < 0.2, "ring cut out at {size}");
                assert!(at(48.5, 41.0) > 0.8, "ring open at the top at {size}");
            }
            assert!(a.iter().all(|v| (0.0..=1.0).contains(v)));
        }
    }

    #[test]
    fn status_reads_the_services_answer() {
        let s = json!({
            "version": "1.4.0", "now": 1_766_200_600, "port": 47600,
            "wake": {"ready": false, "missing": ["Turn on Wake on Magic Packet"], "mac": "", "broadcast": null},
            "addresses": {"home": "192.168.31.166", "tailscale": null, "port": 47600},
            "phones": ["Pixel 10 Pro XL"], "listening": 1, "timer": null,
            "relay": {"name": "Mi A3", "seenUnix": 1_766_200_000},
        });
        let lines = status_lines(&s);
        assert_eq!(lines[0], "Service 1.4.0 running, tray helper connected");
        assert_eq!(lines[1], "Port 47600 at 192.168.31.166");
        assert_eq!(lines[2], "Wake: not set up (Turn on Wake on Magic Packet)");
        assert_eq!(lines[3], "Tailscale: not on a tailnet");
        assert_eq!(lines[4], "Paired phones: Pixel 10 Pro XL");
        assert_eq!(lines[6], "Timer: none");
        assert_eq!(lines[7], "Relay: Mi A3, seen 10 min ago");
        assert_eq!(ago(30), "just now");
        assert_eq!(ago(3 * 86_400), "3 days ago");
    }

    #[test]
    fn certificate_is_grouped_for_reading() {
        assert_eq!(group("abcdef0123456789ffff"), "abcd ef01 2345 6789");
    }

    #[test]
    fn note_lines_read() {
        let n = |kind, until| Note {
            id: "a".into(),
            kind,
            text: "Food".into(),
            until,
        };
        assert_eq!(
            note_lines(&n(NoteKind::Message, None), 0),
            ("From your phone".into(), "Food".into())
        );
        assert_eq!(note_lines(&n(NoteKind::Reminder, None), 0).0, "Reminder");
        assert_eq!(
            note_lines(&n(NoteKind::Countdown, Some(1000)), 400).0,
            "Food 10:00"
        );
        assert_eq!(
            note_lines(&n(NoteKind::Countdown, Some(1000)), 1000),
            ("Time's up".into(), "Food".into())
        );
        assert_eq!(clock_left(3725), "1:02:05");
    }

    #[test]
    fn countdown_words() {
        let now = super::super::now_unix();
        assert_eq!(when(now + 59), "in 1 min");
        assert_eq!(when(now + 3600 * 2 + 600), "in 2 h 10 min");
        assert_eq!(action_words(TimerAction::Shutdown).1, "Shutting down");
    }

    #[test]
    fn qr_of_the_fixture_fits() {
        let uri = include_str!("../../../protocol/fixtures/qr.txt").trim();
        let q = QrCode::encode_text(uri, QrCodeEcc::Medium).unwrap();
        assert!(q.size() <= 73, "QR version too high: {}", q.size());
        assert!(crate::proto::QrPayload::parse(uri).is_some());
    }
}
