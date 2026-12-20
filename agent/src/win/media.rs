//! Media (SPEC.md 1.4): Windows' media sessions, the same list as the volume flyout. Changes arrive as events.

use crate::proto::{Media, MediaAction, MediaSession};
use std::collections::HashMap;
use std::sync::mpsc::{Sender, channel};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use windows::ApplicationModel::AppInfo;
use windows::Foundation::{IAsyncOperation, TypedEventHandler};
use windows::Media::Control::{
    GlobalSystemMediaTransportControlsSession as Session,
    GlobalSystemMediaTransportControlsSessionManager as Manager,
    GlobalSystemMediaTransportControlsSessionPlaybackStatus as Status,
};
use windows::Storage::Streams::DataReader;
use windows::Win32::System::Com::{COINIT_MULTITHREADED, CoInitializeEx};
use windows::core::{HSTRING, Interface};

const MAX_ART: u64 = 2 * 1024 * 1024;

struct Inner {
    mgr: Manager,
    tx: Sender<()>,
    subscribed: Mutex<Vec<(Session, i64, i64, i64)>>,
    names: Mutex<HashMap<String, String>>,
}

#[derive(Clone)]
pub struct MediaControl(Arc<Inner>);

/// A readable name for an app from its AppUserModelID.
pub fn app_name_from_id(id: &str) -> String {
    let base = id.rsplit('!').next().unwrap_or(id);
    let base = base.rsplit(['\\', '/']).next().unwrap_or(base);
    let base = base
        .strip_suffix(".exe")
        .or_else(|| base.strip_suffix(".EXE"))
        .unwrap_or(base);
    let base = base.split('_').next().unwrap_or(base);
    let base = base
        .rsplit('.')
        .next()
        .filter(|s| !s.is_empty())
        .unwrap_or(base);
    let mut c = base.chars();
    match c.next() {
        Some(f) => f.to_uppercase().collect::<String>() + c.as_str(),
        None => "App".into(),
    }
}

/// Changes when the track (and so its artwork) changes.
pub fn art_version(id: &str, title: &str, artist: &str) -> String {
    let mut h: u64 = 0xcbf29ce484222325;
    for b in id
        .bytes()
        .chain([0])
        .chain(title.bytes())
        .chain([0])
        .chain(artist.bytes())
    {
        h ^= b as u64;
        h = h.wrapping_mul(0x100000001b3);
    }
    format!("{:016x}", h)
}

impl MediaControl {
    fn name(&self, id: &str) -> String {
        if let Some(n) = self
            .0
            .names
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .get(id)
        {
            return n.clone();
        }
        let n = AppInfo::GetFromAppUserModelId(&HSTRING::from(id))
            .and_then(|a| a.DisplayInfo())
            .and_then(|d| d.DisplayName())
            .map(|s| s.to_string_lossy())
            .ok()
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| app_name_from_id(id));
        self.0
            .names
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .insert(id.into(), n.clone());
        n
    }

    fn session(&self, id: Option<&str>) -> windows::core::Result<Session> {
        match id {
            None => self.0.mgr.GetCurrentSession(),
            Some(id) => {
                for s in self.0.mgr.GetSessions()? {
                    if s.SourceAppUserModelId()? == id {
                        return Ok(s);
                    }
                }
                Err(windows::core::Error::new(
                    windows::core::HRESULT(0x80070490u32 as i32),
                    "no such media session",
                ))
            }
        }
    }

    fn read_session(&self, s: &Session) -> windows::core::Result<MediaSession> {
        let id = s.SourceAppUserModelId()?.to_string_lossy();
        let props = s.TryGetMediaPropertiesAsync()?.join().ok();
        let title = props
            .as_ref()
            .and_then(|p| p.Title().ok())
            .map(|t| t.to_string_lossy())
            .unwrap_or_default();
        let artist = props
            .as_ref()
            .and_then(|p| p.Artist().ok())
            .map(|t| t.to_string_lossy())
            .unwrap_or_default();
        let has_art = props.as_ref().is_some_and(|p| p.Thumbnail().is_ok());
        let info = s.GetPlaybackInfo()?;
        let c = info.Controls()?;
        // TimeSpan and DateTime count 100 ns ticks; DateTime from 1601.
        let timeline = s.GetTimelineProperties().ok();
        let end = timeline
            .as_ref()
            .and_then(|t| t.EndTime().ok())
            .map(|d| d.duration)
            .filter(|d| *d > 0);
        let (position_ms, duration_ms, updated_ms) = match (&timeline, end) {
            (Some(t), Some(end)) => (
                t.Position()
                    .ok()
                    .map(|p| (p.duration.max(0) / 10_000) as u64),
                Some((end / 10_000) as u64),
                t.LastUpdatedTime()
                    .ok()
                    .map(|d| d.universal_time / 10_000 - 11_644_473_600_000),
            ),
            _ => (None, None, None),
        };
        Ok(MediaSession {
            app: self.name(&id),
            playing: info.PlaybackStatus()? == Status::Playing,
            can_play_pause: c.IsPlayPauseToggleEnabled()?
                || c.IsPlayEnabled()?
                || c.IsPauseEnabled()?,
            can_next: c.IsNextEnabled()?,
            can_previous: c.IsPreviousEnabled()?,
            art: has_art.then(|| art_version(&id, &title, &artist)),
            can_seek: duration_ms.is_some() && c.IsPlaybackPositionEnabled().unwrap_or(false),
            position_ms,
            duration_ms,
            updated_ms,
            id,
            title,
            artist,
        })
    }

    fn read(&self) -> windows::core::Result<Media> {
        let mut sessions = Vec::new();
        for s in self.0.mgr.GetSessions()? {
            if let Ok(m) = self.read_session(&s) {
                sessions.push(m);
            }
        }
        let current = self
            .0
            .mgr
            .GetCurrentSession()
            .and_then(|s| s.SourceAppUserModelId())
            .ok()
            .map(|h| h.to_string_lossy());
        Ok(Media { sessions, current })
    }

    fn resubscribe(&self) -> windows::core::Result<()> {
        let mut subs = self.0.subscribed.lock().unwrap_or_else(|e| e.into_inner());
        for (s, a, b, c) in subs.drain(..) {
            let _ = s.RemoveMediaPropertiesChanged(a);
            let _ = s.RemovePlaybackInfoChanged(b);
            let _ = s.RemoveTimelinePropertiesChanged(c);
        }
        for s in self.0.mgr.GetSessions()? {
            let (t1, t2, t3) = (self.0.tx.clone(), self.0.tx.clone(), self.0.tx.clone());
            let a = s.MediaPropertiesChanged(&TypedEventHandler::new(move |_, _| {
                let _ = t1.send(());
                Ok(())
            }))?;
            let b = s.PlaybackInfoChanged(&TypedEventHandler::new(move |_, _| {
                let _ = t2.send(());
                Ok(())
            }))?;
            // Apps send the timeline when a track starts, on a seek and every few seconds while playing.
            let c = s.TimelinePropertiesChanged(&TypedEventHandler::new(move |_, _| {
                let _ = t3.send(());
                Ok(())
            }))?;
            subs.push((s, a, b, c));
        }
        Ok(())
    }

    pub fn command(
        &self,
        action: MediaAction,
        session: Option<&str>,
        position_ms: Option<u64>,
    ) -> Result<(), String> {
        let s = self
            .session(session)
            .map_err(|_| "Nothing playing".to_string())?;
        let op = match action {
            MediaAction::Playpause => s.TryTogglePlayPauseAsync(),
            MediaAction::Next => s.TrySkipNextAsync(),
            MediaAction::Previous => s.TrySkipPreviousAsync(),
            MediaAction::Pause => s.TryPauseAsync(),
            MediaAction::Play => s.TryPlayAsync(),
            // TimeSpan counts 100 ns ticks.
            MediaAction::Seek => {
                s.TryChangePlaybackPositionAsync(position_ms.unwrap_or(0) as i64 * 10_000)
            }
        };
        let done = op.and_then(|o| o.join()).map_err(|e| e.to_string())?;
        if done {
            Ok(())
        } else {
            Err("The app did not take the command".into())
        }
    }

    /// The current artwork of a session: (MIME type, bytes).
    pub fn art(&self, session: &str) -> Result<(String, Vec<u8>), String> {
        let read = || -> windows::core::Result<(String, Vec<u8>)> {
            let s = self.session(Some(session))?;
            let stream = s
                .TryGetMediaPropertiesAsync()?
                .join()?
                .Thumbnail()?
                .OpenReadAsync()?
                .join()?;
            let mime = stream.ContentType()?.to_string_lossy();
            let size = stream.Size()?.min(MAX_ART) as u32;
            let reader = DataReader::CreateDataReader(&stream)?;
            reader
                .LoadAsync(size)?
                .cast::<IAsyncOperation<u32>>()?
                .join()?;
            let mut buf = vec![0u8; size as usize];
            reader.ReadBytes(&mut buf)?;
            Ok((mime, buf))
        };
        read().map_err(|_| "No artwork".to_string())
    }
}

/// Starts watching the media sessions; `changed` gets the state at start and after every change.
pub fn start(changed: impl Fn(Media) + Send + 'static) -> Result<MediaControl, String> {
    let (tx, rx) = channel::<()>();
    let (ready_tx, ready_rx) = channel();
    std::thread::spawn(move || {
        let made = (|| -> windows::core::Result<MediaControl> {
            unsafe { CoInitializeEx(None, COINIT_MULTITHREADED).ok()? };
            let mgr = Manager::RequestAsync()?.join()?;
            let m = MediaControl(Arc::new(Inner {
                mgr,
                tx: tx.clone(),
                subscribed: Mutex::new(Vec::new()),
                names: Mutex::new(HashMap::new()),
            }));
            let (t1, t2) = (tx.clone(), tx.clone());
            m.0.mgr
                .SessionsChanged(&TypedEventHandler::new(move |_, _| {
                    let _ = t1.send(());
                    Ok(())
                }))?;
            m.0.mgr
                .CurrentSessionChanged(&TypedEventHandler::new(move |_, _| {
                    let _ = t2.send(());
                    Ok(())
                }))?;
            Ok(m)
        })();
        let m = match made {
            Ok(m) => m,
            Err(e) => {
                let _ = ready_tx.send(Err(e.to_string()));
                return;
            }
        };
        let _ = ready_tx.send(Ok(m.clone()));
        let mut last: Option<Media> = None;
        let mut publish = |m: &MediaControl| {
            let _ = m.resubscribe();
            if let Ok(state) = m.read()
                && last.as_ref() != Some(&state)
            {
                last = Some(state.clone());
                changed(state);
            }
        };
        publish(&m);
        while rx.recv().is_ok() {
            // A track change sends several events: read once they settle.
            while rx.recv_timeout(Duration::from_millis(80)).is_ok() {}
            publish(&m);
        }
    });
    ready_rx
        .recv_timeout(Duration::from_secs(15))
        .map_err(|_| "media sessions did not start".to_string())?
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn app_names() {
        assert_eq!(app_name_from_id("Spotify.exe"), "Spotify");
        assert_eq!(app_name_from_id("Chrome"), "Chrome");
        assert_eq!(app_name_from_id("msedge"), "Msedge");
        assert_eq!(
            app_name_from_id("SpotifyAB.SpotifyMusic_zpdnekdrzrea0!Spotify"),
            "Spotify"
        );
        assert_eq!(
            app_name_from_id(r"C:\Program Files\VideoLAN\VLC\vlc.exe"),
            "Vlc"
        );
        assert_eq!(app_name_from_id(""), "App");
    }

    #[test]
    fn art_changes_with_the_track() {
        let a = art_version("Spotify.exe", "One", "A");
        assert_eq!(a, art_version("Spotify.exe", "One", "A"));
        assert_ne!(a, art_version("Spotify.exe", "Two", "A"));
        assert_ne!(art_version("x", "ab", ""), art_version("x", "a", "b"));
        assert_eq!(a.len(), 16);
    }

    /// The real media session manager on this PC (or CI runner).
    #[test]
    fn reads_this_pc() {
        let (tx, rx) = channel();
        if let Ok(_m) = start(move |s| {
            let _ = tx.send(s);
        }) {
            let s = rx
                .recv_timeout(Duration::from_secs(10))
                .expect("a first state");
            assert!(
                s.sessions
                    .iter()
                    .all(|x| !x.id.is_empty() && !x.app.is_empty())
            );
        }
    }
}
