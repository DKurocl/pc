//! Everything that touches Windows.

pub mod audio;
pub mod display;
pub mod dnssd;
pub mod dpapi;
pub mod helper;
pub mod input;
pub mod install;
pub mod media;
pub mod net;
pub mod pipe;
pub mod power;
pub mod service;
pub mod session;
pub mod tray;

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

pub fn computer_name() -> String {
    std::env::var("COMPUTERNAME").unwrap_or_else(|_| "PC".into())
}
