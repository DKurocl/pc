//! One desktop photo, decoded by the Windows JPEG decoder in the user's helper.
use std::fs::{self, File};
use std::io::Write;
use std::os::windows::ffi::OsStrExt;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use windows::Foundation::IAsyncOperation;
use windows::Graphics::Imaging::BitmapDecoder;
use windows::Storage::Streams::{DataWriter, InMemoryRandomAccessStream};
use windows::Win32::System::Com::{
    CLSCTX_ALL, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx, CoUninitialize,
};
use windows::Win32::UI::Shell::{DesktopWallpaper, IDesktopWallpaper};
use windows::core::{Interface, PCWSTR};

static ACTIVE: Mutex<()> = Mutex::new(());

fn check_photo(jpeg: &[u8]) -> windows::core::Result<()> {
    let stream = InMemoryRandomAccessStream::new()?;
    let writer = DataWriter::CreateDataWriter(&stream.GetOutputStreamAt(0)?)?;
    writer.WriteBytes(jpeg)?;
    writer
        .StoreAsync()?
        .cast::<IAsyncOperation<u32>>()?
        .join()?;
    writer.DetachStream()?;
    stream.Seek(0)?;
    let decoder =
        BitmapDecoder::CreateWithIdAsync(BitmapDecoder::JpegDecoderId()?, &stream)?.join()?;
    let (width, height) = (decoder.PixelWidth()?, decoder.PixelHeight()?);
    if !(1..=4096).contains(&width) || !(1..=4096).contains(&height) || width * height > 9_000_000 {
        return Err(windows::Win32::Foundation::E_INVALIDARG.into());
    }
    // Require the pixels to decode as well as the header, before touching the current wallpaper.
    decoder.GetPixelDataAsync()?.join()?;
    Ok(())
}

// Two private slots let Windows keep its previous file while the new one is written and applied.
// Never truncate an open wallpaper or follow a file link on write.
fn install(
    dir: &Path,
    bytes: &[u8],
    apply: impl FnOnce(&Path) -> Result<(), String>,
) -> Result<(), String> {
    fs::create_dir_all(dir).map_err(|e| e.to_string())?;
    let a = dir.join("desktop-a.jpg");
    let b = dir.join("desktop-b.jpg");
    let (new, previous) = if a.exists() { (b, a) } else { (a, b) };
    let mut file = File::create_new(&new).map_err(|_| "Cannot save the photo on the PC")?;
    let written = file.write_all(bytes);
    drop(file);
    let result = written
        .map_err(|e| e.to_string())
        .and_then(|()| apply(&new));
    if result.is_ok() {
        let _ = fs::remove_file(previous);
    } else {
        let _ = fs::remove_file(new);
    }
    result
}

pub fn set(encoded: &str) -> Result<(), String> {
    let _guard = ACTIVE
        .try_lock()
        .map_err(|_| "Another photo is being applied")?;
    let jpeg = crate::proto::unbase64(encoded)
        .filter(|data| crate::http::wallpaper_photo(data))
        .ok_or("Choose a JPEG photo up to 2 MB")?;
    let dir = PathBuf::from(std::env::var_os("LOCALAPPDATA").ok_or("No local app folder")?)
        .join(super::DISPLAY_NAME)
        .join("Wallpaper");
    unsafe { CoInitializeEx(None, COINIT_MULTITHREADED).ok() }.map_err(|e| e.to_string())?;
    let result = check_photo(&jpeg)
        .map_err(|_| "Windows could not open this photo".to_string())
        .and_then(|()| {
            install(&dir, &jpeg, |path| {
                let shell: IDesktopWallpaper =
                    unsafe { CoCreateInstance(&DesktopWallpaper, None, CLSCTX_ALL) }
                        .map_err(|e| e.to_string())?;
                let file: Vec<u16> = path.as_os_str().encode_wide().chain([0]).collect();
                unsafe { shell.SetWallpaper(PCWSTR::null(), PCWSTR(file.as_ptr())) }
                    .map_err(|_| "Windows could not change the wallpaper".into())
            })
        });
    unsafe { CoUninitialize() };
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn windows_decodes_only_the_test_photo() {
        let data =
            crate::proto::unbase64(include_str!("../../../protocol/fixtures/wallpaper.b64").trim())
                .unwrap();
        unsafe { CoInitializeEx(None, COINIT_MULTITHREADED).ok().unwrap() };
        assert!(check_photo(&data).is_ok());
        assert!(check_photo(&[255, 216, 255, 0, 255, 217]).is_err());
        unsafe { CoUninitialize() };
    }

    #[test]
    fn rejected_change_retains_the_working_photo() {
        let dir = std::env::temp_dir().join(format!(
            "pc-wallpaper-test-{}-{}",
            std::process::id(),
            crate::win::now_unix()
        ));
        fs::create_dir(&dir).unwrap();
        install(&dir, b"one", |_| Ok(())).unwrap();
        assert!(install(&dir, b"two", |_| Err("refused".into())).is_err());
        assert_eq!(fs::read(dir.join("desktop-a.jpg")).unwrap(), b"one");
        install(&dir, b"three", |_| Ok(())).unwrap();
        assert!(!dir.join("desktop-a.jpg").exists());
        assert_eq!(fs::read(dir.join("desktop-b.jpg")).unwrap(), b"three");
        fs::remove_file(dir.join("desktop-b.jpg")).unwrap();
        fs::remove_dir(dir).unwrap();
    }
}
