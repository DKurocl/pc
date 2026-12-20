//! The local user accepts a visible request and operates Windows Camera. No capture API is used.
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use windows::Win32::UI::WindowsAndMessaging::{
    IDYES, MB_DEFBUTTON2, MB_ICONQUESTION, MB_ICONWARNING, MB_OK, MB_SETFOREGROUND, MB_YESNO,
    MessageBoxW,
};
use windows::core::w;

static ASKING: AtomicBool = AtomicBool::new(false);

pub(super) fn photo(path: &Path) -> bool {
    path.extension().and_then(|s| s.to_str()).is_some_and(|s| {
        matches!(
            s.to_ascii_lowercase().as_str(),
            "jpg" | "jpeg" | "png" | "heic" | "heif" | "webp" | "dng"
        )
    })
}

pub(super) fn ask() -> Result<(), String> {
    const BUSY: &str = "Answer the camera request on the PC";
    if ASKING.swap(true, Ordering::AcqRel) {
        return Err(BUSY.into());
    }
    // A local decision can take longer than an RPC. Acknowledge just the request on the phone.
    if std::thread::Builder::new().name("camera consent".into()).spawn(|| {
        use crate::win::{launch, mirror};
        let title = w!("PC Agent");
        if mirror::available().is_ok() {
            let answer = unsafe {
                MessageBoxW(None, w!("A paired phone asks to open Windows Camera. Open the preview and take a photo yourself? Files in Camera Roll can be selected on the phone."),
                    title, MB_YESNO | MB_DEFBUTTON2 | MB_ICONQUESTION | MB_SETFOREGROUND)
            };
            if answer == IDYES && mirror::available().is_ok() && launch::open("microsoft.windows.camera:").is_err() {
                unsafe { MessageBoxW(None, w!("Could not open Windows Camera."), title, MB_OK | MB_ICONWARNING); }
            }
        }
        ASKING.store(false, Ordering::Release);
    }).is_err() {
        ASKING.store(false, Ordering::Release);
        return Err("Could not ask to open Camera".into());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn list_only_photo_extensions() {
        assert!(photo(Path::new("WIN_01.JPG")));
        assert!(photo(Path::new("WIN_02.heic")));
        for name in ["WIN_03.mp4", "photo.png.lnk", "data.bin", "photo.jpg.exe"] {
            assert!(!photo(Path::new(name)));
        }
    }
}
