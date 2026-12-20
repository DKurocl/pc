//! Windows' side of signing in from the phone (SPEC.md 1.13): the sealed password and the pipe to the sign-in tile.

use crate::agent::Agent;
use crate::logon::VaultError;
use crate::proto::LogonScreen;
use pc_logon::wire::{self, Said, Screen, Stored};
use std::fs::File;
use std::io::{Read, Write};
use std::os::windows::io::{AsRawHandle, FromRawHandle};
use std::sync::Arc;
use std::sync::mpsc::RecvTimeoutError;
use std::time::Duration;
use windows::Win32::Foundation::{
    CloseHandle, ERROR_LOGON_FAILURE, ERROR_PIPE_CONNECTED, HANDLE, HLOCAL, INVALID_HANDLE_VALUE,
    LocalFree,
};
use windows::Win32::Security::Authorization::{
    ConvertStringSecurityDescriptorToSecurityDescriptorW, SDDL_REVISION_1,
};
use windows::Win32::Security::{
    LOGON32_LOGON_NETWORK, LOGON32_PROVIDER_DEFAULT, LogonUserW, PSECURITY_DESCRIPTOR,
    SECURITY_ATTRIBUTES,
};
use windows::Win32::Storage::FileSystem::PIPE_ACCESS_DUPLEX;
use windows::Win32::System::Pipes::{
    ConnectNamedPipe, CreateNamedPipeW, PIPE_READMODE_BYTE, PIPE_REJECT_REMOTE_CLIENTS,
    PIPE_TYPE_BYTE, PIPE_UNLIMITED_INSTANCES, PIPE_WAIT, PeekNamedPipe,
};

/// SYSTEM only: LogonUI, where the tile runs, is SYSTEM; no user's program can reach the pipe.
const SDDL: &str = "D:P(A;;GA;;;SY)";

fn path() -> std::path::PathBuf {
    super::data_dir().join(wire::FILE)
}

/// The account that last signed in on this PC, as (domain, user). A local account's domain is the PC's name.
fn last_account() -> Option<(String, String)> {
    let v = super::sensors::reg_string(
        r"SOFTWARE\Microsoft\Windows\CurrentVersion\Authentication\LogonUI",
        "LastLoggedOnSAMUser",
    );
    let (domain, user) = v.split_once('\\')?;
    if user.is_empty() {
        return None;
    }
    let domain = if domain == "." || domain.is_empty() {
        super::computer_name()
    } else {
        domain.to_string()
    };
    Some((domain, user.to_string()))
}

fn check(domain: &str, user: &str, password: &str) -> Result<(), VaultError> {
    let (d, u, p) = (
        super::wide(domain),
        super::wide(user),
        super::wide(password),
    );
    let mut token = HANDLE::default();
    let r = unsafe {
        LogonUserW(
            super::pcwstr(&u),
            super::pcwstr(&d),
            super::pcwstr(&p),
            LOGON32_LOGON_NETWORK,
            LOGON32_PROVIDER_DEFAULT,
            &mut token,
        )
    };
    match r {
        Ok(()) => {
            unsafe {
                let _ = CloseHandle(token);
            }
            Ok(())
        }
        Err(e) if e.code() == ERROR_LOGON_FAILURE.to_hresult() => Err(VaultError::WrongPassword),
        Err(e) => Err(VaultError::Failed(format!("Windows: {e}"))),
    }
}

pub fn store(password: &str) -> Result<String, VaultError> {
    let (domain, user) = last_account().ok_or(VaultError::NoAccount)?;
    check(&domain, &user, password)?;
    let stored = Stored {
        domain,
        user: user.clone(),
        password: password.into(),
    };
    let mut plain = serde_json::to_vec(&stored).map_err(|e| VaultError::Failed(e.to_string()))?;
    let sealed = super::dpapi::seal(&plain);
    plain.iter_mut().for_each(|b| *b = 0);
    std::fs::write(path(), sealed.map_err(VaultError::Failed)?)
        .map_err(|e| VaultError::Failed(e.to_string()))?;
    crate::log(&format!("stored the Windows password of {user}"));
    Ok(user)
}

pub fn clear() {
    if std::fs::remove_file(path()).is_ok() {
        crate::log("forgot the Windows password");
    }
}

pub fn account() -> Option<String> {
    let sealed = std::fs::read(path()).ok()?;
    let plain = super::dpapi::unseal(&sealed).ok()?;
    let mut stored: Stored = serde_json::from_slice(&plain).ok()?;
    stored.password.clear();
    Some(stored.user)
}

fn create() -> Result<HANDLE, String> {
    let sddl = super::wide(SDDL);
    let mut sd = PSECURITY_DESCRIPTOR::default();
    unsafe {
        ConvertStringSecurityDescriptorToSecurityDescriptorW(
            super::pcwstr(&sddl),
            SDDL_REVISION_1,
            &mut sd,
            None,
        )
    }
    .map_err(|e| e.to_string())?;
    let sa = SECURITY_ATTRIBUTES {
        nLength: size_of::<SECURITY_ATTRIBUTES>() as u32,
        lpSecurityDescriptor: sd.0,
        bInheritHandle: false.into(),
    };
    let n = super::wide(wire::PIPE);
    let h = unsafe {
        CreateNamedPipeW(
            super::pcwstr(&n),
            PIPE_ACCESS_DUPLEX,
            PIPE_TYPE_BYTE | PIPE_READMODE_BYTE | PIPE_WAIT | PIPE_REJECT_REMOTE_CLIENTS,
            PIPE_UNLIMITED_INSTANCES,
            4096,
            4096,
            0,
            Some(&sa),
        )
    };
    unsafe {
        let _ = LocalFree(Some(HLOCAL(sd.0)));
    }
    if h == INVALID_HANDLE_VALUE {
        return Err(format!(
            "CreateNamedPipe: {}",
            windows::core::Error::from_thread()
        ));
    }
    Ok(h)
}

fn read_line(f: &mut File) -> Option<String> {
    let mut line = Vec::new();
    let mut b = [0u8; 1];
    loop {
        f.read_exact(&mut b).ok()?;
        if b[0] == b'\n' {
            return String::from_utf8(line).ok();
        }
        line.push(b[0]);
        if line.len() > 256 {
            return None;
        }
    }
}

fn alive(f: &File) -> bool {
    let mut n = 0;
    unsafe {
        PeekNamedPipe(
            HANDLE(f.as_raw_handle() as _),
            None,
            0,
            None,
            Some(&mut n),
            None,
        )
    }
    .is_ok()
}

/// One sign-in tile: registers its screen, passes the phone's go and brings back Windows' answer.
fn tile(agent: &Agent, mut f: File) {
    let screen = match read_line(&mut f).as_deref().and_then(Said::parse) {
        Some(Said::Showing(Screen::SignIn)) => LogonScreen::SignIn,
        Some(Said::Showing(Screen::Locked)) => LogonScreen::Locked,
        _ => return,
    };
    let (id, go) = agent.logon_shown(screen);
    loop {
        match go.recv_timeout(Duration::from_millis(500)) {
            Ok(()) => {
                if f.write_all(format!("{}\n", wire::GO).as_bytes()).is_err() {
                    break;
                }
                match read_line(&mut f).as_deref().and_then(Said::parse) {
                    Some(Said::Result(status)) => agent.logon_answer(id, status),
                    _ => break,
                }
            }
            Err(RecvTimeoutError::Timeout) if alive(&f) => {}
            Err(_) => break,
        }
    }
    agent.logon_gone(id);
}

/// Serves the pipe for as long as the service runs.
pub fn serve(agent: Arc<Agent>) {
    loop {
        let h = match create() {
            Ok(h) => h,
            Err(e) => {
                crate::log(&format!("sign-in pipe: {e}"));
                std::thread::sleep(Duration::from_secs(5));
                continue;
            }
        };
        let connected = match unsafe { ConnectNamedPipe(h, None) } {
            Ok(()) => true,
            Err(e) => e.code() == ERROR_PIPE_CONNECTED.to_hresult(),
        };
        let f = unsafe { File::from_raw_handle(h.0 as _) };
        if !connected {
            continue;
        }
        let a = agent.clone();
        std::thread::spawn(move || tile(&a, f));
    }
}
