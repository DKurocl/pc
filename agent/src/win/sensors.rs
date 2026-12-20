//! Monitoring on Windows (SPEC.md 1.10), read in the service so it works at the sign-in screen too: CPU times,
//! memory, fixed disks, the physical adapters' byte counters, the NVIDIA GPU through NVML (the driver's public
//! library), and devices' charge as Windows' Bluetooth stack reports it. Nothing here runs unless a phone listens.

use super::{pcwstr, wide};
use crate::proto::{Battery, Disk, Gpu, Info};
use crate::sensors::{Sample, c_name, windows_name};
use windows::Win32::Devices::DeviceAndDriverInstallation::{
    CM_GETIDLIST_FILTER_PRESENT, CM_Get_DevNode_PropertyW, CM_Get_Device_ID_List_SizeW,
    CM_Get_Device_ID_ListW, CM_LOCATE_DEVNODE_NORMAL, CM_Locate_DevNodeW, CR_SUCCESS,
};
use windows::Win32::Devices::Properties::{DEVPKEY_Device_FriendlyName, DEVPKEY_NAME, DEVPROPTYPE};
use windows::Win32::Foundation::{DEVPROPKEY, ERROR_SUCCESS, FILETIME, FreeLibrary, HMODULE};
use windows::Win32::NetworkManagement::IpHelper::{
    FreeMibTable, GetIfTable2, IF_TYPE_ETHERNET_CSMACD, IF_TYPE_IEEE80211, MIB_IF_TABLE2,
};
use windows::Win32::NetworkManagement::Ndis::IfOperStatusUp;
use windows::Win32::Storage::FileSystem::{
    GetDiskFreeSpaceExW, GetDriveTypeW, GetLogicalDriveStringsW, GetVolumeInformationW,
};
use windows::Win32::System::LibraryLoader::{
    GetProcAddress, LOAD_LIBRARY_SEARCH_SYSTEM32, LoadLibraryExW,
};
use windows::Win32::System::Registry::{
    HKEY_LOCAL_MACHINE, RRF_RT_REG_DWORD, RRF_RT_REG_SZ, RegGetValueW,
};
use windows::Win32::System::SystemInformation::{
    GetTickCount64, GlobalMemoryStatusEx, MEMORYSTATUSEX,
};
use windows::Win32::System::Threading::GetSystemTimes;
use windows::core::{GUID, PCSTR, PCWSTR};

/// The charge Windows reads from Bluetooth devices (the Bluetooth settings page shows the same).
const DEVPKEY_BATTERY: DEVPROPKEY = DEVPROPKEY {
    fmtid: GUID::from_u128(0x104ea319_6ee2_4701_bd47_8ddbf425bbe5),
    pid: 2,
};

fn ft(f: FILETIME) -> u64 {
    (f.dwHighDateTime as u64) << 32 | f.dwLowDateTime as u64
}

fn disks() -> Vec<Disk> {
    let mut buf = [0u16; 512];
    let n = unsafe { GetLogicalDriveStringsW(Some(&mut buf)) } as usize;
    let mut out = vec![];
    for root in buf[..n.min(buf.len())]
        .split(|&c| c == 0)
        .filter(|r| !r.is_empty())
    {
        let mut z = root.to_vec();
        z.push(0);
        let p = PCWSTR(z.as_ptr());
        // DRIVE_FIXED: internal disks, not card readers, optical drives or network shares.
        if unsafe { GetDriveTypeW(p) } != 3 {
            continue;
        }
        let (mut free, mut total) = (0u64, 0u64);
        if unsafe { GetDiskFreeSpaceExW(p, None, Some(&mut total), Some(&mut free)) }.is_err() {
            continue;
        }
        let mut label = [0u16; 64];
        let _ = unsafe { GetVolumeInformationW(p, Some(&mut label), None, None, None, None) };
        let label =
            String::from_utf16_lossy(&label[..label.iter().position(|&c| c == 0).unwrap_or(0)]);
        let name = String::from_utf16_lossy(root)
            .trim_end_matches('\\')
            .to_string();
        out.push(Disk {
            name,
            label,
            used: total.saturating_sub(free),
            total,
        });
    }
    out
}

fn network() -> (u64, u64) {
    let mut t: *mut MIB_IF_TABLE2 = std::ptr::null_mut();
    if unsafe { GetIfTable2(&mut t) } != ERROR_SUCCESS || t.is_null() {
        return (0, 0);
    }
    let (mut i, mut o) = (0u64, 0u64);
    unsafe {
        let n = (*t).NumEntries as usize;
        let rows = std::slice::from_raw_parts((*t).Table.as_ptr(), n);
        for r in rows {
            // Bit 0: a hardware adapter, so Tailscale and Hyper-V's virtual ones are not counted twice.
            let hardware = r.InterfaceAndOperStatusFlags._bitfield & 1 != 0;
            if hardware
                && r.OperStatus == IfOperStatusUp
                && (r.Type == IF_TYPE_ETHERNET_CSMACD || r.Type == IF_TYPE_IEEE80211)
            {
                i += r.InOctets;
                o += r.OutOctets;
            }
        }
        FreeMibTable(t as _);
    }
    (i, o)
}

fn dev_string(inst: u32, key: &DEVPROPKEY) -> Option<String> {
    let mut ty = DEVPROPTYPE(0);
    let mut buf = [0u16; 256];
    let mut len = (buf.len() * 2) as u32;
    let r = unsafe {
        CM_Get_DevNode_PropertyW(inst, key, &mut ty, Some(buf.as_mut_ptr() as _), &mut len, 0)
    };
    (r == CR_SUCCESS).then(|| {
        let s = &buf[..(len as usize / 2).min(buf.len())];
        String::from_utf16_lossy(&s[..s.iter().position(|&c| c == 0).unwrap_or(s.len())])
    })
}

fn batteries() -> Vec<Battery> {
    let mut len = 0u32;
    if unsafe { CM_Get_Device_ID_List_SizeW(&mut len, PCWSTR::null(), CM_GETIDLIST_FILTER_PRESENT) }
        != CR_SUCCESS
    {
        return vec![];
    }
    let mut ids = vec![0u16; len as usize];
    if unsafe { CM_Get_Device_ID_ListW(PCWSTR::null(), &mut ids, CM_GETIDLIST_FILTER_PRESENT) }
        != CR_SUCCESS
    {
        return vec![];
    }
    let mut out: Vec<Battery> = vec![];
    for id in ids.split(|&c| c == 0).filter(|s| !s.is_empty()) {
        let mut z = id.to_vec();
        z.push(0);
        let mut inst = 0u32;
        if unsafe { CM_Locate_DevNodeW(&mut inst, PCWSTR(z.as_ptr()), CM_LOCATE_DEVNODE_NORMAL) }
            != CR_SUCCESS
        {
            continue;
        }
        let mut ty = DEVPROPTYPE(0);
        let mut level = 0u8;
        let mut n = 1u32;
        let r = unsafe {
            CM_Get_DevNode_PropertyW(inst, &DEVPKEY_BATTERY, &mut ty, Some(&mut level), &mut n, 0)
        };
        if r != CR_SUCCESS || n != 1 || level > 100 {
            continue;
        }
        let name = dev_string(inst, &DEVPKEY_Device_FriendlyName)
            .or_else(|| dev_string(inst, &DEVPKEY_NAME))
            .unwrap_or_else(|| "Device".into());
        // One device shows up as several nodes (its hands-free and audio parts): list it once.
        if !out.iter().any(|b| b.name == name) {
            out.push(Battery { name, level });
        }
    }
    out.sort_by_key(|b| b.name.to_lowercase());
    out
}

// ---- NVML ----

#[repr(C)]
#[derive(Default)]
struct NvUtil {
    gpu: u32,
    memory: u32,
}

#[repr(C)]
#[derive(Default)]
struct NvMemory {
    total: u64,
    free: u64,
    used: u64,
}

type Dev = *mut core::ffi::c_void;

/// NVIDIA's management library, loaded from System32 (the driver puts it there) while monitoring runs.
pub struct Nvml {
    lib: HMODULE,
    dev: Dev,
    name: String,
    util: unsafe extern "C" fn(Dev, *mut NvUtil) -> i32,
    temp: unsafe extern "C" fn(Dev, u32, *mut u32) -> i32,
    mem: unsafe extern "C" fn(Dev, *mut NvMemory) -> i32,
    shutdown: unsafe extern "C" fn() -> i32,
}

// The handles are used from the one monitoring thread only; NVML itself is thread-safe.
unsafe impl Send for Nvml {}

impl Nvml {
    pub fn open() -> Option<Nvml> {
        unsafe {
            let lib = LoadLibraryExW(
                windows::core::w!("nvml.dll"),
                None,
                LOAD_LIBRARY_SEARCH_SYSTEM32,
            )
            .ok()?;
            let f = |n: &[u8]| GetProcAddress(lib, PCSTR(n.as_ptr()));
            let found = (|| {
                let init: unsafe extern "C" fn() -> i32 = std::mem::transmute(f(b"nvmlInit_v2\0")?);
                let by_index: unsafe extern "C" fn(u32, *mut Dev) -> i32 =
                    std::mem::transmute(f(b"nvmlDeviceGetHandleByIndex_v2\0")?);
                let get_name: unsafe extern "C" fn(Dev, *mut u8, u32) -> i32 =
                    std::mem::transmute(f(b"nvmlDeviceGetName\0")?);
                let util: unsafe extern "C" fn(Dev, *mut NvUtil) -> i32 =
                    std::mem::transmute(f(b"nvmlDeviceGetUtilizationRates\0")?);
                let temp: unsafe extern "C" fn(Dev, u32, *mut u32) -> i32 =
                    std::mem::transmute(f(b"nvmlDeviceGetTemperature\0")?);
                let mem: unsafe extern "C" fn(Dev, *mut NvMemory) -> i32 =
                    std::mem::transmute(f(b"nvmlDeviceGetMemoryInfo\0")?);
                let shutdown: unsafe extern "C" fn() -> i32 =
                    std::mem::transmute(f(b"nvmlShutdown\0")?);
                if init() != 0 {
                    return None;
                }
                let mut dev: Dev = std::ptr::null_mut();
                let mut name = [0u8; 96];
                if by_index(0, &mut dev) != 0 || get_name(dev, name.as_mut_ptr(), 96) != 0 {
                    shutdown();
                    return None;
                }
                Some(Nvml {
                    lib,
                    dev,
                    name: c_name(&name),
                    util,
                    temp,
                    mem,
                    shutdown,
                })
            })();
            if found.is_none() {
                let _ = FreeLibrary(lib);
            }
            found
        }
    }

    fn counter(&self, name: &'static [u8]) -> Option<u32> {
        unsafe {
            let read: unsafe extern "C" fn(Dev, *mut u32) -> i32 =
                std::mem::transmute(GetProcAddress(self.lib, PCSTR(name.as_ptr()))?);
            let mut value = 0;
            (read(self.dev, &mut value) == 0).then_some(value)
        }
    }

    fn thermal_limit(&self) -> Option<bool> {
        unsafe {
            let read: unsafe extern "C" fn(Dev, *mut u64) -> i32 = std::mem::transmute(
                GetProcAddress(
                    self.lib,
                    windows::core::s!("nvmlDeviceGetCurrentClocksEventReasons"),
                )
                .or_else(|| {
                    GetProcAddress(
                        self.lib,
                        windows::core::s!("nvmlDeviceGetCurrentClocksThrottleReasons"),
                    )
                })?,
            );
            let mut mask = 0;
            // NVML software and hardware thermal slowdown bits.
            (read(self.dev, &mut mask) == 0).then_some(mask & (0x20 | 0x40) != 0)
        }
    }

    pub fn read(&self) -> Option<Gpu> {
        let (mut u, mut t, mut m) = (NvUtil::default(), 0u32, NvMemory::default());
        unsafe {
            if (self.util)(self.dev, &mut u) != 0
                || (self.temp)(self.dev, 0, &mut t) != 0
                || (self.mem)(self.dev, &mut m) != 0
            {
                return None;
            }
        }
        Some(Gpu {
            name: self.name.clone(),
            load: u.gpu.min(100) as u8,
            temp: t.min(255) as u8,
            vram_used: m.used,
            vram_total: m.total,
            fan: self.counter(b"nvmlDeviceGetFanSpeed\0"),
            milliwatts: self.counter(b"nvmlDeviceGetPowerUsage\0"),
            throttled: self.thermal_limit(),
        })
    }
}

impl Drop for Nvml {
    fn drop(&mut self) {
        unsafe {
            (self.shutdown)();
            let _ = FreeLibrary(self.lib);
        }
    }
}

fn mains() -> Option<bool> {
    use windows::Win32::System::Power::{GetSystemPowerStatus, SYSTEM_POWER_STATUS};
    let mut status = SYSTEM_POWER_STATUS::default();
    unsafe { GetSystemPowerStatus(&mut status) }.ok()?;
    match status.ACLineStatus {
        0 => Some(false),
        1 => Some(true),
        _ => None,
    }
}

/// One reading. Batteries are slow to list, so the caller asks for them only every few readings.
pub fn sample(nvml: Option<&Nvml>, with_batteries: bool) -> Sample {
    let (mut idle, mut kernel, mut user) = (
        FILETIME::default(),
        FILETIME::default(),
        FILETIME::default(),
    );
    let _ = unsafe { GetSystemTimes(Some(&mut idle), Some(&mut kernel), Some(&mut user)) };
    let mut mem = MEMORYSTATUSEX {
        dwLength: size_of::<MEMORYSTATUSEX>() as u32,
        ..Default::default()
    };
    let _ = unsafe { GlobalMemoryStatusEx(&mut mem) };
    let (net_in, net_out) = network();
    Sample {
        tick_ms: unsafe { GetTickCount64() },
        idle: ft(idle),
        kernel: ft(kernel),
        user: ft(user),
        mem_total: mem.ullTotalPhys,
        mem_avail: mem.ullAvailPhys,
        net_in,
        net_out,
        disks: disks(),
        gpu: nvml.and_then(Nvml::read),
        batteries: if with_batteries { batteries() } else { vec![] },
        mains: mains(),
        update_restart: if with_batteries {
            super::updates::restart_required()
        } else {
            None
        },
    }
}

pub(crate) fn reg_string(key: &str, name: &str) -> String {
    let (k, n) = (wide(key), wide(name));
    let mut buf = [0u16; 256];
    let mut len = (buf.len() * 2) as u32;
    let r = unsafe {
        RegGetValueW(
            HKEY_LOCAL_MACHINE,
            pcwstr(&k),
            pcwstr(&n),
            RRF_RT_REG_SZ,
            None,
            Some(buf.as_mut_ptr() as _),
            Some(&mut len),
        )
    };
    if r != ERROR_SUCCESS {
        return String::new();
    }
    let s = &buf[..(len as usize / 2).min(buf.len())];
    String::from_utf16_lossy(&s[..s.iter().position(|&c| c == 0).unwrap_or(s.len())])
        .trim()
        .to_string()
}

fn reg_dword(key: &str, name: &str) -> u32 {
    let (k, n) = (wide(key), wide(name));
    let mut v = 0u32;
    let mut len = 4u32;
    let _ = unsafe {
        RegGetValueW(
            HKEY_LOCAL_MACHINE,
            pcwstr(&k),
            pcwstr(&n),
            RRF_RT_REG_DWORD,
            None,
            Some(&mut v as *mut u32 as _),
            Some(&mut len),
        )
    };
    v
}

/// The PC info page: what does not change while Windows runs.
pub fn info() -> Info {
    const NT: &str = r"SOFTWARE\Microsoft\Windows NT\CurrentVersion";
    const BIOS: &str = r"HARDWARE\DESCRIPTION\System\BIOS";
    let board = format!(
        "{} {}",
        reg_string(BIOS, "BaseBoardManufacturer"),
        reg_string(BIOS, "BaseBoardProduct")
    );
    let mut mem = MEMORYSTATUSEX {
        dwLength: size_of::<MEMORYSTATUSEX>() as u32,
        ..Default::default()
    };
    let _ = unsafe { GlobalMemoryStatusEx(&mut mem) };
    let mut installed_kb = 0u64;
    let memory = if unsafe {
        windows::Win32::System::SystemInformation::GetPhysicallyInstalledSystemMemory(
            &mut installed_kb,
        )
    }
    .is_ok()
    {
        installed_kb * 1024
    } else {
        mem.ullTotalPhys
    };
    Info {
        cpu: reg_string(
            r"HARDWARE\DESCRIPTION\System\CentralProcessor\0",
            "ProcessorNameString",
        ),
        gpu: Nvml::open().map(|n| n.name.clone()).unwrap_or_default(),
        board: board.trim().to_string(),
        memory,
        windows: windows_name(
            reg_string(NT, "CurrentBuildNumber").parse().unwrap_or(0),
            reg_dword(NT, "UBR"),
            &reg_string(NT, "DisplayVersion"),
        ),
        agent: crate::agent::VERSION.into(),
    }
}

#[cfg(test)]
mod tests {
    /// This PC, read twice a second apart. Prints the samples so they can be recorded as a fixture.
    #[test]
    fn reads_this_pc() {
        let nvml = super::Nvml::open();
        let a = super::sample(nvml.as_ref(), true);
        std::thread::sleep(std::time::Duration::from_millis(1000));
        let b = super::sample(nvml.as_ref(), true);
        eprintln!("{}", serde_json::to_string(&[&a, &b]).unwrap());
        eprintln!("{:?}", super::info());
        assert!(b.tick_ms > a.tick_ms && b.mem_total > 0);
        assert!(b.disks.iter().any(|d| d.name == "C:"));
    }
}
