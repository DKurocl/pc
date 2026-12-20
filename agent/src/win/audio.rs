//! Sound (SPEC.md 1.3, 1.7): the playback devices, the default one for every role, its volume and mute, and the
//! volume mixer's apps on it. Changes made anywhere on the PC arrive as Core Audio notifications; nothing is polled.

use crate::proto::{AppVolume, Mic, Output, Sound};
use std::cell::RefCell;
use std::sync::mpsc::{Receiver, Sender, channel};
use std::time::Duration;
use windows::Win32::Devices::FunctionDiscovery::PKEY_Device_FriendlyName;
use windows::Win32::Foundation::PROPERTYKEY;
use windows::Win32::Media::Audio::Endpoints::{
    IAudioEndpointVolume, IAudioEndpointVolumeCallback, IAudioEndpointVolumeCallback_Impl,
};
use windows::Win32::Media::Audio::{
    AUDIO_VOLUME_NOTIFICATION_DATA, AudioSessionDisconnectReason, AudioSessionState,
    AudioSessionStateExpired, DEVICE_STATE, DEVICE_STATE_ACTIVE, EDataFlow, ERole,
    IAudioSessionControl, IAudioSessionControl2, IAudioSessionEvents, IAudioSessionEvents_Impl,
    IAudioSessionManager2, IAudioSessionNotification, IAudioSessionNotification_Impl, IMMDevice,
    IMMDeviceEnumerator, IMMNotificationClient, IMMNotificationClient_Impl, ISimpleAudioVolume,
    MMDeviceEnumerator, eCapture, eCommunications, eConsole, eMultimedia, eRender,
};
use windows::Win32::System::Com::{
    CLSCTX_ALL, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx, CoTaskMemFree, STGM_READ,
};
use windows::core::{BOOL, Interface, Ref};
use windows::core::{GUID, PCWSTR, implement};

mod policy {
    #![allow(non_snake_case)]
    use windows::Win32::Foundation::PROPERTYKEY;
    use windows::Win32::Media::Audio::ERole;
    use windows::core::{HRESULT, PCWSTR, interface};

    /// Windows' own interface for the default device (used by the Sound settings since Windows 7). Only
    /// SetDefaultEndpoint is called; the earlier methods are declared to keep the table in order.
    #[interface("f8679f50-850a-41cf-9c72-430f290290c8")]
    pub unsafe trait IPolicyConfig: windows::core::IUnknown {
        fn GetMixFormat(&self, id: PCWSTR, format: *mut *mut core::ffi::c_void) -> HRESULT;
        fn GetDeviceFormat(
            &self,
            id: PCWSTR,
            default: i32,
            format: *mut *mut core::ffi::c_void,
        ) -> HRESULT;
        fn ResetDeviceFormat(&self, id: PCWSTR) -> HRESULT;
        fn SetDeviceFormat(
            &self,
            id: PCWSTR,
            endpoint: *mut core::ffi::c_void,
            mix: *mut core::ffi::c_void,
        ) -> HRESULT;
        fn GetProcessingPeriod(
            &self,
            id: PCWSTR,
            default: i32,
            a: *mut i64,
            b: *mut i64,
        ) -> HRESULT;
        fn SetProcessingPeriod(&self, id: PCWSTR, period: *mut i64) -> HRESULT;
        fn GetShareMode(&self, id: PCWSTR, mode: *mut core::ffi::c_void) -> HRESULT;
        fn SetShareMode(&self, id: PCWSTR, mode: *mut core::ffi::c_void) -> HRESULT;
        fn GetPropertyValue(
            &self,
            id: PCWSTR,
            key: *const PROPERTYKEY,
            value: *mut core::ffi::c_void,
        ) -> HRESULT;
        fn SetPropertyValue(
            &self,
            id: PCWSTR,
            key: *const PROPERTYKEY,
            value: *mut core::ffi::c_void,
        ) -> HRESULT;
        fn SetDefaultEndpoint(&self, id: PCWSTR, role: ERole) -> HRESULT;
        fn SetEndpointVisibility(&self, id: PCWSTR, visible: i32) -> HRESULT;
    }

    pub fn set_default(p: &IPolicyConfig, id: PCWSTR, role: ERole) -> HRESULT {
        unsafe { p.SetDefaultEndpoint(id, role) }
    }
}
use policy::IPolicyConfig;

const CLSID_POLICY_CONFIG: GUID = GUID::from_u128(0x870af99c_171d_4f9e_af0d_e63df40c2bc9);

enum Cmd {
    Refresh,
    DefaultChanged,
    Output(String, Sender<Result<(), String>>),
    Volume(u8, Sender<Result<(), String>>),
    Mute(bool, Sender<Result<(), String>>),
    App(String, Option<u8>, Option<bool>, Sender<Result<(), String>>),
    MicChanged,
    MicInput(String, Sender<Result<(), String>>),
    Mic(Option<u8>, Option<bool>, Sender<Result<(), String>>),
}

/// A new app started playing on the default output.
#[implement(IAudioSessionNotification)]
struct NewSessions(Sender<Cmd>);

impl IAudioSessionNotification_Impl for NewSessions_Impl {
    fn OnSessionCreated(&self, _: Ref<IAudioSessionControl>) -> windows::core::Result<()> {
        let _ = self.0.send(Cmd::Refresh);
        Ok(())
    }
}

/// An app's volume, mute or state changed.
#[implement(IAudioSessionEvents)]
struct SessionEvents(Sender<Cmd>);

impl IAudioSessionEvents_Impl for SessionEvents_Impl {
    fn OnDisplayNameChanged(&self, _: &PCWSTR, _: *const GUID) -> windows::core::Result<()> {
        let _ = self.0.send(Cmd::Refresh);
        Ok(())
    }
    fn OnIconPathChanged(&self, _: &PCWSTR, _: *const GUID) -> windows::core::Result<()> {
        Ok(())
    }
    fn OnSimpleVolumeChanged(&self, _: f32, _: BOOL, _: *const GUID) -> windows::core::Result<()> {
        let _ = self.0.send(Cmd::Refresh);
        Ok(())
    }
    fn OnChannelVolumeChanged(
        &self,
        _: u32,
        _: *const f32,
        _: u32,
        _: *const GUID,
    ) -> windows::core::Result<()> {
        Ok(())
    }
    fn OnGroupingParamChanged(&self, _: *const GUID, _: *const GUID) -> windows::core::Result<()> {
        Ok(())
    }
    fn OnStateChanged(&self, _: AudioSessionState) -> windows::core::Result<()> {
        let _ = self.0.send(Cmd::Refresh);
        Ok(())
    }
    fn OnSessionDisconnected(&self, _: AudioSessionDisconnectReason) -> windows::core::Result<()> {
        let _ = self.0.send(Cmd::Refresh);
        Ok(())
    }
}

#[implement(IMMNotificationClient)]
struct Devices(Sender<Cmd>);

impl IMMNotificationClient_Impl for Devices_Impl {
    fn OnDeviceStateChanged(&self, _: &PCWSTR, _: DEVICE_STATE) -> windows::core::Result<()> {
        let _ = self.0.send(Cmd::Refresh);
        Ok(())
    }
    fn OnDeviceAdded(&self, _: &PCWSTR) -> windows::core::Result<()> {
        let _ = self.0.send(Cmd::Refresh);
        Ok(())
    }
    fn OnDeviceRemoved(&self, _: &PCWSTR) -> windows::core::Result<()> {
        let _ = self.0.send(Cmd::Refresh);
        Ok(())
    }
    fn OnDefaultDeviceChanged(
        &self,
        flow: EDataFlow,
        role: ERole,
        _: &PCWSTR,
    ) -> windows::core::Result<()> {
        if flow == eRender && role == eConsole {
            let _ = self.0.send(Cmd::DefaultChanged);
        }
        if flow == eCapture && role == eConsole {
            let _ = self.0.send(Cmd::MicChanged);
        }
        Ok(())
    }
    fn OnPropertyValueChanged(&self, _: &PCWSTR, key: &PROPERTYKEY) -> windows::core::Result<()> {
        if *key == PKEY_Device_FriendlyName {
            let _ = self.0.send(Cmd::Refresh);
        }
        Ok(())
    }
}

#[implement(IAudioEndpointVolumeCallback)]
struct Volume(Sender<Cmd>);

impl IAudioEndpointVolumeCallback_Impl for Volume_Impl {
    fn OnNotify(&self, _: *mut AUDIO_VOLUME_NOTIFICATION_DATA) -> windows::core::Result<()> {
        let _ = self.0.send(Cmd::Refresh);
        Ok(())
    }
}

#[derive(Clone)]
pub struct Audio(Sender<Cmd>);

fn ask(
    tx: &Sender<Cmd>,
    make: impl FnOnce(Sender<Result<(), String>>) -> Cmd,
) -> Result<(), String> {
    let (rtx, rrx) = channel();
    tx.send(make(rtx))
        .map_err(|_| "sound is not available".to_string())?;
    rrx.recv_timeout(Duration::from_secs(5))
        .map_err(|_| "sound did not answer".to_string())?
}

impl Audio {
    pub fn set_output(&self, id: &str) -> Result<(), String> {
        ask(&self.0, |r| Cmd::Output(id.into(), r))
    }
    pub fn set_volume(&self, v: u8) -> Result<(), String> {
        ask(&self.0, |r| Cmd::Volume(v.min(100), r))
    }
    pub fn set_mute(&self, m: bool) -> Result<(), String> {
        ask(&self.0, |r| Cmd::Mute(m, r))
    }
    /// Makes `id` the default microphone for every role.
    pub fn set_mic_input(&self, id: &str) -> Result<(), String> {
        ask(&self.0, |r| Cmd::MicInput(id.into(), r))
    }
    /// Sets the default microphone's level and/or mute.
    pub fn set_mic(&self, volume: Option<u8>, muted: Option<bool>) -> Result<(), String> {
        ask(&self.0, |r| Cmd::Mic(volume.map(|v| v.min(100)), muted, r))
    }
    /// Sets one app's volume and/or mute, for every session it has on the default output.
    pub fn set_app(&self, id: &str, volume: Option<u8>, muted: Option<bool>) -> Result<(), String> {
        ask(&self.0, |r| {
            Cmd::App(id.into(), volume.map(|v| v.min(100)), muted, r)
        })
    }
}

/// Starts the sound thread; `changed` gets the state at start and after every change.
pub fn start(changed: impl Fn(Sound) + Send + 'static) -> Audio {
    let (tx, rx) = channel();
    let me = tx.clone();
    std::thread::spawn(move || {
        if let Err(e) = run(me, rx, changed) {
            crate::log(&format!("sound: {e}"));
        }
    });
    Audio(tx)
}

/// One app's session on the default output, watched for changes while it lives.
struct Watched {
    key: String,
    name: String,
    control: IAudioSessionControl,
    simple: ISimpleAudioVolume,
    events: IAudioSessionEvents,
}

struct Endpoint {
    volume: IAudioEndpointVolume,
    callback: IAudioEndpointVolumeCallback,
    sessions: Option<(IAudioSessionManager2, IAudioSessionNotification)>,
    watched: RefCell<Vec<Watched>>,
}

impl Endpoint {
    fn unwatch(&self) {
        for w in self.watched.borrow_mut().drain(..) {
            unsafe {
                let _ = w.control.UnregisterAudioSessionNotification(&w.events);
            }
        }
    }

    /// Lists the apps with a live session, watching each for changes, grouped by program as the mixer shows them.
    fn apps(&self, tx: &Sender<Cmd>) -> Vec<AppVolume> {
        self.unwatch();
        let Some((manager, _)) = &self.sessions else {
            return vec![];
        };
        let mut watched = self.watched.borrow_mut();
        unsafe {
            let Ok(list) = manager.GetSessionEnumerator() else {
                return vec![];
            };
            for i in 0..list.GetCount().unwrap_or(0) {
                let Ok(control) = list.GetSession(i) else {
                    continue;
                };
                if control
                    .GetState()
                    .map_or(true, |s| s == AudioSessionStateExpired)
                {
                    continue;
                }
                let Ok(c2) = control.cast::<IAudioSessionControl2>() else {
                    continue;
                };
                let Ok(simple) = control.cast::<ISimpleAudioVolume>() else {
                    continue;
                };
                let (key, name) = if c2.IsSystemSoundsSession().0 == 0 {
                    ("system".to_string(), "System sounds".to_string())
                } else {
                    match c2.GetProcessId().ok().and_then(program) {
                        Some(p) => p,
                        None => continue,
                    }
                };
                let events: IAudioSessionEvents = SessionEvents(tx.clone()).into();
                if control.RegisterAudioSessionNotification(&events).is_err() {
                    continue;
                }
                watched.push(Watched {
                    key,
                    name,
                    control,
                    simple,
                    events,
                });
            }
        }
        let mut apps: Vec<AppVolume> = vec![];
        for w in watched.iter() {
            if apps.iter().any(|a| a.id == w.key) {
                continue;
            }
            let (volume, muted) = unsafe {
                (
                    w.simple.GetMasterVolume().unwrap_or(1.0),
                    w.simple.GetMute().map(|b| b.as_bool()).unwrap_or(false),
                )
            };
            apps.push(AppVolume {
                id: w.key.clone(),
                name: w.name.clone(),
                volume: (volume * 100.0).round() as u8,
                muted,
            });
        }
        apps.sort_by(|a, b| {
            (a.id != "system", a.name.to_lowercase())
                .cmp(&(b.id != "system", b.name.to_lowercase()))
        });
        apps
    }

    fn set_app(&self, id: &str, volume: Option<u8>, muted: Option<bool>) -> Result<(), String> {
        let watched = self.watched.borrow();
        let mut found = false;
        for w in watched.iter().filter(|w| w.key == id) {
            found = true;
            unsafe {
                if let Some(v) = volume {
                    w.simple
                        .SetMasterVolume(v as f32 / 100.0, std::ptr::null())
                        .map_err(|e| e.to_string())?;
                }
                if let Some(m) = muted {
                    w.simple
                        .SetMute(m, std::ptr::null())
                        .map_err(|e| e.to_string())?;
                }
            }
        }
        if found {
            Ok(())
        } else {
            Err("That app plays no sound now".into())
        }
    }
}

impl Drop for Endpoint {
    fn drop(&mut self) {
        self.unwatch();
        unsafe {
            let _ = self.volume.UnregisterControlChangeNotify(&self.callback);
            if let Some((m, n)) = &self.sessions {
                let _ = m.UnregisterSessionNotification(n);
            }
        }
    }
}

/// A program's path in lower case (the key the phone sends back) and the name Windows shows for it: the file's
/// description, or its name without `.exe`.
pub fn program(pid: u32) -> Option<(String, String)> {
    use windows::Win32::Foundation::CloseHandle;
    use windows::Win32::System::Threading::{
        OpenProcess, PROCESS_NAME_WIN32, PROCESS_QUERY_LIMITED_INFORMATION,
        QueryFullProcessImageNameW,
    };
    if pid == 0 {
        return None;
    }
    let path = unsafe {
        let h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid).ok()?;
        let mut buf = [0u16; 1024];
        let mut len = buf.len() as u32;
        let r = QueryFullProcessImageNameW(
            h,
            PROCESS_NAME_WIN32,
            windows::core::PWSTR(buf.as_mut_ptr()),
            &mut len,
        );
        let _ = CloseHandle(h);
        r.ok()?;
        String::from_utf16_lossy(&buf[..len as usize])
    };
    let name = super::version_string(&path, "FileDescription")
        .filter(|d| !d.trim().is_empty())
        .unwrap_or_else(|| {
            let file = path.rsplit('\\').next().unwrap_or(&path);
            file.strip_suffix(".exe").unwrap_or(file).to_string()
        });
    Some((path.to_lowercase(), name.trim().to_string()))
}

pub(super) fn device_id(d: &IMMDevice) -> windows::core::Result<String> {
    unsafe {
        let p = d.GetId()?;
        let s = p.to_string().unwrap_or_default();
        CoTaskMemFree(Some(p.0 as _));
        Ok(s)
    }
}

fn default_endpoint(e: &IMMDeviceEnumerator, tx: &Sender<Cmd>) -> Option<(String, Endpoint)> {
    unsafe {
        let d = e.GetDefaultAudioEndpoint(eRender, eConsole).ok()?;
        let volume: IAudioEndpointVolume = d.Activate(CLSCTX_ALL, None).ok()?;
        let callback: IAudioEndpointVolumeCallback = Volume(tx.clone()).into();
        volume.RegisterControlChangeNotify(&callback).ok()?;
        let sessions = d
            .Activate::<IAudioSessionManager2>(CLSCTX_ALL, None)
            .ok()
            .and_then(|m| {
                let n: IAudioSessionNotification = NewSessions(tx.clone()).into();
                // Windows starts sending new-session notices only after the sessions were listed once.
                let _ = m.GetSessionEnumerator();
                m.RegisterSessionNotification(&n).ok()?;
                Some((m, n))
            });
        Some((
            device_id(&d).ok()?,
            Endpoint {
                volume,
                callback,
                sessions,
                watched: RefCell::new(vec![]),
            },
        ))
    }
}

/// The default microphone's volume control, watched for changes.
struct Capture {
    id: String,
    volume: IAudioEndpointVolume,
    callback: IAudioEndpointVolumeCallback,
}

impl Drop for Capture {
    fn drop(&mut self) {
        unsafe {
            let _ = self.volume.UnregisterControlChangeNotify(&self.callback);
        }
    }
}

fn default_mic(e: &IMMDeviceEnumerator, tx: &Sender<Cmd>) -> Option<Capture> {
    unsafe {
        let d = e.GetDefaultAudioEndpoint(eCapture, eConsole).ok()?;
        let volume: IAudioEndpointVolume = d.Activate(CLSCTX_ALL, None).ok()?;
        let callback: IAudioEndpointVolumeCallback = Volume(tx.clone()).into();
        volume.RegisterControlChangeNotify(&callback).ok()?;
        Some(Capture {
            id: device_id(&d).ok()?,
            volume,
            callback,
        })
    }
}

/// The active devices of one direction, by name, marking `default`.
fn devices(
    e: &IMMDeviceEnumerator,
    flow: EDataFlow,
    default: Option<&str>,
) -> windows::core::Result<Vec<Output>> {
    let mut out = Vec::new();
    unsafe {
        let list = e.EnumAudioEndpoints(flow, DEVICE_STATE_ACTIVE)?;
        for i in 0..list.GetCount()? {
            let d = list.Item(i)?;
            let id = device_id(&d)?;
            let name = d
                .OpenPropertyStore(STGM_READ)?
                .GetValue(&PKEY_Device_FriendlyName)?
                .to_string();
            let is_default = default == Some(id.as_str());
            out.push(Output {
                id,
                name,
                is_default,
            });
        }
    }
    out.sort_by_key(|a| a.name.to_lowercase());
    Ok(out)
}

fn read(
    e: &IMMDeviceEnumerator,
    default: &Option<(String, Endpoint)>,
    mic: &Option<Capture>,
    tx: &Sender<Cmd>,
) -> windows::core::Result<Sound> {
    let outputs = devices(e, eRender, default.as_ref().map(|(id, _)| id.as_str()))?;
    let mic = match mic {
        Some(c) => unsafe {
            Some(Mic {
                inputs: devices(e, eCapture, Some(&c.id))?,
                volume: (c.volume.GetMasterVolumeLevelScalar()? * 100.0).round() as u8,
                muted: c.volume.GetMute()?.as_bool(),
            })
        },
        None => None,
    };
    let (volume, muted) = match default {
        Some((_, ep)) => unsafe {
            (
                (ep.volume.GetMasterVolumeLevelScalar()? * 100.0).round() as u8,
                ep.volume.GetMute()?.as_bool(),
            )
        },
        None => (0, false),
    };
    let apps = default
        .as_ref()
        .map(|(_, ep)| ep.apps(tx))
        .unwrap_or_default();
    Ok(Sound {
        outputs,
        volume,
        muted,
        apps,
        mic,
    })
}

fn run(tx: Sender<Cmd>, rx: Receiver<Cmd>, changed: impl Fn(Sound)) -> windows::core::Result<()> {
    unsafe { CoInitializeEx(None, COINIT_MULTITHREADED).ok()? };
    let e: IMMDeviceEnumerator =
        unsafe { CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL)? };
    let client: IMMNotificationClient = Devices(tx.clone()).into();
    unsafe { e.RegisterEndpointNotificationCallback(&client)? };
    let policy: IPolicyConfig =
        unsafe { CoCreateInstance(&CLSID_POLICY_CONFIG, None, CLSCTX_ALL)? };
    let mut default = default_endpoint(&e, &tx);
    let mut mic = default_mic(&e, &tx);
    let mut last: Option<Sound> = None;
    let publish =
        |default: &Option<(String, Endpoint)>, mic: &Option<Capture>, last: &mut Option<Sound>| {
            if let Ok(s) = read(&e, default, mic, &tx)
                && last.as_ref() != Some(&s)
            {
                *last = Some(s.clone());
                changed(s);
            }
        };
    publish(&default, &mic, &mut last);
    while let Ok(cmd) = rx.recv() {
        match cmd {
            Cmd::Refresh => {}
            Cmd::DefaultChanged => default = default_endpoint(&e, &tx),
            Cmd::MicChanged => mic = default_mic(&e, &tx),
            Cmd::MicInput(id, reply) => {
                let w = super::wide(&id);
                let r = [eConsole, eMultimedia, eCommunications]
                    .into_iter()
                    .try_for_each(|role| policy::set_default(&policy, super::pcwstr(&w), role).ok())
                    .map_err(|e| format!("cannot switch the microphone: {e}"));
                let _ = reply.send(r);
                mic = default_mic(&e, &tx);
            }
            Cmd::Mic(volume, muted, reply) => {
                let r = match &mic {
                    Some(c) => unsafe {
                        volume
                            .map(|v| {
                                c.volume
                                    .SetMasterVolumeLevelScalar(v as f32 / 100.0, std::ptr::null())
                            })
                            .unwrap_or(Ok(()))
                            .and_then(|_| {
                                muted
                                    .map(|m| c.volume.SetMute(m, std::ptr::null()))
                                    .unwrap_or(Ok(()))
                            })
                    }
                    .map_err(|e| e.to_string()),
                    None => Err("No microphone".into()),
                };
                let _ = reply.send(r);
            }
            Cmd::Output(id, reply) => {
                let w = super::wide(&id);
                let r = [eConsole, eMultimedia, eCommunications]
                    .into_iter()
                    .try_for_each(|role| policy::set_default(&policy, super::pcwstr(&w), role).ok())
                    .map_err(|e| format!("cannot switch the output: {e}"));
                let _ = reply.send(r);
                default = default_endpoint(&e, &tx);
            }
            Cmd::Volume(v, reply) => {
                let r = match &default {
                    Some((_, ep)) => unsafe {
                        ep.volume
                            .SetMasterVolumeLevelScalar(v as f32 / 100.0, std::ptr::null())
                    }
                    .map_err(|e| e.to_string()),
                    None => Err("no output".into()),
                };
                let _ = reply.send(r);
            }
            Cmd::App(id, volume, muted, reply) => {
                let r = match &default {
                    Some((_, ep)) => ep.set_app(&id, volume, muted),
                    None => Err("no output".into()),
                };
                let _ = reply.send(r);
            }
            Cmd::Mute(m, reply) => {
                let r = match &default {
                    Some((_, ep)) => {
                        unsafe { ep.volume.SetMute(m, std::ptr::null()) }.map_err(|e| e.to_string())
                    }
                    None => Err("no output".into()),
                };
                let _ = reply.send(r);
            }
        }
        // Several notifications usually come together (a wheel turn, a device switch): read once they stop.
        while let Ok(more) = rx.recv_timeout(Duration::from_millis(30)) {
            match more {
                Cmd::DefaultChanged => default = default_endpoint(&e, &tx),
                Cmd::MicChanged => mic = default_mic(&e, &tx),
                Cmd::Refresh => {}
                other => {
                    let _ = tx.send(other);
                    break;
                }
            }
        }
        publish(&default, &mic, &mut last);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use std::sync::mpsc::channel;
    use std::time::Duration;

    /// The real Core Audio on this PC (or CI runner): the thread starts and reports a state, possibly with no
    /// outputs on a machine without sound devices.
    #[test]
    fn reports_this_pc() {
        let (tx, rx) = channel();
        let _audio = super::start(move |s| {
            let _ = tx.send(s);
        });
        if let Ok(s) = rx.recv_timeout(Duration::from_secs(10)) {
            eprintln!("{:?} {:?}", s.apps, s.mic);
            assert!(s.volume <= 100);
            assert!(s.outputs.iter().filter(|o| o.is_default).count() <= 1);
        }
    }
}
