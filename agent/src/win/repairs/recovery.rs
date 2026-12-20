//! Use the local SystemRestore WMI provider. Verify a fresh point, as Windows can reuse a recent one.
use super::{
    Answer, CLSCTX_INPROC_SERVER, CoCreateInstance, CoSetProxyBlanket, EOAC_NONE,
    RPC_C_AUTHN_LEVEL_PKT_PRIVACY, RPC_C_IMP_LEVEL_IMPERSONATE,
};
use windows::Win32::System::{Variant::VARIANT, Wmi::*};
use windows::core::{BSTR, w};

fn request() -> windows::core::Result<bool> {
    unsafe {
        let locator: IWbemLocator = CoCreateInstance(&WbemLocator, None, CLSCTX_INPROC_SERVER)?;
        let empty = BSTR::new();
        let svc = locator.ConnectServer(
            &BSTR::from(r"ROOT\DEFAULT"),
            &empty,
            &empty,
            &empty,
            WBEM_FLAG_CONNECT_USE_MAX_WAIT.0,
            &empty,
            None,
        )?;
        // RPC_C_AUTHN_WINNT, RPC_C_AUTHZ_NONE. The proxy is for this local provider only.
        CoSetProxyBlanket(
            &svc,
            10,
            0,
            None,
            RPC_C_AUTHN_LEVEL_PKT_PRIVACY,
            RPC_C_IMP_LEVEL_IMPERSONATE,
            None,
            EOAC_NONE,
        )?;
        let class = BSTR::from("SystemRestore");
        let flags = WBEM_FLAG_RETURN_WBEM_COMPLETE;
        let mut object = None;
        svc.GetObject(&class, flags, None, Some(&mut object), None)?;
        let Some(object) = object else {
            return Ok(false);
        };
        let mut signature = None;
        object.GetMethod(w!("CreateRestorePoint"), 0, &mut signature, &mut None)?;
        let Some(signature) = signature else {
            return Ok(false);
        };
        let params = signature.SpawnInstance(0)?;
        let description = format!("PC Agent {}", crate::win::now_unix());
        params.Put(
            w!("Description"),
            0,
            &VARIANT::from(description.as_str()),
            0,
        )?;
        params.Put(w!("RestorePointType"), 0, &VARIANT::from(12i32), 0)?;
        params.Put(w!("EventType"), 0, &VARIANT::from(100i32), 0)?;
        let mut reply = None;
        svc.ExecMethod(
            &class,
            &BSTR::from("CreateRestorePoint"),
            flags,
            None,
            &params,
            Some(&mut reply),
            None,
        )?;
        let Some(reply) = reply else { return Ok(false) };
        let mut code = VARIANT::default();
        reply.Get(w!("ReturnValue"), 0, &mut code, None, None)?;
        if u32::try_from(&code)? != 0 {
            return Ok(false);
        }
        let query =
            format!("SELECT SequenceNumber FROM SystemRestore WHERE Description = '{description}'");
        let rows = svc.ExecQuery(&BSTR::from("WQL"), &BSTR::from(query.as_str()), flags, None)?;
        let mut found = 0;
        rows.Next(5000, &mut [None], &mut found).ok()?;
        Ok(found != 0)
    }
}

pub(super) fn create() -> Answer {
    match request(){
        Ok(true)=>Ok("A new PC Agent restore point appeared in System Restore.".into()),
        Ok(false)=>Err("A new point was not confirmed. Check System Protection and the Windows restore point frequency limit.".into()),
        Err(e)=>Err(format!("Check that System Protection is available and enabled. Windows code {:#x}.",e.code().0))
    }
}
