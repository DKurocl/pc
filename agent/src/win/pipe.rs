//! Two one-way named pipes between the service and the tray helper (a synchronous pipe handle cannot read and
//! write at once from two threads). Only SYSTEM and the signed-in user can open them, never from the network;
//! the helper checks that the other end is the PC Agent service before trusting it.

use std::fs::File;
use std::os::windows::io::FromRawHandle;
use windows::Win32::Foundation::{
    ERROR_PIPE_CONNECTED, HANDLE, HLOCAL, INVALID_HANDLE_VALUE, LocalFree,
};
use windows::Win32::Security::Authorization::{
    ConvertStringSecurityDescriptorToSecurityDescriptorW, SDDL_REVISION_1,
};
use windows::Win32::Security::{PSECURITY_DESCRIPTOR, SECURITY_ATTRIBUTES};
use windows::Win32::Storage::FileSystem::{
    CreateFileW, FILE_FLAG_FIRST_PIPE_INSTANCE, FILE_FLAGS_AND_ATTRIBUTES, FILE_GENERIC_READ,
    FILE_GENERIC_WRITE, FILE_SHARE_NONE, OPEN_EXISTING, PIPE_ACCESS_INBOUND, PIPE_ACCESS_OUTBOUND,
};
use windows::Win32::System::Pipes::{
    ConnectNamedPipe, CreateNamedPipeW, GetNamedPipeServerProcessId, PIPE_READMODE_BYTE,
    PIPE_REJECT_REMOTE_CLIENTS, PIPE_TYPE_BYTE, PIPE_WAIT,
};
use windows::Win32::System::Services::{
    CloseServiceHandle, OpenSCManagerW, OpenServiceW, QueryServiceStatusEx, SC_MANAGER_CONNECT,
    SC_STATUS_PROCESS_INFO, SERVICE_QUERY_STATUS, SERVICE_STATUS_PROCESS,
};

/// Service to helper.
pub const DOWN: &str = r"\\.\pipe\pc-agent-down";
/// Helper to service.
pub const UP: &str = r"\\.\pipe\pc-agent-up";

/// SYSTEM full access; interactive users read and write; nobody from the network.
const SDDL: &str = "D:P(A;;GA;;;SY)(A;;GRGW;;;IU)";

pub struct ServerPipes {
    down: HANDLE,
    up: HANDLE,
}

unsafe impl Send for ServerPipes {}

fn create(name: &str, access: FILE_FLAGS_AND_ATTRIBUTES) -> Result<HANDLE, String> {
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
    let n = super::wide(name);
    let h = unsafe {
        CreateNamedPipeW(
            super::pcwstr(&n),
            access | FILE_FLAG_FIRST_PIPE_INSTANCE,
            PIPE_TYPE_BYTE | PIPE_READMODE_BYTE | PIPE_WAIT | PIPE_REJECT_REMOTE_CLIENTS,
            1,
            64 * 1024,
            64 * 1024,
            0,
            Some(&sa),
        )
    };
    unsafe {
        let _ = LocalFree(Some(HLOCAL(sd.0)));
    }
    if h == INVALID_HANDLE_VALUE {
        return Err(format!(
            "CreateNamedPipe {name}: {}",
            windows::core::Error::from_thread()
        ));
    }
    Ok(h)
}

fn accept(h: HANDLE) -> Result<(), String> {
    match unsafe { ConnectNamedPipe(h, None) } {
        Ok(()) => Ok(()),
        Err(e) if e.code() == ERROR_PIPE_CONNECTED.to_hresult() => Ok(()),
        Err(e) => Err(e.to_string()),
    }
}

impl ServerPipes {
    /// Creates both pipes (fails if another process already owns the names).
    pub fn create() -> Result<ServerPipes, String> {
        Ok(ServerPipes {
            down: create(DOWN, PIPE_ACCESS_OUTBOUND)?,
            up: create(UP, PIPE_ACCESS_INBOUND)?,
        })
    }

    /// Waits for a helper; returns (writer to the helper, reader from it). The pipes then belong to the caller.
    pub fn accept(self) -> Result<(File, File), String> {
        accept(self.down)?;
        accept(self.up)?;
        let ServerPipes { down, up } = self;
        Ok(unsafe {
            (
                File::from_raw_handle(down.0 as _),
                File::from_raw_handle(up.0 as _),
            )
        })
    }
}

fn service_pid() -> Option<u32> {
    unsafe {
        let scm = OpenSCManagerW(None, None, SC_MANAGER_CONNECT).ok()?;
        let name = super::wide(super::SERVICE_NAME);
        let svc = OpenServiceW(scm, super::pcwstr(&name), SERVICE_QUERY_STATUS);
        let pid = svc.ok().and_then(|svc| {
            let mut status = SERVICE_STATUS_PROCESS::default();
            let mut needed = 0;
            let buf = std::slice::from_raw_parts_mut(
                &mut status as *mut _ as *mut u8,
                size_of::<SERVICE_STATUS_PROCESS>(),
            );
            let r = QueryServiceStatusEx(svc, SC_STATUS_PROCESS_INFO, Some(buf), &mut needed);
            let _ = CloseServiceHandle(svc);
            r.ok().map(|_| status.dwProcessId)
        });
        let _ = CloseServiceHandle(scm);
        pid.filter(|&p| p != 0)
    }
}

fn open(name: &str, access: u32) -> Result<File, String> {
    let n = super::wide(name);
    let h = unsafe {
        CreateFileW(
            super::pcwstr(&n),
            access,
            FILE_SHARE_NONE,
            None,
            OPEN_EXISTING,
            FILE_FLAGS_AND_ATTRIBUTES(0),
            None,
        )
    }
    .map_err(|e| format!("{name}: {e}"))?;
    // With PC_AGENT_DEV set (a console run of the agent, not the service) any owner of the pipes is accepted.
    if std::env::var_os("PC_AGENT_DEV").is_none() {
        let mut server = 0;
        let ok = unsafe { GetNamedPipeServerProcessId(h, &mut server) }.is_ok();
        if !ok || Some(server) != service_pid() {
            unsafe {
                let _ = windows::Win32::Foundation::CloseHandle(h);
            }
            return Err("the pipe is not owned by the PC Agent service".into());
        }
    }
    Ok(unsafe { File::from_raw_handle(h.0 as _) })
}

/// The helper's side: (reader from the service, writer to the service).
pub fn connect() -> Result<(File, File), String> {
    let down = open(DOWN, FILE_GENERIC_READ.0)?;
    let up = open(UP, FILE_GENERIC_WRITE.0)?;
    Ok((down, up))
}
