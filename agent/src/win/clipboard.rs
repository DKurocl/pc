//! One explicit clipboard operation in the user's session. Reading a selection uses the
//! focused UI Automation text provider, leaving existing clipboard formats and contents intact.
use crate::clipboard::{Command, LIMIT, valid};
use serde_json::{Value, json};
use std::ptr;
use windows::Win32::{
    Foundation::{GlobalFree, HANDLE, HGLOBAL, HWND},
    System::{
        Com::{
            CLSCTX_INPROC_SERVER, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx,
            CoUninitialize,
        },
        DataExchange::{
            CloseClipboard, EmptyClipboard, GetClipboardData, OpenClipboard, SetClipboardData,
        },
        Memory::{GMEM_MOVEABLE, GlobalAlloc, GlobalLock, GlobalSize, GlobalUnlock},
    },
    UI::Accessibility::{
        CUIAutomation8, IUIAutomation, IUIAutomationTextPattern, UIA_TextPatternId,
    },
};

const UNICODE: u32 = 13;
const TOO_LONG: &str = "Use text up to 8192 characters";
const NO_TEXT: &str = "The PC clipboard has no plain text";
const NO_SELECTION: &str = "Select text in a supported app on the PC";
const WRITE_FAILED: &str = "Windows could not set the clipboard";

struct Open;
impl Open {
    fn new(hwnd: HWND) -> Result<Self, String> {
        unsafe { OpenClipboard(Some(hwnd)) }.map_err(|_| "The clipboard is busy. Try again.")?;
        Ok(Self)
    }
}

impl Drop for Open {
    fn drop(&mut self) {
        unsafe {
            let _ = CloseClipboard();
        }
    }
}

fn decode(units: &[u16]) -> Result<String, String> {
    let len = units.iter().position(|&c| c == 0).ok_or(TOO_LONG)?;
    if len == 0 {
        return Err(NO_TEXT.into());
    }
    if len > LIMIT {
        return Err(TOO_LONG.into());
    }
    String::from_utf16(&units[..len]).map_err(|_| "The PC clipboard text is invalid".to_owned())
}

fn read(hwnd: HWND) -> Result<String, String> {
    let _open = Open::new(hwnd)?;
    unsafe {
        let h = HGLOBAL(GetClipboardData(UNICODE).map_err(|_| NO_TEXT)?.0);
        let count = (GlobalSize(h) / 2).min(LIMIT + 1);
        if count == 0 {
            return Err(NO_TEXT.into());
        }
        let p = GlobalLock(h).cast::<u16>();
        if p.is_null() {
            return Err(NO_TEXT.into());
        }
        let text = decode(std::slice::from_raw_parts(p, count));
        let _ = GlobalUnlock(h);
        text
    }
}

fn write(hwnd: HWND, text: &str) -> Result<(), String> {
    if !valid(text) {
        return Err(TOO_LONG.into());
    }
    let units: Vec<u16> = text.encode_utf16().chain([0]).collect();
    let _open = Open::new(hwnd)?;
    unsafe {
        let h = GlobalAlloc(GMEM_MOVEABLE, units.len() * 2).map_err(|_| WRITE_FAILED)?;
        let p = GlobalLock(h).cast::<u16>();
        if !p.is_null() {
            ptr::copy_nonoverlapping(units.as_ptr(), p, units.len());
            let _ = GlobalUnlock(h);
            if EmptyClipboard().is_ok() && SetClipboardData(UNICODE, Some(HANDLE(h.0))).is_ok() {
                // Windows owns the allocated memory after SetClipboardData succeeds.
                return Ok(());
            }
        }
        let _ = GlobalFree(Some(h));
        Err(WRITE_FAILED.into())
    }
}

fn selection() -> Result<String, String> {
    unsafe { CoInitializeEx(None, COINIT_MULTITHREADED).ok() }.map_err(|_| NO_SELECTION)?;
    let result = (|| -> Result<String, String> {
        unsafe {
            let api: IUIAutomation = CoCreateInstance(&CUIAutomation8, None, CLSCTX_INPROC_SERVER)
                .map_err(|_| NO_SELECTION)?;
            let focus = api.GetFocusedElement().map_err(|_| NO_SELECTION)?;
            if focus
                .CurrentIsPassword()
                .map_err(|_| NO_SELECTION)?
                .as_bool()
            {
                return Err("Password fields cannot be read".into());
            }
            let pattern: IUIAutomationTextPattern = focus
                .GetCurrentPatternAs(UIA_TextPatternId)
                .map_err(|_| NO_SELECTION)?;
            let ranges = pattern.GetSelection().map_err(|_| NO_SELECTION)?;
            let n = ranges.Length().map_err(|_| NO_SELECTION)?;
            if !(1..=128).contains(&n) {
                return Err(NO_SELECTION.into());
            }
            let mut text = String::new();
            for i in 0..n {
                let range = ranges.GetElement(i).map_err(|_| NO_SELECTION)?;
                let value = range.GetText(LIMIT as i32 + 1).map_err(|_| NO_SELECTION)?;
                if value.is_empty() {
                    continue;
                }
                if !text.is_empty() {
                    text.push('\n');
                }
                text.push_str(&String::from_utf16(&value).map_err(|_| NO_SELECTION)?);
                if !valid(&text) {
                    return Err(TOO_LONG.into());
                }
            }
            if text.is_empty() {
                return Err(NO_SELECTION.into());
            }
            Ok(text)
        }
    })();
    unsafe { CoUninitialize() };
    result
}

pub fn request(args: Value, hwnd: HWND) -> Result<Value, String> {
    super::mirror::available()?;
    let text = match serde_json::from_value(args).map_err(|_| "Invalid clipboard action")? {
        Command::Read {} => read(hwnd)?,
        Command::Selection {} => selection()?,
        Command::Write { text } => {
            write(hwnd, &text)?;
            return Ok(Value::Null);
        }
    };
    super::mirror::available()?;
    Ok(json!({"text":text}))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn handles_utf16_and_never_reads_past_the_terminator() {
        let words: Vec<u16> = "Text 🚀\0unused".encode_utf16().collect();
        assert_eq!(decode(&words).unwrap(), "Text 🚀");
        assert!(decode(&[0]).is_err());
        assert!(decode(&[0xd800, 0]).is_err());
        assert!(decode(&[65; LIMIT + 1]).is_err());
        assert!(decode(&[65, 66]).is_err());
    }
}
