//! On-demand, unlocked-session capture. Window mode asks that window to paint its own DC.
//! There is no fallback to a desktop crop that could expose overlapping applications.
use crate::mirror::Command;
use serde_json::{Value, json};
use std::{ptr, sync::Mutex};
use windows::Win32::{
    Foundation::{HANDLE, HWND, LPARAM, POINT, RECT},
    Graphics::{
        Dwm::{DWMWA_CLOAKED, DwmGetWindowAttribute},
        Gdi::*,
        GdiPlus as gdip,
    },
    Storage::Xps::{PRINT_WINDOW_FLAGS, PrintWindow},
    System::{
        Com::{
            COINIT_MULTITHREADED, CoInitializeEx, CoUninitialize, STREAM_SEEK_END, STREAM_SEEK_SET,
            StructuredStorage::CreateStreamOnHGlobal,
        },
        RemoteDesktop::*,
        StationsAndDesktops::*,
    },
    UI::{
        HiDpi::{DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2, SetThreadDpiAwarenessContext},
        WindowsAndMessaging::*,
    },
};
use windows::core::{BOOL, GUID, PWSTR};

const LOCKED: &str = "Unlock the PC and close any Windows security prompt";
const MISSING: &str = "That window is unavailable. Restore it on the PC or choose another window.";
const FAILED: &str = "Windows could not capture this picture";
const JPEG: GUID = GUID::from_u128(0x557cf401_1a04_11d3_9a73_0000f81ef32e);

/// An input desktop can also exist in a disconnected session. Require both a live, unlocked
/// session and the normal Windows desktop, including after any blocking capture.
pub(super) fn available() -> Result<(), String> {
    unsafe {
        let mut data = PWSTR::null();
        let mut size = 0;
        WTSQuerySessionInformationW(
            None,
            WTS_CURRENT_SESSION,
            WTSSessionInfoEx,
            &mut data,
            &mut size,
        )
        .map_err(|_| LOCKED)?;
        if data.is_null() {
            return Err(LOCKED.into());
        }
        let ready = if size as usize >= size_of::<WTSINFOEXW>() {
            let info = data.0.cast::<WTSINFOEXW>().read_unaligned();
            let session = info.Data.WTSInfoExLevel1;
            info.Level == 1
                && session.SessionState == WTSActive
                && session.SessionFlags == WTS_SESSIONSTATE_UNLOCK as i32
        } else {
            false
        };
        WTSFreeMemory(data.0.cast());
        if !ready {
            return Err(LOCKED.into());
        }
        let d = OpenInputDesktop(DESKTOP_CONTROL_FLAGS(0), false, DESKTOP_READOBJECTS)
            .map_err(|_| LOCKED)?;
        let mut name = [0u16; 64];
        let ok = GetUserObjectInformationW(
            HANDLE(d.0),
            UOI_NAME,
            Some(name.as_mut_ptr().cast()),
            size_of_val(&name) as u32,
            None,
        )
        .is_ok();
        let _ = CloseDesktop(d);
        if !ok
            || !String::from_utf16_lossy(&name)
                .trim_end_matches(char::from(0))
                .eq_ignore_ascii_case("Default")
        {
            return Err(LOCKED.into());
        }
    }
    Ok(())
}

fn id(hwnd: HWND) -> Option<String> {
    unsafe {
        if !IsWindowVisible(hwnd).as_bool()
            || IsIconic(hwnd).as_bool()
            || hwnd == GetShellWindow()
            || GetAncestor(hwnd, GA_ROOT) != hwnd
            || IsHungAppWindow(hwnd).as_bool()
        {
            return None;
        }
        let mut cloak = 0u32;
        if DwmGetWindowAttribute(hwnd, DWMWA_CLOAKED, ptr::from_mut(&mut cloak).cast(), 4).is_err()
            || cloak != 0
        {
            return None;
        }
        let mut affinity = 0;
        if GetWindowDisplayAffinity(hwnd, &mut affinity).is_ok() && affinity != 0 {
            return None;
        }
        let mut pid = 0;
        if GetWindowThreadProcessId(hwnd, Some(&mut pid)) == 0
            || pid == 0
            || pid == std::process::id()
        {
            return None;
        }
        Some(format!("{}:{pid}", hwnd.0 as usize))
    }
}

unsafe extern "system" fn collect(hwnd: HWND, param: LPARAM) -> BOOL {
    let windows = unsafe { &mut *(param.0 as *mut Vec<Value>) };
    if windows.len() < 128
        && let Some(id) = id(hwnd)
    {
        let mut title = [0u16; 256];
        let len = unsafe { GetWindowTextW(hwnd, &mut title) };
        if len > 0 {
            windows.push(json!({"id":id,"title":String::from_utf16_lossy(&title[..len as usize])}));
        }
    }
    BOOL(1)
}

struct Source {
    window: Option<HWND>,
    left: i32,
    top: i32,
    w: i32,
    h: i32,
}

impl Source {
    fn find(window: &str) -> Result<Self, String> {
        let source = unsafe {
            if window.is_empty() {
                Self {
                    window: None,
                    left: 0,
                    top: 0,
                    w: GetSystemMetrics(SM_CXSCREEN),
                    h: GetSystemMetrics(SM_CYSCREEN),
                }
            } else {
                let n = window
                    .split_once(':')
                    .and_then(|(h, _)| h.parse::<usize>().ok())
                    .ok_or(MISSING)?;
                let hwnd = HWND(n as _);
                if n == 0 || id(hwnd).as_deref() != Some(window) {
                    return Err(MISSING.into());
                }
                let mut r = RECT::default();
                GetWindowRect(hwnd, &mut r).map_err(|_| MISSING)?;
                Self {
                    window: Some(hwnd),
                    left: r.left,
                    top: r.top,
                    w: r.right.saturating_sub(r.left),
                    h: r.bottom.saturating_sub(r.top),
                }
            }
        };
        if !(1..=8192).contains(&source.w)
            || !(1..=8192).contains(&source.h)
            || source.w * source.h > 33_554_432
        {
            return Err(FAILED.into());
        }
        Ok(source)
    }

    fn size(&self, full: bool) -> (i32, i32) {
        let longest = self.w.max(self.h);
        let limit = if full { longest } else { longest.min(1280) };
        let scale = |n: i32| ((n * limit + longest / 2) / longest).max(1);
        (scale(self.w), scale(self.h))
    }

    fn point(&self, x: u16, y: u16) -> POINT {
        let position = |p: u16, n: i32| (i32::from(p) * (n - 1) + 32767) / 65535;
        POINT {
            x: self.left.saturating_add(position(x, self.w)),
            y: self.top.saturating_add(position(y, self.h)),
        }
    }

    fn tap(&self, x: u16, y: u16) -> Result<(), String> {
        use crate::input::{Button, Input};
        let p = self.point(x, y);
        let visible = || {
            self.window
                .is_none_or(|w| unsafe { GetAncestor(WindowFromPoint(p), GA_ROOT) == w })
        };
        if !visible() {
            return Err("Another window covers that spot on the PC".into());
        }
        available()?;
        unsafe {
            SetCursorPos(p.x, p.y).map_err(|_| "Windows refused the pointer")?;
            let mut position = POINT::default();
            if GetCursorPos(&mut position).is_err() || position != p || !visible() {
                return Err("That spot is not available on the PC".into());
            }
        }
        if !super::input::apply(&[Input::Click {
            button: Button::Left,
        }]) {
            return Err("Windows refused the click".into());
        }
        Ok(())
    }

    fn capture(&self, full: bool) -> Result<Vec<u8>, String> {
        // PrintWindow is synchronous. A stalled application can hold at most one helper request.
        static BUSY: Mutex<()> = Mutex::new(());
        let _guard = BUSY
            .try_lock()
            .map_err(|_| "The PC is still drawing the previous picture")?;
        let (w, h) = self.size(full);
        unsafe {
            let screen = Screen(GetDC(None));
            if screen.0.is_invalid() {
                return Err(FAILED.into());
            }
            let output = Bitmap::new(screen.0, w, h)?;
            let painted;
            let src = if let Some(hwnd) = self.window {
                painted = Bitmap::new(screen.0, self.w, self.h)?;
                if !PatBlt(painted.dc, 0, 0, self.w, self.h, BLACKNESS).as_bool()
                    || !PrintWindow(hwnd, painted.dc, PRINT_WINDOW_FLAGS(PW_RENDERFULLCONTENT))
                        .as_bool()
                {
                    return Err("This window cannot be mirrored".into());
                }
                painted.dc
            } else {
                screen.0
            };
            if (w, h) == (self.w, self.h) {
                BitBlt(output.dc, 0, 0, w, h, Some(src), 0, 0, SRCCOPY).map_err(|_| FAILED)?;
            } else {
                SetStretchBltMode(output.dc, HALFTONE);
                if !StretchBlt(
                    output.dc,
                    0,
                    0,
                    w,
                    h,
                    Some(src),
                    0,
                    0,
                    self.w,
                    self.h,
                    SRCCOPY,
                )
                .as_bool()
                {
                    return Err(FAILED.into());
                }
            }
            if !full && self.window.is_none() {
                let mut cursor = CURSORINFO {
                    cbSize: size_of::<CURSORINFO>() as u32,
                    ..Default::default()
                };
                if GetCursorInfo(&mut cursor).is_ok() && cursor.flags == CURSOR_SHOWING {
                    let p = cursor.ptScreenPos;
                    let _ = DrawIconEx(
                        output.dc,
                        p.x * w / self.w,
                        p.y * h / self.h,
                        HICON(cursor.hCursor.0),
                        20,
                        20,
                        0,
                        None,
                        DI_NORMAL,
                    );
                }
            }
            SelectObject(output.dc, output.old);
            output.jpeg()
        }
    }
}

struct Screen(HDC);
impl Drop for Screen {
    fn drop(&mut self) {
        unsafe {
            ReleaseDC(None, self.0);
        }
    }
}

struct Bitmap {
    dc: HDC,
    image: HBITMAP,
    old: HGDIOBJ,
}

impl Drop for Bitmap {
    fn drop(&mut self) {
        unsafe {
            let _ = DeleteDC(self.dc);
            let _ = DeleteObject(self.image.into());
        }
    }
}

impl Bitmap {
    fn new(screen: HDC, w: i32, h: i32) -> Result<Self, String> {
        unsafe {
            let mut b = Self {
                dc: CreateCompatibleDC(Some(screen)),
                image: CreateCompatibleBitmap(screen, w, h),
                old: HGDIOBJ::default(),
            };
            if b.dc.is_invalid() || b.image.is_invalid() {
                return Err(FAILED.into());
            }
            b.old = SelectObject(b.dc, b.image.into());
            if b.old.is_invalid() {
                return Err(FAILED.into());
            }
            Ok(b)
        }
    }

    fn jpeg(&self) -> Result<Vec<u8>, String> {
        let mut token = 0;
        let settings = gdip::GdiplusStartupInput {
            GdiplusVersion: 1,
            SuppressExternalCodecs: BOOL(1),
            ..Default::default()
        };
        unsafe {
            CoInitializeEx(None, COINIT_MULTITHREADED)
                .ok()
                .map_err(|_| FAILED)?;
            if gdip::GdiplusStartup(&mut token, &settings, ptr::null_mut()) != gdip::Ok {
                CoUninitialize();
                return Err(FAILED.into());
            }
            let result = self.encode();
            gdip::GdiplusShutdown(token);
            CoUninitialize();
            result
        }
    }

    fn encode(&self) -> Result<Vec<u8>, String> {
        unsafe {
            let stream = CreateStreamOnHGlobal(Default::default(), true).map_err(|_| FAILED)?;
            let mut image = ptr::null_mut();
            if gdip::GdipCreateBitmapFromHBITMAP(self.image, HPALETTE::default(), &mut image)
                != gdip::Ok
            {
                return Err(FAILED.into());
            }
            let saved = gdip::GdipSaveImageToStream(image.cast(), &stream, &JPEG, ptr::null());
            gdip::GdipDisposeImage(image.cast());
            if saved != gdip::Ok {
                return Err(FAILED.into());
            }
            let mut size = 0;
            stream
                .Seek(0, STREAM_SEEK_END, Some(&mut size))
                .map_err(|_| FAILED)?;
            // The helper's JSON pipe line must fit 4 MiB after Base64 expansion.
            if !(1..=3_000_000).contains(&size) {
                return Err("This picture is too large. Try a smaller window.".into());
            }
            stream.Seek(0, STREAM_SEEK_SET, None).map_err(|_| FAILED)?;
            let mut bytes = vec![0; size as usize];
            let mut read = 0;
            if stream
                .Read(bytes.as_mut_ptr().cast(), size as u32, Some(&mut read))
                .is_err()
                || u64::from(read) != size
            {
                return Err(FAILED.into());
            }
            Ok(bytes)
        }
    }
}

pub fn request(args: Value) -> Result<Value, String> {
    let cmd: Command = serde_json::from_value(args).map_err(|_| "Invalid mirror request")?;
    available()?;
    // Requests run on a fresh helper thread. Keep GDI and pointer coordinates in physical pixels.
    unsafe {
        SetThreadDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    }
    match cmd {
        Command::Windows => {
            let mut windows = Vec::<Value>::new();
            unsafe { EnumWindows(Some(collect), LPARAM(ptr::from_mut(&mut windows) as isize)) }
                .map_err(|_| "Could not list windows")?;
            available()?;
            Ok(json!({"windows":windows}))
        }
        Command::Frame { window, full } => {
            let target = Source::find(&window)?;
            let jpeg = target.capture(full)?;
            available()?;
            if target
                .window
                .is_some_and(|w| id(w).as_deref() != Some(&window))
            {
                return Err(MISSING.into());
            }
            Ok(json!({"jpeg":crate::proto::base64(&jpeg)}))
        }
        Command::Ocr { window } => {
            let target = Source::find(&window)?;
            let jpeg = target.capture(true)?;
            available()?;
            let text = super::ocr::read(&jpeg)?;
            available()?;
            if target
                .window
                .is_some_and(|w| id(w).as_deref() != Some(&window))
            {
                return Err(MISSING.into());
            }
            Ok(json!({"text":text}))
        }
        Command::Tap { window, x, y } => {
            Source::find(&window)?.tap(x, y)?;
            Ok(json!({}))
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn scales_including_portrait_and_coordinates_on_left_monitor() {
        let mut s = Source {
            window: None,
            left: -2560,
            top: 3,
            w: 2560,
            h: 1440,
        };
        assert_eq!(s.size(false), (1280, 720));
        assert_eq!(s.size(true), (2560, 1440));
        assert_eq!(s.point(0, 0), POINT { x: -2560, y: 3 });
        assert_eq!(s.point(65535, 65535), POINT { x: -1, y: 1442 });
        s.w = 720;
        s.h = 1920;
        assert_eq!(s.size(false), (480, 1280));
        assert_eq!(s.point(32768, 32768), POINT { x: -2200, y: 963 });
    }

    #[test]
    #[ignore = "requires an unlocked interactive session, checks JPEG markers in memory"]
    fn interactive_frame() {
        let frame = request(json!({"action":"frame","window":"","full":false})).unwrap();
        let bytes = crate::proto::unbase64(frame["jpeg"].as_str().unwrap()).unwrap();
        assert!(bytes.starts_with(&[255, 216]) && bytes.ends_with(&[255, 217]));
    }
}
