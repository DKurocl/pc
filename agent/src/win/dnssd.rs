//! Announces the agent on the home network with Windows' own DNS-SD responder (`_pcagent._tcp`), so the phone
//! finds the PC's current address. The TXT record `fp` carries the start of the certificate fingerprint.

use crate::proto::{PORT, SERVICE_TYPE};
use windows::Win32::NetworkManagement::Dns::{
    DNS_QUERY_REQUEST_VERSION1, DNS_SERVICE_INSTANCE, DNS_SERVICE_REGISTER_REQUEST,
    DnsServiceConstructInstance, DnsServiceDeRegister, DnsServiceFreeInstance, DnsServiceRegister,
};
use windows::core::PCWSTR;

const DNS_REQUEST_PENDING: u32 = 9506;

pub struct Announcement {
    request: Box<DNS_SERVICE_REGISTER_REQUEST>,
}

// The request only points at memory this value owns.
unsafe impl Send for Announcement {}

unsafe extern "system" fn done(
    status: u32,
    _ctx: *const core::ffi::c_void,
    instance: *const DNS_SERVICE_INSTANCE,
) {
    if status != 0 {
        crate::log(&format!(
            "DNS-SD registration finished with status {status}"
        ));
    }
    if !instance.is_null() {
        unsafe { DnsServiceFreeInstance(instance) };
    }
}

pub fn announce(pc_name: &str, fingerprint: &str) -> Result<Announcement, String> {
    let label: String = pc_name
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '-')
        .take(50)
        .collect();
    let service = super::wide(&format!("{label}.{SERVICE_TYPE}.local"));
    let host = super::wide(&format!("{label}.local"));
    let (k, v) = (
        super::wide("fp"),
        super::wide(&fingerprint[..16.min(fingerprint.len())]),
    );
    let keys = [PCWSTR(k.as_ptr())];
    let values = [PCWSTR(v.as_ptr())];
    let instance = unsafe {
        DnsServiceConstructInstance(
            super::pcwstr(&service),
            super::pcwstr(&host),
            None,
            None,
            PORT,
            0,
            0,
            1,
            keys.as_ptr(),
            values.as_ptr(),
        )
    };
    if instance.is_null() {
        return Err("DnsServiceConstructInstance failed".into());
    }
    let request = Box::new(DNS_SERVICE_REGISTER_REQUEST {
        Version: DNS_QUERY_REQUEST_VERSION1.0,
        InterfaceIndex: 0,
        pServiceInstance: instance,
        pRegisterCompletionCallback: Some(done),
        ..Default::default()
    });
    let r = unsafe { DnsServiceRegister(&*request, None) };
    if r != DNS_REQUEST_PENDING {
        unsafe { DnsServiceFreeInstance(instance) };
        return Err(format!("DnsServiceRegister returned {r}"));
    }
    Ok(Announcement { request })
}

impl Drop for Announcement {
    fn drop(&mut self) {
        unsafe {
            DnsServiceDeRegister(&*self.request, None);
        }
    }
}
