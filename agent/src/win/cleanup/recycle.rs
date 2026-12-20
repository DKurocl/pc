//! Keep permanent deletion separate from moves to the Recycle Bin.
use super::*;
use windows::Win32::Foundation::{E_ABORT, E_NOTIMPL};
use windows::Win32::System::Com::{
    CLSCTX_INPROC_SERVER, COINIT_APARTMENTTHREADED, CoCreateInstance, CoInitializeEx,
    CoUninitialize,
};
use windows::core::{HRESULT, PCWSTR, Ref, implement};

fn shell<T>(f: impl FnOnce() -> windows::core::Result<T>) -> Result<T, String> {
    unsafe { CoInitializeEx(None, COINIT_APARTMENTTHREADED).ok() }.map_err(|e| e.to_string())?;
    let result = f();
    unsafe { CoUninitialize() };
    result.map_err(|e| format!("Windows could not finish. Refresh to check the files. ({e})"))
}

pub fn bin() -> Result<(String, i64, i64), String> {
    shell(|| unsafe {
        let mut info = SHQUERYRBINFO {
            cbSize: size_of::<SHQUERYRBINFO>() as u32,
            ..Default::default()
        };
        SHQueryRecycleBinW(PCWSTR::null(), &mut info)?;
        let count = info.i64NumItems;
        let size = info.i64Size;
        Ok((
            fingerprint(format!("bin:{count}:{size}").as_bytes()),
            count,
            size,
        ))
    })
}

pub fn empty() -> Result<(), String> {
    shell(|| unsafe {
        SHEmptyRecycleBinW(
            None,
            PCWSTR::null(),
            SHERB_NOCONFIRMATION | SHERB_NOPROGRESSUI | SHERB_NOSOUND,
        )
    })
}

pub fn move_items(paths: &[PathBuf]) -> Result<(), String> {
    shell(|| unsafe {
        let ops: IFileOperation = CoCreateInstance(&FileOperation, None, CLSCTX_INPROC_SERVER)?;
        ops.SetOperationFlags(
            FOFX_RECYCLEONDELETE
                | FOFX_EARLYFAILURE
                | FOF_SILENT
                | FOF_NOERRORUI
                | FOF_NOCONFIRMATION
                | FOF_WANTNUKEWARNING,
        )?;
        let sink: IFileOperationProgressSink = RecycleOnly.into();
        for p in paths {
            let Some(path) = p.to_str() else {
                return Err(E_ABORT.into());
            };
            let item: IShellItem = SHCreateItemFromParsingName(pcwstr(&wide(path)), None)?;
            ops.DeleteItem(&item, &sink)?;
        }
        ops.PerformOperations()?;
        if ops.GetAnyOperationsAborted()?.as_bool()
            || paths.iter().any(|p| p.try_exists().unwrap_or(true))
        {
            return Err(E_ABORT.into());
        }
        Ok(())
    })
}

// Cancel any permanent deletion fallback, including an item too large for the bin.
#[implement(IFileOperationProgressSink)]
struct RecycleOnly;
impl IFileOperationProgressSink_Impl for RecycleOnly_Impl {
    fn PreDeleteItem(&self, flags: u32, _: Ref<IShellItem>) -> windows::core::Result<()> {
        if flags & TSF_DELETE_RECYCLE_IF_POSSIBLE.0 as u32 == 0 {
            return Err(E_ABORT.into());
        }
        Ok(())
    }
    fn PostDeleteItem(
        &self,
        _: u32,
        _: Ref<IShellItem>,
        result: HRESULT,
        _: Ref<IShellItem>,
    ) -> windows::core::Result<()> {
        result.ok()
    }
    fn StartOperations(&self) -> windows::core::Result<()> {
        Ok(())
    }
    fn FinishOperations(&self, result: HRESULT) -> windows::core::Result<()> {
        result.ok()
    }
    fn UpdateProgress(&self, _: u32, _: u32) -> windows::core::Result<()> {
        Ok(())
    }
    fn ResetTimer(&self) -> windows::core::Result<()> {
        Ok(())
    }
    fn PauseTimer(&self) -> windows::core::Result<()> {
        Ok(())
    }
    fn ResumeTimer(&self) -> windows::core::Result<()> {
        Ok(())
    }
    fn PreRenameItem(&self, _: u32, _: Ref<IShellItem>, _: &PCWSTR) -> windows::core::Result<()> {
        Err(E_NOTIMPL.into())
    }
    fn PostRenameItem(
        &self,
        _: u32,
        _: Ref<IShellItem>,
        _: &PCWSTR,
        _: HRESULT,
        _: Ref<IShellItem>,
    ) -> windows::core::Result<()> {
        Err(E_NOTIMPL.into())
    }
    fn PreMoveItem(
        &self,
        _: u32,
        _: Ref<IShellItem>,
        _: Ref<IShellItem>,
        _: &PCWSTR,
    ) -> windows::core::Result<()> {
        Err(E_NOTIMPL.into())
    }
    fn PostMoveItem(
        &self,
        _: u32,
        _: Ref<IShellItem>,
        _: Ref<IShellItem>,
        _: &PCWSTR,
        _: HRESULT,
        _: Ref<IShellItem>,
    ) -> windows::core::Result<()> {
        Err(E_NOTIMPL.into())
    }
    fn PreCopyItem(
        &self,
        _: u32,
        _: Ref<IShellItem>,
        _: Ref<IShellItem>,
        _: &PCWSTR,
    ) -> windows::core::Result<()> {
        Err(E_NOTIMPL.into())
    }
    fn PostCopyItem(
        &self,
        _: u32,
        _: Ref<IShellItem>,
        _: Ref<IShellItem>,
        _: &PCWSTR,
        _: HRESULT,
        _: Ref<IShellItem>,
    ) -> windows::core::Result<()> {
        Err(E_NOTIMPL.into())
    }
    fn PreNewItem(&self, _: u32, _: Ref<IShellItem>, _: &PCWSTR) -> windows::core::Result<()> {
        Err(E_NOTIMPL.into())
    }
    fn PostNewItem(
        &self,
        _: u32,
        _: Ref<IShellItem>,
        _: &PCWSTR,
        _: &PCWSTR,
        _: u32,
        _: HRESULT,
        _: Ref<IShellItem>,
    ) -> windows::core::Result<()> {
        Err(E_NOTIMPL.into())
    }
}
