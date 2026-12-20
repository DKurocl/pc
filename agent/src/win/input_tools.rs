//! A local physical key in the foreground notice is required for every short, fixed action.
use serde_json::Value;
use std::{
    sync::Mutex,
    thread,
    time::{Duration, Instant},
};
use windows::Win32::{
    Foundation::{HWND, POINT},
    Graphics::Gdi::UpdateWindow,
    UI::{
        Input::{
            KeyboardAndMouse::{BlockInput, GetAsyncKeyState, VK_ESCAPE, VK_F8},
            *,
        },
        WindowsAndMessaging::*,
    },
};
use windows::core::w;

const CANCEL: &str = "Cancelled on the PC or confirmation expired.";
const NO_UI: &str = "The PC could not show a confirmation.";
const CLEANING: Duration = Duration::from_secs(9);
const DEMO: Duration = Duration::from_secs(3);
const ASK: Duration = Duration::from_secs(20);
static RUNNING: Mutex<()> = Mutex::new(());
static LAST: Mutex<Option<&'static str>> = Mutex::new(None);

#[derive(Clone, Copy, Debug, PartialEq)]
enum Tool {
    Clean,
    Demo,
}

fn parse(args: &Value) -> Option<Tool> {
    if args.as_object()?.len() != 2 || args["confirmed"] != true {
        return None;
    }
    match args["action"].as_str()? {
        "cleanInput" => Some(Tool::Clean),
        "pointerDemo" => Some(Tool::Demo),
        _ => None,
    }
}

fn status(message: &'static str) {
    *LAST.lock().unwrap_or_else(|e| e.into_inner()) = Some(message);
}
pub(super) fn last() -> Option<&'static str> {
    *LAST.lock().unwrap_or_else(|e| e.into_inner())
}

pub(super) fn start(args: &Value) -> Result<(), String> {
    let tool = parse(args).ok_or("Confirm a supported input tool")?;
    let (sender, receiver) = std::sync::mpsc::channel();
    thread::Builder::new().name("PC input tools".into()).spawn(move||{
        let Ok(_lock)=RUNNING.try_lock() else{let _=sender.send(Err("A tool is already open on the PC.".into()));return;};
        let Ok(panel)=Panel::open() else{let _=sender.send(Err(NO_UI.into()));return;};
        let intro=match tool{
            Tool::Clean=>"Pause keyboard and mouse for 9 seconds for cleaning?\r\nCtrl+Alt+Del releases them immediately.",
            Tool::Demo=>"Move the pointer for 3 seconds?\r\nMoving the mouse cancels the demonstration."
        };
        if panel.show(&format!("{intro}\r\n\r\nClick this window and press F8 on the PC to confirm.\r\nEsc cancels. This request expires in 20 seconds.")).is_err(){
            let _=sender.send(Err(NO_UI.into()));return;
        }
        status("Press F8 in the PC window within 20 seconds. Esc cancels.");
        if sender.send(Ok(())).is_err(){return;}
        let result=match panel.confirm(){
            Ok(())=>match tool{Tool::Clean=>clean(&panel),Tool::Demo=>demo(&panel)},
            Err(e)=>Err(e)
        };
        let message=match result{Ok(s)|Err(s)=>s};
        status(message);
        if panel.show(message).is_ok(){
            let until=Instant::now()+Duration::from_secs(2);
            while Instant::now()<until && panel.events().is_ok(){thread::sleep(Duration::from_millis(30));}
        }
    }).map_err(|_|NO_UI)?;
    receiver
        .recv_timeout(Duration::from_secs(2))
        .map_err(|_| NO_UI)?
}

struct Panel {
    window: HWND,
    label: HWND,
}

fn register(window: HWND, remove: bool) -> windows::core::Result<()> {
    let device = RAWINPUTDEVICE {
        usUsagePage: 1,
        usUsage: 6,
        dwFlags: if remove {
            RIDEV_REMOVE
        } else {
            RAWINPUTDEVICE_FLAGS(0)
        },
        hwndTarget: window,
    };
    unsafe { RegisterRawInputDevices(&[device], size_of::<RAWINPUTDEVICE>() as u32) }
}

impl Drop for Panel {
    fn drop(&mut self) {
        let _ = register(HWND::default(), true);
        let _ = unsafe { DestroyWindow(self.window) };
    }
}

impl Panel {
    fn open() -> windows::core::Result<Self> {
        unsafe {
            let window = CreateWindowExW(
                WS_EX_TOPMOST,
                w!("STATIC"),
                w!("PC Agent · Input tools"),
                WS_POPUP | WS_CAPTION | WS_SYSMENU,
                ((GetSystemMetrics(SM_CXSCREEN) - 620) / 2).max(0),
                64,
                620,
                230,
                None,
                None,
                None,
                None,
            )?;
            let mut panel = Self {
                window,
                label: HWND::default(),
            };
            panel.label = CreateWindowExW(
                WINDOW_EX_STYLE(0),
                w!("STATIC"),
                w!(""),
                WS_CHILD | WS_VISIBLE,
                20,
                18,
                565,
                156,
                Some(window),
                None,
                None,
                None,
            )?;
            register(window, false)?;
            let _ = ShowWindow(window, SW_SHOW);
            let _ = SetForegroundWindow(window);
            Ok(panel)
        }
    }

    fn show(&self, text: &str) -> Result<(), &'static str> {
        unsafe {
            if !IsWindowVisible(self.window).as_bool() {
                return Err(CANCEL);
            }
            SetWindowTextW(self.label, super::pcwstr(&super::wide(text))).map_err(|_| NO_UI)?;
            if !UpdateWindow(self.label).as_bool() {
                return Err(NO_UI);
            }
        }
        Ok(())
    }

    fn events(&self) -> Result<bool, &'static str> {
        let mut consent = false;
        unsafe {
            let mut msg = MSG::default();
            for _ in 0..64 {
                if !PeekMessageW(&mut msg, None, 0, 0, PM_REMOVE).as_bool() {
                    break;
                }
                if msg.message == WM_CLOSE
                    || msg.message == WM_QUIT
                    || (msg.message == WM_KEYDOWN && msg.wParam.0 == VK_ESCAPE.0 as usize)
                {
                    return Err(CANCEL);
                }
                if msg.hwnd == self.window
                    && msg.message == WM_INPUT
                    && GetForegroundWindow() == self.window
                {
                    let mut data = RAWINPUT::default();
                    let mut size = size_of::<RAWINPUT>() as u32;
                    let n = GetRawInputData(
                        HRAWINPUT(msg.lParam.0 as _),
                        RID_INPUT,
                        Some((&raw mut data).cast()),
                        &mut size,
                        size_of::<RAWINPUTHEADER>() as u32,
                    );
                    if n != u32::MAX
                        && n >= (size_of::<RAWINPUTHEADER>() + size_of::<RAWKEYBOARD>()) as u32
                        && data.header.dwType == RIM_TYPEKEYBOARD.0
                        && !data.header.hDevice.is_invalid()
                    {
                        let key = data.data.keyboard;
                        if key.VKey == VK_F8.0 && key.Message == WM_KEYDOWN {
                            consent = true;
                        }
                    }
                }
                let _ = TranslateMessage(&msg);
                DispatchMessageW(&msg);
            }
            if !IsWindowVisible(self.window).as_bool() {
                return Err(CANCEL);
            }
        }
        Ok(consent)
    }

    fn confirm(&self) -> Result<(), &'static str> {
        let start = Instant::now();
        let mut released = false;
        while start.elapsed() < ASK {
            let pressed = self.events()?;
            if released
                && pressed
                && start.elapsed() < ASK
                && unsafe { GetForegroundWindow() } == self.window
                && super::mirror::available().is_ok()
            {
                return Ok(());
            }
            if unsafe { GetAsyncKeyState(VK_F8.0 as i32) } >= 0 {
                released = true;
            }
            thread::sleep(Duration::from_millis(15));
        }
        Err(CANCEL)
    }
}

fn clean(panel: &Panel) -> Result<&'static str, &'static str> {
    let notice = "Cleaning · Keyboard and mouse pause for 9 seconds.\r\nPress Ctrl+Alt+Del to release immediately.";
    panel.show(notice)?;
    if unsafe { GetForegroundWindow() } != panel.window {
        return Err(CANCEL);
    }
    status("Cleaning requested. Ctrl+Alt+Del releases input immediately.");
    // Only the calling thread can release input. It does no message dispatch or remote calls while blocked.
    // Windows also releases on Ctrl+Alt+Del and when this thread exits.
    let (stop, wait) = std::sync::mpsc::channel::<()>();
    let worker = thread::Builder::new()
        .name("PC cleaning timer".into())
        .spawn(move || {
            unsafe { BlockInput(true) }
                .map_err(|_| "Windows did not permit the pause. No elevation was requested.")?;
            let _ = wait.recv_timeout(CLEANING);
            unsafe { BlockInput(false) }.map_err(|_| "The cleaning pause ended early.")?;
            Ok("Cleaning pause finished.")
        })
        .map_err(|_| NO_UI)?;
    while !worker.is_finished() {
        if panel.events().is_err() || super::mirror::available().is_err() {
            let _ = stop.send(());
            break;
        }
        thread::sleep(Duration::from_millis(30));
    }
    worker.join().map_err(|_| "The pause ended.")?
}

fn offset(step: i32) -> i32 {
    if step <= 30 {
        step * 2
    } else {
        (60 - step) * 2
    }
}

fn demo(panel: &Panel) -> Result<&'static str, &'static str> {
    let notice = "Pointer demo · Move the mouse or press Esc to stop.";
    panel.show(notice)?;
    status(notice);
    let mut pos = POINT::default();
    unsafe { GetCursorPos(&mut pos) }.map_err(|_| CANCEL)?;
    let initial = pos;
    let direction = if pos.x < unsafe { GetSystemMetrics(SM_CXSCREEN) } / 2 {
        1
    } else {
        -1
    };
    let start = Instant::now();
    for step in 1..=60 {
        if start.elapsed() >= DEMO {
            return Err(CANCEL);
        }
        panel.events()?;
        let mut current = POINT::default();
        unsafe {
            GetCursorPos(&mut current).map_err(|_| CANCEL)?;
            if GetForegroundWindow() != panel.window
                || current != pos
                || GetAsyncKeyState(1) < 0
                || GetAsyncKeyState(2) < 0
            {
                return Err(CANCEL);
            }
            pos.x = initial.x + direction * offset(step);
            SetCursorPos(pos.x, pos.y).map_err(|_| CANCEL)?;
        }
        thread::sleep(Duration::from_millis(40));
    }
    Ok("Pointer demo finished.")
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn input_tools_have_fixed_bounds_and_no_remote_confirmation_of_local_prompt() {
        for (text, tool) in [
            (
                include_str!("../../../protocol/fixtures/clean-input.json"),
                Tool::Clean,
            ),
            (
                include_str!("../../../protocol/fixtures/pointer-demo.json"),
                Tool::Demo,
            ),
        ] {
            let mut args: Value = serde_json::from_str(text).unwrap();
            assert_eq!(parse(&args), Some(tool));
            args["confirmed"] = Value::Bool(false);
            assert_eq!(parse(&args), None);
            args["confirmed"] = Value::Bool(true);
            args["duration"] = 100.into();
            assert_eq!(parse(&args), None);
        }
        assert!(CLEANING < Duration::from_secs(10));
        assert_eq!(offset(60), 0);
        assert_eq!((0..=60).map(offset).max(), Some(60));
    }
}
