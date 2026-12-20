//! Capture the default output in the signed-in session. All COM objects stay on one MTA thread.
use crate::{link::Link, proto::base64};
use serde_json::json;
use std::{
    sync::{
        Arc,
        mpsc::{self, Receiver, RecvTimeoutError, Sender},
    },
    time::{Duration, Instant},
};
use windows::Win32::Media::Audio::{Endpoints::IAudioEndpointVolume, *};
use windows::Win32::System::Com::{
    CLSCTX_ALL, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx, CoTaskMemFree,
    CoUninitialize,
};
use windows::core::GUID;

pub struct Worker {
    tx: Option<Sender<Option<bool>>>,
    thread: Option<std::thread::JoinHandle<()>>,
}
impl Worker {
    pub fn new(link: Arc<Link>) -> Self {
        let (tx, rx) = mpsc::channel();
        let thread = std::thread::spawn(move || {
            if unsafe { CoInitializeEx(None, COINIT_MULTITHREADED) }.is_err() {
                return;
            }
            run(rx, |rate, pcm| {
                link.notify("audio", json!({"rate":rate,"pcm":base64(pcm)}))
            });
            unsafe { CoUninitialize() };
        });
        Self {
            tx: Some(tx),
            thread: Some(thread),
        }
    }
    pub fn set(&self, mode: Option<bool>) {
        if let Some(tx) = &self.tx {
            let _ = tx.send(mode);
        }
    }
}
impl Drop for Worker {
    fn drop(&mut self) {
        // Join before the tray quits so a lost service also releases the endpoint mute.
        self.tx.take();
        if let Some(t) = self.thread.take() {
            let _ = t.join();
        }
    }
}

fn run(rx: Receiver<Option<bool>>, mut emit: impl FnMut(u32, &[u8])) {
    let mut mode = None;
    loop {
        let Some(mute) = mode else {
            let Ok(next) = rx.recv() else { return };
            mode = next;
            continue;
        };
        let Ok(mut stream) = Capture::open(mute) else {
            match rx.recv_timeout(Duration::from_millis(350)) {
                Ok(next) => mode = next,
                Err(RecvTimeoutError::Disconnected) => return,
                _ => {}
            }
            continue;
        };
        let mut check = Instant::now();
        let interval = Duration::from_millis(20);
        let mut silence = check + interval * 2;
        loop {
            match rx.recv_timeout(Duration::from_millis(5)) {
                Ok(next) => {
                    mode = next;
                    break;
                }
                Err(RecvTimeoutError::Disconnected) => return,
                Err(RecvTimeoutError::Timeout) => {}
            }
            if check.elapsed() >= Duration::from_millis(400) {
                if !stream.current() {
                    break;
                }
                check = Instant::now();
            }
            if stream.drain().is_err() {
                break;
            }
            // WASAPI can stop delivering packets entirely when all players pause.
            let len = stream.format.rate as usize / 50 * 4;
            let now = Instant::now();
            if stream.pcm.len() >= len {
                silence = now + interval * 2;
            } else if now >= silence {
                stream.pcm.resize(len, 0);
                silence = if now.duration_since(silence) > interval {
                    now + interval
                } else {
                    silence + interval
                };
            }
            let complete = stream.pcm.len() / len * len;
            for frame in stream.pcm[..complete].chunks_exact(len) {
                emit(stream.format.rate, frame);
            }
            stream.pcm.drain(..complete);
        }
    }
}

struct Capture {
    devices: IMMDeviceEnumerator,
    id: String,
    client: IAudioClient,
    source: IAudioCaptureClient,
    restore: Option<IAudioEndpointVolume>,
    format: Format,
    pcm: Vec<u8>,
}

impl Drop for Capture {
    fn drop(&mut self) {
        unsafe {
            let _ = self.client.Stop();
            if let Some(v) = &self.restore {
                let _ = v.SetMute(false, std::ptr::null());
            }
        }
    }
}

impl Capture {
    fn open(mute: bool) -> windows::core::Result<Self> {
        unsafe {
            let devices: IMMDeviceEnumerator =
                CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL)?;
            let device = devices.GetDefaultAudioEndpoint(eRender, eConsole)?;
            let id = super::audio::device_id(&device)?;
            let client: IAudioClient = device.Activate(CLSCTX_ALL, None)?;
            let mix = client.GetMixFormat()?;
            let format = Format::read(mix);
            let init = client.Initialize(
                AUDCLNT_SHAREMODE_SHARED,
                AUDCLNT_STREAMFLAGS_LOOPBACK,
                1_000_000,
                0,
                mix,
                None,
            );
            CoTaskMemFree(Some(mix.cast()));
            init?;
            let format = format.ok_or(AUDCLNT_E_UNSUPPORTED_FORMAT)?;
            let source = client.GetService()?;
            client.Start()?;
            let mut restore = None;
            if mute {
                let volume: IAudioEndpointVolume = device.Activate(CLSCTX_ALL, None)?;
                if !volume.GetMute()?.as_bool() {
                    volume.SetMute(true, std::ptr::null())?;
                    restore = Some(volume);
                }
            }
            Ok(Self {
                devices,
                id,
                client,
                source,
                restore,
                format,
                pcm: Vec::new(),
            })
        }
    }

    fn current(&self) -> bool {
        unsafe { self.devices.GetDefaultAudioEndpoint(eRender, eConsole) }
            .and_then(|d| super::audio::device_id(&d))
            .is_ok_and(|id| id == self.id)
    }

    fn drain(&mut self) -> windows::core::Result<()> {
        unsafe {
            while self.source.GetNextPacketSize()? > 0 {
                let (mut data, mut frames, mut flags) = (std::ptr::null_mut(), 0, 0);
                self.source
                    .GetBuffer(&mut data, &mut frames, &mut flags, None, None)?;
                if frames == 0 {
                    break;
                }
                if flags & AUDCLNT_BUFFERFLAGS_SILENT.0 as u32 != 0 || data.is_null() {
                    self.pcm.resize(self.pcm.len() + frames as usize * 4, 0);
                } else {
                    let size = frames as usize * self.format.stride;
                    self.format
                        .convert(std::slice::from_raw_parts(data, size), &mut self.pcm);
                }
                self.source.ReleaseBuffer(frames)?;
            }
        }
        Ok(())
    }
}

struct Format {
    rate: u32,
    stride: usize,
    bytes: usize,
    float: bool,
    mask: u32,
}
impl Format {
    unsafe fn read(mix: *const WAVEFORMATEX) -> Option<Self> {
        let f = unsafe { *mix };
        let (float, mask) = match f.wFormatTag {
            1 => (false, 0),
            3 => (true, 0),
            0xfffe if f.cbSize >= 22 => {
                let ext = unsafe { *mix.cast::<WAVEFORMATEXTENSIBLE>() };
                let sub = ext.SubFormat;
                let float = sub == GUID::from_u128(0x00000003_0000_0010_8000_00aa00389b71);
                if !float && sub != GUID::from_u128(0x00000001_0000_0010_8000_00aa00389b71) {
                    return None;
                }
                (float, ext.dwChannelMask)
            }
            _ => return None,
        };
        let rate = f.nSamplesPerSec;
        let bytes = f.wBitsPerSample as usize / 8;
        let stride = f.nBlockAlign as usize;
        if !(8000..=192000).contains(&rate)
            || !matches!(f.wBitsPerSample, 16 | 24 | 32)
            || (float && bytes != 4)
            || stride == 0
            || stride != bytes * f.nChannels as usize
        {
            return None;
        }
        Some(Self {
            rate,
            stride,
            bytes,
            float,
            mask,
        })
    }

    fn convert(&self, data: &[u8], out: &mut Vec<u8>) {
        for frame in data.chunks_exact(self.stride) {
            let mut stereo = [0f32; 2];
            let mut mask = self.mask;
            for (i, b) in frame.chunks_exact(self.bytes).enumerate() {
                let sample = if self.float {
                    f32::from_le_bytes(b.try_into().unwrap()) * 32768.0
                } else {
                    i16::from_le_bytes([b[self.bytes - 2], b[self.bytes - 1]]) as f32
                };
                if self.stride == self.bytes {
                    stereo = [sample; 2];
                    break;
                }
                let speaker = if mask != 0 {
                    let n = mask.trailing_zeros();
                    mask &= mask - 1;
                    n as usize
                } else {
                    i
                };
                match speaker {
                    0 | 1 => stereo[speaker] += sample,
                    4 | 6 | 9 => stereo[0] += sample * 0.707,
                    5 | 7 | 10 => stereo[1] += sample * 0.707,
                    3 => {}
                    _ => {
                        for s in &mut stereo {
                            *s += sample * 0.707;
                        }
                    }
                }
            }
            for v in stereo {
                out.extend((v.round() as i16).to_le_bytes());
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn mono_float_clips_and_pcm24_keeps_sign() {
        let mut out = vec![];
        let mut f = Format {
            rate: 48000,
            stride: 4,
            bytes: 4,
            float: true,
            mask: 0,
        };
        f.convert(
            &[1.5f32, -0.5]
                .into_iter()
                .flat_map(f32::to_le_bytes)
                .collect::<Vec<_>>(),
            &mut out,
        );
        assert_eq!(out, [255, 127, 255, 127, 0, 192, 0, 192]);
        f.float = false;
        f.bytes = 3;
        f.stride = 6;
        out.clear();
        f.convert(&[1, 2, 3, 4, 5, 255], &mut out);
        assert_eq!(out, [2, 3, 5, 255]);
    }

    #[test]
    #[ignore = "needs a real playback endpoint"]
    fn local_capture() {
        let (tx, rx) = mpsc::channel();
        let (got, frames) = mpsc::channel();
        let t = std::thread::spawn(move || {
            unsafe { CoInitializeEx(None, COINIT_MULTITHREADED).ok().unwrap() };
            run(rx, |rate, pcm| {
                let _ = got.send((rate, pcm.len(), pcm.iter().any(|v| *v != 0)));
            });
            unsafe { CoUninitialize() };
        });
        tx.send(Some(false)).unwrap();
        let mut audible = 0;
        for _ in 0..50 {
            let (rate, len, signal) = frames.recv_timeout(Duration::from_secs(3)).unwrap();
            assert_eq!(len, rate as usize / 50 * 4);
            audible += usize::from(signal);
        }
        println!("{audible} non-silent frames out of 50");
        drop(tx);
        t.join().unwrap();
    }
}
