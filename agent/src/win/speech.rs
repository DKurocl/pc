//! Speaking on the PC (M13b): Windows' own voices read text aloud through the default output.

use std::sync::Mutex;
use windows::Foundation::IAsyncOperation;
use windows::Media::SpeechSynthesis::SpeechSynthesizer;
use windows::Storage::Streams::DataReader;
use windows::Win32::Media::Audio::{PlaySoundW, SND_ASYNC, SND_FLAGS, SND_MEMORY, SND_NODEFAULT};
use windows::Win32::System::Com::{COINIT_MULTITHREADED, CoInitializeEx};
use windows::core::{HSTRING, Interface, PCWSTR};

/// The sound playing now: PlaySound reads it from memory while it plays, so it lives here until the next one.
static PLAYING: Mutex<Vec<u8>> = Mutex::new(Vec::new());

/// The voices installed for this user: (name, language tag).
pub fn voices() -> Vec<(String, String)> {
    let read = || -> windows::core::Result<Vec<(String, String)>> {
        let mut out = Vec::new();
        for v in SpeechSynthesizer::AllVoices()? {
            out.push((
                v.DisplayName()?.to_string_lossy(),
                v.Language()?.to_string_lossy(),
            ));
        }
        Ok(out)
    };
    read().unwrap_or_default()
}

/// Reads `text` aloud in a voice for its language and returns the voice's name; the PC plays it while this returns.
pub fn say(text: &str) -> Result<String, String> {
    unsafe {
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
    }
    let list = voices();
    let i = crate::notes::pick(&list, text)?;
    let speak = || -> windows::core::Result<Vec<u8>> {
        let synth = SpeechSynthesizer::new()?;
        let all = SpeechSynthesizer::AllVoices()?;
        synth.SetVoice(&all.GetAt(i as u32)?)?;
        let stream = synth
            .SynthesizeTextToStreamAsync(&HSTRING::from(text))?
            .join()?;
        let size = stream.Size()? as u32;
        let reader = DataReader::CreateDataReader(&stream)?;
        reader
            .LoadAsync(size)?
            .cast::<IAsyncOperation<u32>>()?
            .join()?;
        let mut wav = vec![0u8; size as usize];
        reader.ReadBytes(&mut wav)?;
        Ok(wav)
    };
    let wav = speak().map_err(|e| format!("Windows could not speak it: {e}"))?;
    let mut playing = PLAYING.lock().unwrap_or_else(|e| e.into_inner());
    unsafe {
        // Stops what is playing before its memory is replaced.
        let _ = PlaySoundW(PCWSTR::null(), None, SND_FLAGS(0));
        *playing = wav;
        if !PlaySoundW(
            PCWSTR(playing.as_ptr() as *const u16),
            None,
            SND_MEMORY | SND_ASYNC | SND_NODEFAULT,
        )
        .as_bool()
        {
            return Err("Windows could not play it".into());
        }
    }
    Ok(list[i].0.clone())
}

#[cfg(test)]
mod tests {
    /// The real voices on this PC.
    #[test]
    #[ignore]
    fn lists_voices() {
        let v = super::voices();
        eprintln!("{v:?}");
        assert!(!v.is_empty());
        eprintln!("{:?}", crate::notes::pick(&v, "Їжа готова"));
    }

    /// Speaks a short English line, then a Ukrainian one (out loud: run by hand).
    #[test]
    #[ignore]
    fn speaks_on_this_pc() {
        eprintln!("{:?}", super::voices());
        eprintln!("{:?}", super::say("PC is talking."));
        std::thread::sleep(std::time::Duration::from_secs(2));
        eprintln!("{:?}", super::say("Їжа готова"));
    }
}
