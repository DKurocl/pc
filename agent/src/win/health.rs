//! Read-only storage queries and System log summaries. Queried only when the owner opens or refreshes PC health.
use crate::health::{Drive, Event, Health};
use crate::history::{attr, data, element, unix};
use windows::Win32::Foundation::{CloseHandle, HANDLE};
use windows::Win32::Storage::FileSystem::{
    BusTypeNvme, CreateFileW, FILE_ATTRIBUTE_NORMAL, FILE_SHARE_READ, FILE_SHARE_WRITE,
    OPEN_EXISTING,
};
use windows::Win32::System::EventLog::{
    EVT_HANDLE, EvtClose, EvtNext, EvtQuery, EvtQueryChannelPath, EvtQueryReverseDirection,
};
use windows::Win32::System::IO::DeviceIoControl;
use windows::Win32::System::Ioctl::{
    IOCTL_STORAGE_PREDICT_FAILURE, IOCTL_STORAGE_QUERY_PROPERTY, NVMeDataTypeLogPage,
    ProtocolTypeNvme, STORAGE_PROTOCOL_SPECIFIC_DATA, StorageAdapterProtocolSpecificProperty,
    StorageDeviceProperty, StorageDeviceTemperatureProperty,
};
use windows::core::HSTRING;

fn query(h: HANDLE, code: u32, request: &[u32]) -> Option<Vec<u8>> {
    let mut out = vec![0u8; 4096];
    let mut size = 0;
    unsafe {
        DeviceIoControl(
            h,
            code,
            (!request.is_empty()).then_some(request.as_ptr().cast()),
            size_of_val(request) as u32,
            Some(out.as_mut_ptr().cast()),
            out.len() as u32,
            Some(&mut size),
            None,
        )
    }
    .ok()?;
    out.truncate(size as usize);
    Some(out)
}

fn word(bytes: &[u8], start: usize) -> Option<u32> {
    Some(u32::from_le_bytes(
        bytes.get(start..start + 4)?.try_into().ok()?,
    ))
}

fn celsius(t: i16) -> Option<i16> {
    (-60..=180).contains(&t).then_some(t)
}

// NVMe SMART / Health Information log page 02h. Do not forward serial numbers or raw vendor data.
fn smart(out: &[u8], drive: &mut Drive) -> Option<()> {
    let header = size_of::<STORAGE_PROTOCOL_SPECIFIC_DATA>();
    if word(out, 0)? as usize != 8 + header
        || word(out, 4)? as usize != 8 + header
        || word(out, 8)? != ProtocolTypeNvme.0 as u32
        || word(out, 12)? != NVMeDataTypeLogPage.0 as u32
    {
        return None;
    }
    let offset = word(out, 24)? as usize;
    if offset < header || word(out, 28)? < 512 {
        return None;
    }
    let start = 8usize.checked_add(offset)?;
    let log = out.get(start..start.checked_add(512)?)?;
    if log.iter().all(|b| *b == 0) || log.iter().all(|b| *b == u8::MAX) {
        return None;
    }
    let kelvin = u16::from_le_bytes([log[1], log[2]]);
    drive.warning = Some(log[0] != 0);
    drive.temperature = i16::try_from(kelvin).ok().and_then(|t| celsius(t - 273));
    drive.wear = Some(log[5]);
    drive.hours = u64::try_from(u128::from_le_bytes(log[128..144].try_into().ok()?)).ok();
    Some(())
}

fn read_drive(h: HANDLE, index: u32) -> Option<Drive> {
    let property = |id: i32| query(h, IOCTL_STORAGE_QUERY_PROPERTY, &[id as u32, 0, 0]);
    let desc = property(StorageDeviceProperty.0)?;
    // STORAGE_DEVICE_DESCRIPTOR, direct-access non-removable disks only.
    if *desc.get(8)? != 0 || *desc.get(10)? != 0 {
        return None;
    }
    let mut drive = Drive {
        index,
        ..Default::default()
    };
    let offset = word(&desc, 16)? as usize;
    if offset >= 36
        && let Some(raw) = desc.get(offset..)
    {
        drive.model = crate::sensors::c_name(raw).chars().take(100).collect();
    }
    if word(&desc, 28)? == BusTypeNvme.0 as u32 {
        let mut input = [0u32; 140];
        input[0] = StorageAdapterProtocolSpecificProperty.0 as u32;
        input[2] = ProtocolTypeNvme.0 as u32;
        input[3] = NVMeDataTypeLogPage.0 as u32;
        input[4] = 2;
        input[6] = size_of::<STORAGE_PROTOCOL_SPECIFIC_DATA>() as u32;
        input[7] = 512;
        if let Some(bytes) = query(h, IOCTL_STORAGE_QUERY_PROPERTY, &input) {
            smart(&bytes, &mut drive);
        }
    }
    if drive.warning.is_none()
        && let Some(raw) = query(h, IOCTL_STORAGE_PREDICT_FAILURE, &[])
        && raw.len() >= 516
    {
        drive.warning = word(&raw, 0).map(|status| status != 0);
    }
    // STORAGE_TEMPERATURE_DATA_DESCRIPTOR followed by the first STORAGE_TEMPERATURE_INFO.
    if drive.temperature.is_none()
        && let Some(raw) = property(StorageDeviceTemperatureProperty.0)
        && raw.len() >= 36
        && u16::from_le_bytes([raw[12], raw[13]]) > 0
    {
        drive.temperature = celsius(i16::from_le_bytes([raw[22], raw[23]]));
    }
    Some(drive)
}

fn drives() -> Vec<Drive> {
    (0..32)
        .filter_map(|index| {
            let path = HSTRING::from(format!(r"\\.\PhysicalDrive{index}"));
            let h = unsafe {
                CreateFileW(
                    &path,
                    0,
                    FILE_SHARE_READ | FILE_SHARE_WRITE,
                    None,
                    OPEN_EXISTING,
                    FILE_ATTRIBUTE_NORMAL,
                    None,
                )
            }
            .ok()?;
            let drive = read_drive(h, index);
            let _ = unsafe { CloseHandle(h) };
            drive
        })
        .collect()
}

fn details(xml: &str) -> Option<Event> {
    let source = attr(xml, "Provider", "Name")?.to_owned();
    let id = element(xml, "<EventID", "</EventID>")?
        .trim()
        .parse()
        .ok()?;
    let at = unix(attr(xml, "TimeCreated", "SystemTime")?)?;
    let reason = match id {
        1074 => data(xml, "param3").map(|s| s.chars().take(180).collect()),
        41 => Some("Windows restarted without a clean shutdown".into()),
        _ => None,
    };
    Some(Event {
        source,
        id,
        at,
        reason,
    })
}

fn latest(filter: &str) -> Option<Event> {
    let results = unsafe {
        EvtQuery(
            None,
            &HSTRING::from("System"),
            &HSTRING::from(filter),
            EvtQueryChannelPath.0 | EvtQueryReverseDirection.0,
        )
    }
    .ok()?;
    let mut handles = [0isize];
    let mut got = 0;
    let found = unsafe { EvtNext(results, &mut handles, 1500, 0, &mut got) }.is_ok();
    let _ = unsafe { EvtClose(results) };
    if !found || got == 0 {
        return None;
    }
    let h = EVT_HANDLE(handles[0]);
    let xml = super::history::render(h);
    let _ = unsafe { EvtClose(h) };
    details(&xml?)
}

pub fn read() -> Health {
    Health {
        drives: drives(),
        error: latest("*[System[(Level=1 or Level=2)]]"),
        shutdown: latest(
            "*[System[(Provider[@Name='User32'] and EventID=1074) or (Provider[@Name='Microsoft-Windows-Kernel-Power'] and EventID=41)]]",
        ),
        ..Default::default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn storage_reads_only_complete_reports() {
        let mut raw = vec![0u8; 560];
        for (i, n) in [(0, 48), (4, 48), (8, 3), (12, 2), (24, 40), (28, 512u32)] {
            raw[i..i + 4].copy_from_slice(&n.to_le_bytes());
        }
        let mut d = Drive::default();
        assert!(smart(&raw[..559], &mut d).is_none());
        assert!(smart(&raw, &mut d).is_none());
        assert_eq!(d.warning, None);
        raw[48] = 1;
        raw[49..51].copy_from_slice(&312u16.to_le_bytes());
        raw[53] = 17;
        raw[176] = 54;
        smart(&raw, &mut d).unwrap();
        assert_eq!(d.temperature, Some(39));
        assert_eq!(d.warning, Some(true));
        assert_eq!(d.wear, Some(17));
        assert_eq!(d.hours, Some(54));
        raw[24] = 16;
        assert!(smart(&raw, &mut d).is_none());
    }

    #[test]
    fn system_event_excludes_private_fields() {
        let xml = "<Provider Name='User32'/><EventID Qualifiers='0'>1074</EventID><TimeCreated SystemTime='2026-01-02T12:34:56Z'/><Data Name='param3'>Planned restart</Data><Data Name='param7'>owner</Data>";
        let event = details(xml).unwrap();
        assert_eq!(event.source, "User32");
        assert_eq!(event.id, 1074);
        assert_eq!(event.reason.as_deref(), Some("Planned restart"));
    }
}
