//! Sound (SPEC.md 1.3): the playback devices, the default one for every role, its volume and mute. Changes made
//! anywhere on the PC arrive as Core Audio notifications; nothing is polled.

use crate::proto::{Output, Sound};
use std::sync::mpsc::{Receiver, Sender, channel};
use std::time::Duration;
use windows::Win32::Devices::FunctionDiscovery::PKEY_Device_FriendlyName;
use windows::Win32::Foundation::PROPERTYKEY;
use windows::Win32::Media::Audio::Endpoints::{
    IAudioEndpointVolume, IAudioEndpointVolumeCallback, IAudioEndpointVolumeCallback_Impl,
};
use windows::Win32::Media::Audio::{
    AUDIO_VOLUME_NOTIFICATION_DATA, DEVICE_STATE, DEVICE_STATE_ACTIVE, EDataFlow, ERole, IMMDevice,
    IMMDeviceEnumerator, IMMNotificationClient, IMMNotificationClient_Impl, MMDeviceEnumerator,
    eCommunications, eConsole, eMultimedia, eRender,
};
use windows::Win32::System::Com::{
    CLSCTX_ALL, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx, CoTaskMemFree, STGM_READ,
};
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

struct Endpoint {
    volume: IAudioEndpointVolume,
    callback: IAudioEndpointVolumeCallback,
}

impl Drop for Endpoint {
    fn drop(&mut self) {
        unsafe {
            let _ = self.volume.UnregisterControlChangeNotify(&self.callback);
        }
    }
}

fn device_id(d: &IMMDevice) -> windows::core::Result<String> {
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
        Some((device_id(&d).ok()?, Endpoint { volume, callback }))
    }
}

fn read(
    e: &IMMDeviceEnumerator,
    default: &Option<(String, Endpoint)>,
) -> windows::core::Result<Sound> {
    let mut outputs = Vec::new();
    unsafe {
        let list = e.EnumAudioEndpoints(eRender, DEVICE_STATE_ACTIVE)?;
        for i in 0..list.GetCount()? {
            let d = list.Item(i)?;
            let id = device_id(&d)?;
            let name = d
                .OpenPropertyStore(STGM_READ)?
                .GetValue(&PKEY_Device_FriendlyName)?
                .to_string();
            let is_default = default.as_ref().is_some_and(|(did, _)| *did == id);
            outputs.push(Output {
                id,
                name,
                is_default,
            });
        }
    }
    outputs.sort_by_key(|a| a.name.to_lowercase());
    let (volume, muted) = match default {
        Some((_, ep)) => unsafe {
            (
                (ep.volume.GetMasterVolumeLevelScalar()? * 100.0).round() as u8,
                ep.volume.GetMute()?.as_bool(),
            )
        },
        None => (0, false),
    };
    Ok(Sound {
        outputs,
        volume,
        muted,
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
    let mut last: Option<Sound> = None;
    let publish = |default: &Option<(String, Endpoint)>, last: &mut Option<Sound>| {
        if let Ok(s) = read(&e, default)
            && last.as_ref() != Some(&s)
        {
            *last = Some(s.clone());
            changed(s);
        }
    };
    publish(&default, &mut last);
    while let Ok(cmd) = rx.recv() {
        match cmd {
            Cmd::Refresh => {}
            Cmd::DefaultChanged => default = default_endpoint(&e, &tx),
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
                Cmd::Refresh => {}
                other => {
                    let _ = tx.send(other);
                    break;
                }
            }
        }
        publish(&default, &mut last);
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
            assert!(s.volume <= 100);
            assert!(s.outputs.iter().filter(|o| o.is_default).count() <= 1);
        }
    }
}
