//! Mouse and keyboard from the phone (SPEC.md 1.6), applied with SendInput in the signed-in session.

use crate::input::{ALT, Button, CTRL, Input, SHIFT, WIN};
use windows::Win32::UI::Input::KeyboardAndMouse::*;

fn mouse(flags: MOUSE_EVENT_FLAGS, dx: i32, dy: i32, data: i32) -> INPUT {
    INPUT {
        r#type: INPUT_MOUSE,
        Anonymous: INPUT_0 {
            mi: MOUSEINPUT {
                dx,
                dy,
                mouseData: data as u32,
                dwFlags: flags,
                ..Default::default()
            },
        },
    }
}

fn key(vk: u16, scan: u16, flags: KEYBD_EVENT_FLAGS) -> INPUT {
    INPUT {
        r#type: INPUT_KEYBOARD,
        Anonymous: INPUT_0 {
            ki: KEYBDINPUT {
                wVk: VIRTUAL_KEY(vk),
                wScan: scan,
                dwFlags: flags,
                ..Default::default()
            },
        },
    }
}

/// Keys whose scan code has the E0 prefix: without the flag an arrow is read as the number pad's.
fn extended(vk: u8) -> bool {
    matches!(
        vk,
        0x21..=0x28 // Page Up, Page Down, End, Home, arrows
            | 0x2d | 0x2e // Insert, Delete
            | 0x5b | 0x5c | 0x5d // Windows keys, Menu
            | 0xa3 | 0xa5 // right Ctrl and Alt
    )
}

fn tap(out: &mut Vec<INPUT>, vk: u8) {
    let ext = if extended(vk) {
        KEYEVENTF_EXTENDEDKEY
    } else {
        KEYBD_EVENT_FLAGS(0)
    };
    out.push(key(vk as u16, 0, ext));
    out.push(key(vk as u16, 0, ext | KEYEVENTF_KEYUP));
}

const MODS: [(u8, u8); 4] = [(CTRL, 0xa2), (ALT, 0xa4), (SHIFT, 0xa0), (WIN, 0x5b)];

fn buttons(b: Button) -> (MOUSE_EVENT_FLAGS, MOUSE_EVENT_FLAGS) {
    match b {
        Button::Left => (MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP),
        Button::Right => (MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP),
        Button::Middle => (MOUSEEVENTF_MIDDLEDOWN, MOUSEEVENTF_MIDDLEUP),
    }
}

/// The SendInput records for one batch of phone input.
fn records(events: &[Input]) -> Vec<INPUT> {
    let mut out = Vec::with_capacity(events.len() * 2);
    for e in events {
        match e {
            Input::Ping => {}
            Input::Move { dx, dy } => out.push(mouse(MOUSEEVENTF_MOVE, *dx as i32, *dy as i32, 0)),
            Input::Button { button, down } => {
                let (d, u) = buttons(*button);
                out.push(mouse(if *down { d } else { u }, 0, 0, 0));
            }
            Input::Click { button } => {
                let (d, u) = buttons(*button);
                out.push(mouse(d, 0, 0, 0));
                out.push(mouse(u, 0, 0, 0));
            }
            Input::Scroll { dx, dy } => {
                if *dy != 0 {
                    out.push(mouse(MOUSEEVENTF_WHEEL, 0, 0, *dy as i32));
                }
                if *dx != 0 {
                    out.push(mouse(MOUSEEVENTF_HWHEEL, 0, 0, *dx as i32));
                }
            }
            Input::Key { mods, vk } => {
                let held: Vec<u8> = MODS
                    .iter()
                    .filter(|(bit, _)| mods & bit != 0)
                    .map(|&(_, vk)| vk)
                    .collect();
                for &m in &held {
                    out.push(key(m as u16, 0, KEYBD_EVENT_FLAGS(0)));
                }
                tap(&mut out, *vk);
                for &m in held.iter().rev() {
                    let ext = if m == 0x5b {
                        KEYEVENTF_EXTENDEDKEY
                    } else {
                        KEYBD_EVENT_FLAGS(0)
                    };
                    out.push(key(m as u16, 0, ext | KEYEVENTF_KEYUP));
                }
            }
            Input::Hold { vk, down } => {
                let ext = if extended(*vk) || *vk == 0x5b {
                    KEYEVENTF_EXTENDEDKEY
                } else {
                    KEYBD_EVENT_FLAGS(0)
                };
                let up = if *down {
                    KEYBD_EVENT_FLAGS(0)
                } else {
                    KEYEVENTF_KEYUP
                };
                out.push(key(*vk as u16, 0, ext | up));
            }
            Input::Text { text } => {
                for c in text.encode_utf16() {
                    match c {
                        // Enter and Tab as keys, so they act in every app, not only text boxes.
                        0x0a => tap(&mut out, 0x0d),
                        0x09 => tap(&mut out, 0x09),
                        0x0d => {}
                        _ => {
                            out.push(key(0, c, KEYEVENTF_UNICODE));
                            out.push(key(0, c, KEYEVENTF_UNICODE | KEYEVENTF_KEYUP));
                        }
                    }
                }
            }
        }
    }
    out
}

/// Sends the input; false when Windows refused some of it.
fn hkl_id(h: HKL) -> String {
    format!("{:016x}", h.0 as usize as u64)
}

fn layout_name(h: HKL) -> String {
    use windows::Win32::Globalization::{
        GetLocaleInfoEx, LCIDToLocaleName, LOCALE_ALLOW_NEUTRAL_NAMES, LOCALE_SENGLISHDISPLAYNAME,
    };
    let lang = (h.0 as usize & 0xffff) as u32;
    let mut name = [0u16; 85];
    let n = unsafe { LCIDToLocaleName(lang, Some(&mut name), LOCALE_ALLOW_NEUTRAL_NAMES) };
    if n <= 1 {
        return format!("Layout {lang:04x}");
    }
    let tag = windows::core::PCWSTR(name.as_ptr());
    let mut shown = [0u16; 128];
    let m = unsafe { GetLocaleInfoEx(tag, LOCALE_SENGLISHDISPLAYNAME, Some(&mut shown)) };
    if m <= 1 {
        return String::from_utf16_lossy(&name[..n as usize - 1]);
    }
    String::from_utf16_lossy(&shown[..m as usize - 1])
}

/// The lock keys and keyboard layouts of this session, with the layout of the app in front.
pub fn keyboard() -> crate::proto::KeyboardState {
    use windows::Win32::UI::WindowsAndMessaging::{GetForegroundWindow, GetWindowThreadProcessId};
    let mut list = [HKL::default(); 32];
    let n = unsafe { GetKeyboardLayoutList(Some(&mut list)) }.max(0) as usize;
    let layouts = list[..n.min(32)]
        .iter()
        .map(|&h| crate::proto::KeyboardLayout {
            id: hkl_id(h),
            name: layout_name(h),
        })
        .collect();
    let front = unsafe { GetWindowThreadProcessId(GetForegroundWindow(), None) };
    let layout = (front != 0).then(|| hkl_id(unsafe { GetKeyboardLayout(front) }));
    // The low bit is the toggle; Windows keeps it for the whole session.
    let on = |vk: VIRTUAL_KEY| unsafe { GetKeyState(vk.0 as i32) } & 1 != 0;
    crate::proto::KeyboardState {
        caps: on(VK_CAPITAL),
        num: on(VK_NUMLOCK),
        layout,
        layouts,
    }
}

/// The app in front: its program and window title.
pub fn foreground() -> Option<crate::proto::Foreground> {
    use windows::Win32::UI::WindowsAndMessaging::{
        GetForegroundWindow, GetWindowTextW, GetWindowThreadProcessId,
    };
    let w = unsafe { GetForegroundWindow() };
    if w.0.is_null() {
        return None;
    }
    let mut pid = 0u32;
    unsafe { GetWindowThreadProcessId(w, Some(&mut pid)) };
    let (path, name) = super::audio::program(pid)?;
    let mut buf = [0u16; 512];
    let n = unsafe { GetWindowTextW(w, &mut buf) }.max(0) as usize;
    Some(crate::proto::Foreground {
        exe: path.rsplit('\\').next().unwrap_or(&path).to_string(),
        name,
        title: String::from_utf16_lossy(&buf[..n]),
    })
}

/// Asks the app in front to switch to a layout of this session.
pub fn set_layout(id: &str) -> Result<(), String> {
    use windows::Win32::Foundation::{LPARAM, WPARAM};
    use windows::Win32::UI::WindowsAndMessaging::{
        GetForegroundWindow, PostMessageW, WM_INPUTLANGCHANGEREQUEST,
    };
    let mut list = [HKL::default(); 32];
    let n = unsafe { GetKeyboardLayoutList(Some(&mut list)) }.max(0) as usize;
    let h = list[..n.min(32)]
        .iter()
        .copied()
        .find(|&h| hkl_id(h) == id)
        .ok_or("No such layout")?;
    unsafe {
        PostMessageW(
            Some(GetForegroundWindow()),
            WM_INPUTLANGCHANGEREQUEST,
            WPARAM(0),
            LPARAM(h.0 as isize),
        )
    }
    .map_err(|e| e.to_string())
}

pub fn apply(events: &[Input]) -> bool {
    let r = records(events);
    if r.is_empty() {
        return true;
    }
    let sent = unsafe { SendInput(&r, size_of::<INPUT>() as i32) } as usize;
    if sent != r.len() {
        // A window of an app running as administrator, or the secure desktop, refuses input from a normal one.
        crate::log(&format!("input: Windows took {sent} of {}", r.len()));
    }
    sent == r.len()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn records_for_the_fixture() {
        let events: Vec<Input> =
            serde_json::from_str(include_str!("../../../protocol/fixtures/input-frames.json"))
                .unwrap();
        let r = records(&events);
        // move, down, move, up, right click (2), wheel, Ctrl+C (4), Alt+Tab (4), text: 8 characters as
        // down and up, then Enter as a key; Ctrl held and let go.
        assert_eq!(r.len(), 1 + 1 + 1 + 1 + 2 + 1 + 4 + 4 + 8 * 2 + 2 + 2);
        let ki = |i: usize| unsafe { r[i].Anonymous.ki };
        let mi = |i: usize| unsafe { r[i].Anonymous.mi };
        assert_eq!((mi(0).dx, mi(0).dy), (3, -2));
        assert_eq!(mi(6).mouseData as i32, -240);
        assert_eq!(ki(7).wVk.0, 0xa2);
        assert_eq!(ki(8).wVk.0, 0x43);
        assert_eq!(ki(10).dwFlags, KEYEVENTF_KEYUP);
        assert_eq!(ki(15).wScan, 'П' as u16);
        assert_eq!(ki(15).dwFlags, KEYEVENTF_UNICODE);
        assert_eq!(ki(r.len() - 4).wVk.0, 0x0d);
        assert_eq!(
            (ki(r.len() - 2).wVk.0, ki(r.len() - 2).dwFlags),
            (0xa2, KEYBD_EVENT_FLAGS(0))
        );
        assert_eq!(ki(r.len() - 1).dwFlags, KEYEVENTF_KEYUP);
    }

    /// On a real Windows: the layouts and lock keys of this session.
    /// Run by hand: `cargo test --bin pc-agent win::input -- --ignored --nocapture`.
    #[test]
    #[ignore]
    fn reads_the_keyboard() {
        let k = keyboard();
        println!("{k:?} {:?}", foreground());
        assert!(!k.layouts.is_empty());
    }

    #[test]
    fn arrows_are_extended() {
        let r = records(&[Input::Key { mods: 0, vk: 0x25 }]);
        assert_eq!(unsafe { r[0].Anonymous.ki }.dwFlags, KEYEVENTF_EXTENDEDKEY);
        assert!(!extended(0x0d));
    }
}
