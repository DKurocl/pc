//! The credential provider LogonUI loads. It offers no tile until the service says "go"; then one tile that LogonUI
//! signs in with at once (auto logon with the default), and it tells the service what Windows answered.

use crate::wire::{self, Said, Screen, Stored};
use std::ffi::c_void;
use std::fs::File;
use std::io::{Read, Write};
use std::os::windows::io::{AsRawHandle, FromRawHandle};
use std::sync::atomic::{AtomicBool, AtomicIsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use windows::Win32::Foundation::{
    CLASS_E_CLASSNOTAVAILABLE, CLASS_E_NOAGGREGATION, CloseHandle, E_INVALIDARG, E_NOTIMPL, HANDLE,
    NTSTATUS, S_FALSE, S_OK,
};
use windows::Win32::Graphics::Gdi::HBITMAP;
use windows::Win32::Security::Authentication::Identity::{
    LSA_STRING, LsaConnectUntrusted, LsaDeregisterLogonProcess, LsaLookupAuthenticationPackage,
};
use windows::Win32::Storage::FileSystem::{
    CreateFileW, FILE_FLAGS_AND_ATTRIBUTES, FILE_GENERIC_READ, FILE_GENERIC_WRITE, FILE_SHARE_NONE,
    OPEN_EXISTING,
};
use windows::Win32::System::Com::{CoTaskMemAlloc, IClassFactory, IClassFactory_Impl};
use windows::Win32::System::Pipes::{GetNamedPipeServerProcessId, PeekNamedPipe};
use windows::Win32::System::Services::{
    CloseServiceHandle, OpenSCManagerW, OpenServiceW, QueryServiceStatusEx, SC_MANAGER_CONNECT,
    SC_STATUS_PROCESS_INFO, SERVICE_QUERY_STATUS, SERVICE_STATUS_PROCESS,
};
use windows::Win32::UI::Shell::{
    CPFIS_NONE, CPFS_DISPLAY_IN_BOTH, CPFT_LARGE_TEXT, CPGSR_NO_CREDENTIAL_NOT_FINISHED,
    CPGSR_RETURN_CREDENTIAL_FINISHED, CPSI_ERROR, CPUS_LOGON, CPUS_UNLOCK_WORKSTATION,
    CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION, CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR,
    CREDENTIAL_PROVIDER_FIELD_INTERACTIVE_STATE, CREDENTIAL_PROVIDER_FIELD_STATE,
    CREDENTIAL_PROVIDER_GET_SERIALIZATION_RESPONSE, CREDENTIAL_PROVIDER_NO_DEFAULT,
    CREDENTIAL_PROVIDER_STATUS_ICON, CREDENTIAL_PROVIDER_USAGE_SCENARIO, ICredentialProvider,
    ICredentialProvider_Impl, ICredentialProviderCredential, ICredentialProviderCredential_Impl,
    ICredentialProviderCredentialEvents, ICredentialProviderEvents,
};
use windows::core::{BOOL, GUID, HRESULT, Interface, PCWSTR, PWSTR, Ref, Result, implement};

const CLSID: GUID = GUID::from_u128(wire::CLSID);
const TITLE: &str = "Signing in from your phone";

/// Objects and threads alive: Windows may unload the DLL only at zero.
static LIVE: AtomicIsize = AtomicIsize::new(0);

struct Live;
impl Live {
    fn new() -> Live {
        LIVE.fetch_add(1, Ordering::SeqCst);
        Live
    }
}
impl Drop for Live {
    fn drop(&mut self) {
        LIVE.fetch_sub(1, Ordering::SeqCst);
    }
}

/// # Safety
/// Called by COM with valid pointers.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn DllGetClassObject(
    clsid: *const GUID,
    iid: *const GUID,
    out: *mut *mut c_void,
) -> HRESULT {
    if out.is_null() || clsid.is_null() || iid.is_null() {
        return E_INVALIDARG;
    }
    unsafe {
        *out = std::ptr::null_mut();
        if *clsid != CLSID {
            return CLASS_E_CLASSNOTAVAILABLE;
        }
        let factory: IClassFactory = Factory(Live::new()).into();
        factory.query(iid, out)
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn DllCanUnloadNow() -> HRESULT {
    if LIVE.load(Ordering::SeqCst) == 0 {
        S_OK
    } else {
        S_FALSE
    }
}

#[implement(IClassFactory)]
struct Factory(Live);

impl IClassFactory_Impl for Factory_Impl {
    fn CreateInstance(
        &self,
        outer: Ref<windows::core::IUnknown>,
        iid: *const GUID,
        out: *mut *mut c_void,
    ) -> Result<()> {
        if out.is_null() {
            return Err(E_INVALIDARG.into());
        }
        unsafe { *out = std::ptr::null_mut() };
        if !outer.is_null() {
            return Err(CLASS_E_NOAGGREGATION.into());
        }
        let p: ICredentialProvider = Provider::new().into();
        unsafe { p.query(iid, out).ok() }
    }

    fn LockServer(&self, _: BOOL) -> Result<()> {
        Ok(())
    }
}

/// LogonUI's callback, kept to say "the tiles changed" from the pipe thread.
struct Events(ICredentialProviderEvents, usize);
// SAFETY: LogonUI documents CredentialsChanged as callable from a thread of the provider's own.
unsafe impl Send for Events {}

#[derive(Default)]
struct Shared {
    screen: Mutex<Option<Screen>>,
    events: Mutex<Option<Events>>,
    /// The service said "go" and no answer from Windows came yet.
    go: AtomicBool,
    stop: AtomicBool,
    pipe: Mutex<Option<File>>,
}

impl Shared {
    fn tell(&self, said: Said) {
        if let Some(p) = self.pipe.lock().unwrap_or_else(|e| e.into_inner()).as_mut() {
            let _ = p.write_all(said.line().as_bytes());
        }
    }

    fn changed(&self) {
        let events = self
            .events
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
            .map(|e| (e.0.clone(), e.1));
        if let Some((events, context)) = events {
            unsafe {
                let _ = events.CredentialsChanged(context);
            }
        }
    }
}

#[implement(ICredentialProvider)]
struct Provider {
    shared: Arc<Shared>,
    _live: Live,
}

impl Provider {
    fn new() -> Provider {
        Provider {
            shared: Arc::default(),
            _live: Live::new(),
        }
    }
}

fn co_string(s: &str) -> Result<PWSTR> {
    let w: Vec<u16> = s.encode_utf16().chain([0]).collect();
    unsafe {
        let p = CoTaskMemAlloc(w.len() * 2) as *mut u16;
        if p.is_null() {
            return Err(windows::Win32::Foundation::E_OUTOFMEMORY.into());
        }
        std::ptr::copy_nonoverlapping(w.as_ptr(), p, w.len());
        Ok(PWSTR(p))
    }
}

impl ICredentialProvider_Impl for Provider_Impl {
    fn SetUsageScenario(&self, cpus: CREDENTIAL_PROVIDER_USAGE_SCENARIO, _: u32) -> Result<()> {
        let screen = match cpus {
            CPUS_LOGON => Screen::SignIn,
            CPUS_UNLOCK_WORKSTATION => Screen::Locked,
            _ => return Err(E_NOTIMPL.into()),
        };
        *self.shared.screen.lock().unwrap_or_else(|e| e.into_inner()) = Some(screen);
        Ok(())
    }

    fn SetSerialization(
        &self,
        _: *const CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION,
    ) -> Result<()> {
        Err(E_NOTIMPL.into())
    }

    fn Advise(&self, events: Ref<ICredentialProviderEvents>, context: usize) -> Result<()> {
        let events = events.ok()?.clone();
        *self.shared.events.lock().unwrap_or_else(|e| e.into_inner()) =
            Some(Events(events, context));
        let screen = *self.shared.screen.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(screen) = screen {
            self.shared.stop.store(false, Ordering::SeqCst);
            let shared = self.shared.clone();
            let live = Live::new();
            std::thread::spawn(move || {
                listen(&shared, screen);
                drop(live);
            });
        }
        Ok(())
    }

    fn UnAdvise(&self) -> Result<()> {
        self.shared.stop.store(true, Ordering::SeqCst);
        *self.shared.events.lock().unwrap_or_else(|e| e.into_inner()) = None;
        Ok(())
    }

    fn GetFieldDescriptorCount(&self) -> Result<u32> {
        Ok(1)
    }

    fn GetFieldDescriptorAt(
        &self,
        index: u32,
    ) -> Result<*mut CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR> {
        if index != 0 {
            return Err(E_INVALIDARG.into());
        }
        unsafe {
            let d = CoTaskMemAlloc(size_of::<CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR>())
                as *mut CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR;
            if d.is_null() {
                return Err(windows::Win32::Foundation::E_OUTOFMEMORY.into());
            }
            d.write(CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR {
                dwFieldID: 0,
                cpft: CPFT_LARGE_TEXT,
                pszLabel: co_string("PC")?,
                guidFieldType: GUID::zeroed(),
            });
            Ok(d)
        }
    }

    fn GetCredentialCount(
        &self,
        count: *mut u32,
        default: *mut u32,
        auto: *mut BOOL,
    ) -> Result<()> {
        let go = self.shared.go.load(Ordering::SeqCst);
        unsafe {
            *count = go as u32;
            *default = if go {
                0
            } else {
                CREDENTIAL_PROVIDER_NO_DEFAULT
            };
            *auto = go.into();
        }
        Ok(())
    }

    fn GetCredentialAt(&self, index: u32) -> Result<ICredentialProviderCredential> {
        if index != 0 || !self.shared.go.load(Ordering::SeqCst) {
            return Err(E_INVALIDARG.into());
        }
        Ok(Credential {
            shared: self.shared.clone(),
            _live: Live::new(),
        }
        .into())
    }
}

/// The PID of the PC Agent service, the only process the tile takes orders from.
fn service_pid() -> Option<u32> {
    let name: Vec<u16> = "PCAgent".encode_utf16().chain([0]).collect();
    unsafe {
        let scm = OpenSCManagerW(None, None, SC_MANAGER_CONNECT).ok()?;
        let svc = OpenServiceW(scm, PCWSTR(name.as_ptr()), SERVICE_QUERY_STATUS);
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

fn open_pipe() -> Option<File> {
    let name: Vec<u16> = wire::PIPE.encode_utf16().chain([0]).collect();
    let h = unsafe {
        CreateFileW(
            PCWSTR(name.as_ptr()),
            FILE_GENERIC_READ.0 | FILE_GENERIC_WRITE.0,
            FILE_SHARE_NONE,
            None,
            OPEN_EXISTING,
            FILE_FLAGS_AND_ATTRIBUTES(0),
            None,
        )
    }
    .ok()?;
    let mut server = 0;
    let ok = unsafe { GetNamedPipeServerProcessId(h, &mut server) }.is_ok();
    if !ok || Some(server) != service_pid() {
        unsafe {
            let _ = CloseHandle(h);
        }
        return None;
    }
    Some(unsafe { File::from_raw_handle(h.0 as _) })
}

/// Bytes waiting on the pipe, or `None` once the service is gone.
fn waiting(f: &File) -> Option<u32> {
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
    .ok()
    .map(|_| n)
}

/// Keeps a connection to the service while the tile is shown; turns "go" into an auto logon.
fn listen(shared: &Shared, screen: Screen) {
    while !shared.stop.load(Ordering::SeqCst) {
        let Some(mut pipe) = open_pipe() else {
            std::thread::sleep(Duration::from_secs(1));
            continue;
        };
        let Ok(writer) = pipe.try_clone() else {
            continue;
        };
        *shared.pipe.lock().unwrap_or_else(|e| e.into_inner()) = Some(writer);
        shared.tell(Said::Showing(screen));
        let mut line = Vec::new();
        while !shared.stop.load(Ordering::SeqCst) {
            match waiting(&pipe) {
                None => break,
                Some(0) => std::thread::sleep(Duration::from_millis(200)),
                Some(_) => {
                    let mut b = [0u8; 1];
                    if pipe.read_exact(&mut b).is_err() {
                        break;
                    }
                    if b[0] != b'\n' {
                        line.push(b[0]);
                        continue;
                    }
                    if line == wire::GO.as_bytes() {
                        shared.go.store(true, Ordering::SeqCst);
                        shared.changed();
                    }
                    line.clear();
                }
            }
        }
        *shared.pipe.lock().unwrap_or_else(|e| e.into_inner()) = None;
    }
}

#[implement(ICredentialProviderCredential)]
struct Credential {
    shared: Arc<Shared>,
    _live: Live,
}

/// The data folder's sealed password, as the service stored it.
fn stored() -> std::result::Result<Stored, String> {
    let base = std::env::var_os("ProgramData").unwrap_or_else(|| r"C:\ProgramData".into());
    let path = std::path::Path::new(&base)
        .join("PC Agent")
        .join(wire::FILE);
    let sealed = std::fs::read(&path).map_err(|e| format!("{}: {e}", path.display()))?;
    let plain = crate::dpapi::unseal(&sealed)?;
    serde_json::from_slice(&plain).map_err(|e| e.to_string())
}

/// LogonUI's number for the Negotiate package.
fn negotiate() -> std::result::Result<u32, String> {
    unsafe {
        let mut lsa = HANDLE::default();
        let s = LsaConnectUntrusted(&mut lsa);
        if s.is_err() {
            return Err(format!("LsaConnectUntrusted {:#x}", s.0));
        }
        let mut name = *b"Negotiate";
        let lsa_name = LSA_STRING {
            Length: name.len() as u16,
            MaximumLength: name.len() as u16,
            Buffer: windows::core::PSTR(name.as_mut_ptr()),
        };
        let mut package = 0;
        let s: NTSTATUS = LsaLookupAuthenticationPackage(lsa, &lsa_name, &mut package);
        let _ = LsaDeregisterLogonProcess(lsa);
        if s.is_err() {
            return Err(format!("LsaLookupAuthenticationPackage {:#x}", s.0));
        }
        Ok(package)
    }
}

impl Credential_Impl {
    fn serialize(
        &self,
        out: *mut CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION,
    ) -> std::result::Result<(), String> {
        let unlock =
            *self.shared.screen.lock().unwrap_or_else(|e| e.into_inner()) == Some(Screen::Locked);
        let mut stored = stored()?;
        let mut packed = wire::pack(&stored, unlock);
        stored.password.clear();
        let package = negotiate()?;
        unsafe {
            let buf = CoTaskMemAlloc(packed.len()) as *mut u8;
            if buf.is_null() {
                return Err("out of memory".into());
            }
            std::ptr::copy_nonoverlapping(packed.as_ptr(), buf, packed.len());
            packed.iter_mut().for_each(|b| *b = 0);
            out.write(CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION {
                ulAuthenticationPackage: package,
                clsidCredentialProvider: CLSID,
                cbSerialization: packed.len() as u32,
                rgbSerialization: buf,
            });
        }
        Ok(())
    }

    fn done(&self, status: i32) {
        self.shared.go.store(false, Ordering::SeqCst);
        self.shared.tell(Said::Result(status));
        self.shared.changed();
    }
}

impl ICredentialProviderCredential_Impl for Credential_Impl {
    fn Advise(&self, _: Ref<ICredentialProviderCredentialEvents>) -> Result<()> {
        Ok(())
    }
    fn UnAdvise(&self) -> Result<()> {
        Ok(())
    }
    fn SetSelected(&self) -> Result<BOOL> {
        Ok(true.into())
    }
    fn SetDeselected(&self) -> Result<()> {
        Ok(())
    }
    fn GetFieldState(
        &self,
        field: u32,
        state: *mut CREDENTIAL_PROVIDER_FIELD_STATE,
        interactive: *mut CREDENTIAL_PROVIDER_FIELD_INTERACTIVE_STATE,
    ) -> Result<()> {
        if field != 0 {
            return Err(E_INVALIDARG.into());
        }
        unsafe {
            *state = CPFS_DISPLAY_IN_BOTH;
            *interactive = CPFIS_NONE;
        }
        Ok(())
    }
    fn GetStringValue(&self, field: u32) -> Result<PWSTR> {
        if field != 0 {
            return Err(E_INVALIDARG.into());
        }
        co_string(TITLE)
    }
    fn GetBitmapValue(&self, _: u32) -> Result<HBITMAP> {
        Err(E_NOTIMPL.into())
    }
    fn GetCheckboxValue(&self, _: u32, _: *mut BOOL, _: *mut PWSTR) -> Result<()> {
        Err(E_NOTIMPL.into())
    }
    fn GetSubmitButtonValue(&self, _: u32) -> Result<u32> {
        Err(E_NOTIMPL.into())
    }
    fn GetComboBoxValueCount(&self, _: u32, _: *mut u32, _: *mut u32) -> Result<()> {
        Err(E_NOTIMPL.into())
    }
    fn GetComboBoxValueAt(&self, _: u32, _: u32) -> Result<PWSTR> {
        Err(E_NOTIMPL.into())
    }
    fn SetStringValue(&self, _: u32, _: &PCWSTR) -> Result<()> {
        Err(E_NOTIMPL.into())
    }
    fn SetCheckboxValue(&self, _: u32, _: BOOL) -> Result<()> {
        Err(E_NOTIMPL.into())
    }
    fn SetComboBoxSelectedValue(&self, _: u32, _: u32) -> Result<()> {
        Err(E_NOTIMPL.into())
    }
    fn CommandLinkClicked(&self, _: u32) -> Result<()> {
        Err(E_NOTIMPL.into())
    }
    fn GetSerialization(
        &self,
        response: *mut CREDENTIAL_PROVIDER_GET_SERIALIZATION_RESPONSE,
        serialization: *mut CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION,
        status_text: *mut PWSTR,
        status_icon: *mut CREDENTIAL_PROVIDER_STATUS_ICON,
    ) -> Result<()> {
        match self.serialize(serialization) {
            Ok(()) => unsafe {
                *response = CPGSR_RETURN_CREDENTIAL_FINISHED;
            },
            Err(_) => unsafe {
                *response = CPGSR_NO_CREDENTIAL_NOT_FINISHED;
                *status_text = co_string("PC Agent could not read the stored password")?;
                *status_icon = CPSI_ERROR;
                // Not a Windows answer: STATUS_UNSUCCESSFUL.
                self.done(0xC000_0001u32 as i32);
            },
        }
        Ok(())
    }
    fn ReportResult(
        &self,
        status: NTSTATUS,
        _: NTSTATUS,
        _: *mut PWSTR,
        _: *mut CREDENTIAL_PROVIDER_STATUS_ICON,
    ) -> Result<()> {
        self.done(status.0);
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use windows::Win32::System::Com::CoTaskMemFree;

    #[test]
    fn offers_a_tile_only_after_go() {
        let mut factory = std::ptr::null_mut();
        let iid = IClassFactory::IID;
        assert_eq!(
            unsafe { DllGetClassObject(&CLSID, &iid, &mut factory) },
            S_OK
        );
        let other = GUID::from_u128(1);
        let mut none = std::ptr::null_mut();
        assert_eq!(
            unsafe { DllGetClassObject(&other, &iid, &mut none) },
            CLASS_E_CLASSNOTAVAILABLE
        );
        let factory = unsafe { IClassFactory::from_raw(factory) };
        let p: ICredentialProvider = unsafe { factory.CreateInstance(None) }.unwrap();
        unsafe {
            p.SetUsageScenario(CPUS_UNLOCK_WORKSTATION, 0).unwrap();
            assert!(
                p.SetUsageScenario(windows::Win32::UI::Shell::CPUS_CREDUI, 0)
                    .is_err()
            );
            assert_eq!(p.GetFieldDescriptorCount().unwrap(), 1);
            let d = p.GetFieldDescriptorAt(0).unwrap();
            assert_eq!((*d).cpft, CPFT_LARGE_TEXT);
            CoTaskMemFree(Some((*d).pszLabel.0 as _));
            CoTaskMemFree(Some(d as _));
            let (mut n, mut def, mut auto) = (9, 9, BOOL(9));
            p.GetCredentialCount(&mut n, &mut def, &mut auto).unwrap();
            assert_eq!(
                (n, def, auto.as_bool()),
                (0, CREDENTIAL_PROVIDER_NO_DEFAULT, false)
            );
            assert!(p.GetCredentialAt(0).is_err());
        }
        assert!(DllCanUnloadNow() == S_FALSE);
        drop(p);
        drop(factory);
        assert!(DllCanUnloadNow() == S_OK);
    }
}
