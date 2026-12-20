//! Everything that touches Windows.

pub mod audio;
mod cleanup;
mod clipboard;
mod color;
mod desk_tools;
mod devices;
pub mod display;
pub mod dnssd;
pub mod dpapi;
mod files;
mod game_tools;
mod games;
mod health;
pub mod helper;
pub mod history;
pub mod input;
mod input_tools;
pub mod install;
mod journal;
pub mod launch;
pub mod logon;
mod loopback;
pub mod media;
mod mirror;
pub mod modes;
pub mod monitor;
pub mod net;
mod network_report;
mod ocr;
pub mod pipe;
pub mod power;
mod privacy;
mod processes;
pub mod repairs;
pub mod sensors;
pub mod service;
pub mod session;
pub mod speech;
mod startup;
mod studio;
pub mod tray;
mod updates;
mod wallpaper;
mod window;

use std::path::PathBuf;
use windows::core::PCWSTR;

pub const SERVICE_NAME: &str = "PCAgent";
pub const DISPLAY_NAME: &str = "PC Agent";

pub fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

pub fn pcwstr(w: &[u16]) -> PCWSTR {
    PCWSTR(w.as_ptr())
}

/// `C:\ProgramData\PC Agent`: phones, the timer, the certificate and the log.
pub fn data_dir() -> PathBuf {
    let base = std::env::var_os("ProgramData")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from(r"C:\ProgramData"));
    base.join(DISPLAY_NAME)
}

/// `C:\Program Files\PC Agent`.
pub fn install_dir() -> PathBuf {
    let base = std::env::var_os("ProgramFiles")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from(r"C:\Program Files"));
    base.join(DISPLAY_NAME)
}

pub fn now_unix() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

/// A string from a program's version resource ("FileDescription", "ProductName"), in its first language.
pub fn version_string(path: &str, name: &str) -> Option<String> {
    use windows::Win32::Storage::FileSystem::{
        GetFileVersionInfoSizeW, GetFileVersionInfoW, VerQueryValueW,
    };
    let w = wide(path);
    unsafe {
        let size = GetFileVersionInfoSizeW(pcwstr(&w), None);
        if size == 0 {
            return None;
        }
        let mut data = vec![0u8; size as usize];
        GetFileVersionInfoW(pcwstr(&w), None, size, data.as_mut_ptr() as _).ok()?;
        let mut p = std::ptr::null_mut();
        let mut len = 0u32;
        let q = wide("\\VarFileInfo\\Translation");
        if !VerQueryValueW(data.as_ptr() as _, pcwstr(&q), &mut p, &mut len).as_bool() || len < 4 {
            return None;
        }
        let pair = std::slice::from_raw_parts(p as *const u16, 2);
        let q = wide(&format!(
            "\\StringFileInfo\\{:04x}{:04x}\\{name}",
            pair[0], pair[1]
        ));
        if !VerQueryValueW(data.as_ptr() as _, pcwstr(&q), &mut p, &mut len).as_bool() || len == 0 {
            return None;
        }
        let s = std::slice::from_raw_parts(p as *const u16, len as usize);
        let s = String::from_utf16_lossy(&s[..s.iter().position(|&c| c == 0).unwrap_or(s.len())]);
        Some(s)
    }
}

pub fn computer_name() -> String {
    std::env::var("COMPUTERNAME").unwrap_or_else(|_| "PC".into())
}
