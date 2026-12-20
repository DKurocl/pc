//! Read a single in-memory screenshot using the user's installed Windows OCR language.
use windows::Foundation::IAsyncOperation;
use windows::Graphics::Imaging::{BitmapAlphaMode, BitmapDecoder, BitmapPixelFormat};
use windows::Media::Ocr::OcrEngine;
use windows::Storage::Streams::{DataWriter, InMemoryRandomAccessStream};
use windows::Win32::System::Com::{COINIT_MULTITHREADED, CoInitializeEx, CoUninitialize};
use windows::core::Interface;

pub fn read(jpeg: &[u8]) -> Result<String, String> {
    unsafe { CoInitializeEx(None, COINIT_MULTITHREADED).ok() }.map_err(|e| e.to_string())?;
    let recognize = || -> windows::core::Result<String> {
        let stream = InMemoryRandomAccessStream::new()?;
        let writer = DataWriter::CreateDataWriter(&stream.GetOutputStreamAt(0)?)?;
        writer.WriteBytes(jpeg)?;
        writer
            .StoreAsync()?
            .cast::<IAsyncOperation<u32>>()?
            .join()?;
        writer.DetachStream()?;
        stream.Seek(0)?;
        let decoder = BitmapDecoder::CreateAsync(&stream)?.join()?;
        let image = decoder
            .GetSoftwareBitmapConvertedAsync(BitmapPixelFormat::Bgra8, BitmapAlphaMode::Ignore)?
            .join()?;
        let engine = OcrEngine::TryCreateFromUserProfileLanguages()?;
        let result = engine.RecognizeAsync(&image)?.join()?;
        let mut lines = Vec::new();
        for line in result.Lines()? {
            lines.push(line.Text()?.to_string_lossy());
        }
        Ok(lines.join("\n"))
    };
    let result = recognize();
    unsafe { CoUninitialize() };
    result.map_err(|e| {
        format!(
            "Windows could not read this picture. Check OCR languages in Windows Settings ({e})"
        )
    })
}

#[cfg(test)]
mod tests {
    #[test]
    #[ignore = "requires Windows OCR and a local test card with PC AUDIO"]
    fn local_ocr() {
        let bytes = std::fs::read(std::env::var_os("PC_OCR_TEST_CARD").unwrap()).unwrap();
        assert!(
            super::read(&bytes)
                .unwrap()
                .to_uppercase()
                .contains("PC AUDIO")
        );
    }
}
