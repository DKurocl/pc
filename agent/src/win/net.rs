//! The PC's addresses (home and tailnet), the wired adapter for Wake, and whether Wake is set up on it.

use crate::proto::{Addresses, PORT, WakeInfo, hex};
use std::net::Ipv4Addr;
use windows::Win32::Foundation::ERROR_BUFFER_OVERFLOW;
use windows::Win32::NetworkManagement::IpHelper::{
    GAA_FLAG_INCLUDE_GATEWAYS, GAA_FLAG_SKIP_ANYCAST, GAA_FLAG_SKIP_DNS_SERVER,
    GAA_FLAG_SKIP_MULTICAST, GetAdaptersAddresses, IP_ADAPTER_ADDRESSES_LH,
};
use windows::Win32::NetworkManagement::Ndis::IfOperStatusUp;
use windows::Win32::Networking::WinSock::{AF_INET, SOCKADDR_IN};
use windows::Win32::System::Registry::{
    HKEY, HKEY_LOCAL_MACHINE, KEY_READ, REG_VALUE_TYPE, RegCloseKey, RegEnumKeyExW, RegOpenKeyExW,
    RegQueryValueExW,
};
use windows::core::PWSTR;

const IF_TYPE_ETHERNET: u32 = 6;
const IF_TYPE_WIFI: u32 = 71;
const NET_CLASS: &str =
    r"SYSTEM\CurrentControlSet\Control\Class\{4d36e972-e325-11ce-bfc1-08002be10318}";

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Adapter {
    pub guid: String,
    pub description: String,
    pub friendly: String,
    pub if_type: u32,
    pub up: bool,
    pub mac: Vec<u8>,
    pub ipv4: Vec<(Ipv4Addr, u8)>,
    pub has_gateway: bool,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Picked {
    pub addresses: Addresses,
    /// The wired adapter that Wake goes through.
    pub wired: Option<Adapter>,
    pub broadcast: String,
}

fn is_tailnet(ip: Ipv4Addr) -> bool {
    let o = ip.octets();
    o[0] == 100 && (o[1] & 0xc0) == 64
}

pub fn broadcast(ip: Ipv4Addr, prefix: u8) -> Ipv4Addr {
    let mask = if prefix == 0 {
        0
    } else {
        u32::MAX << (32 - prefix.min(32))
    };
    Ipv4Addr::from(u32::from(ip) | !mask)
}

/// Chooses the home address (a wired or Wi-Fi adapter with a gateway and a private address; wired first), the
/// tailnet address, and the wired adapter for Wake.
pub fn pick(adapters: &[Adapter]) -> Picked {
    let up: Vec<&Adapter> = adapters.iter().filter(|a| a.up).collect();
    let tailscale = up
        .iter()
        .filter(|a| a.description.contains("Tailscale") || a.friendly.contains("Tailscale"))
        .flat_map(|a| a.ipv4.iter())
        .find(|(ip, _)| is_tailnet(*ip))
        .map(|(ip, _)| ip.to_string());
    let home_of = |kind: u32| {
        up.iter()
            .copied()
            .filter(|a| a.if_type == kind && a.has_gateway)
            .find_map(|a| {
                a.ipv4
                    .iter()
                    .find(|(ip, _)| ip.is_private())
                    .map(|&(ip, p)| (a.clone(), ip, p))
            })
    };
    let wired = home_of(IF_TYPE_ETHERNET);
    let home = wired.clone().or_else(|| home_of(IF_TYPE_WIFI));
    Picked {
        addresses: Addresses {
            home: home.as_ref().map(|(_, ip, _)| ip.to_string()),
            tailscale,
            port: PORT,
        },
        broadcast: wired
            .as_ref()
            .map(|&(_, ip, p)| broadcast(ip, p).to_string())
            .unwrap_or_default(),
        wired: wired.map(|(a, _, _)| a),
    }
}

/// What is missing for Wake on this adapter, from its driver settings.
pub fn wake_missing(wired: bool, magic: Option<&str>, from_s5: Option<&str>) -> Vec<String> {
    if !wired {
        return vec!["No wired network: Wake works over Ethernet".into()];
    }
    let mut m = Vec::new();
    if magic != Some("1") {
        m.push("Wake on Magic Packet is off".into());
    }
    if from_s5.is_some_and(|v| v != "1") {
        m.push("Wake from shut down is off".into());
    }
    m
}

pub fn adapters() -> Vec<Adapter> {
    let flags = GAA_FLAG_INCLUDE_GATEWAYS
        | GAA_FLAG_SKIP_ANYCAST
        | GAA_FLAG_SKIP_MULTICAST
        | GAA_FLAG_SKIP_DNS_SERVER;
    let mut size = 16 * 1024u32;
    let mut buf: Vec<u64>;
    loop {
        buf = vec![0u64; (size as usize).div_ceil(8)];
        let r = unsafe {
            GetAdaptersAddresses(
                AF_INET.0 as u32,
                flags,
                None,
                Some(buf.as_mut_ptr() as *mut IP_ADAPTER_ADDRESSES_LH),
                &mut size,
            )
        };
        if r == ERROR_BUFFER_OVERFLOW.0 {
            continue;
        }
        if r != 0 {
            return Vec::new();
        }
        break;
    }
    let mut out = Vec::new();
    let mut p = buf.as_ptr() as *const IP_ADAPTER_ADDRESSES_LH;
    while !p.is_null() {
        let a = unsafe { &*p };
        let mut ipv4 = Vec::new();
        let mut u = a.FirstUnicastAddress;
        while !u.is_null() {
            let ua = unsafe { &*u };
            let sa = ua.Address.lpSockaddr;
            if !sa.is_null() && unsafe { (*sa).sa_family } == AF_INET {
                let sin = unsafe { &*(sa as *const SOCKADDR_IN) };
                let ip = Ipv4Addr::from(u32::from_be(unsafe { sin.sin_addr.S_un.S_addr }));
                ipv4.push((ip, ua.OnLinkPrefixLength));
            }
            u = ua.Next;
        }
        let pw = |s: PWSTR| {
            if s.is_null() {
                String::new()
            } else {
                unsafe { s.to_string() }.unwrap_or_default()
            }
        };
        out.push(Adapter {
            guid: unsafe { a.AdapterName.to_string() }.unwrap_or_default(),
            description: pw(a.Description),
            friendly: pw(a.FriendlyName),
            if_type: a.IfType,
            up: a.OperStatus == IfOperStatusUp,
            mac: a.PhysicalAddress[..(a.PhysicalAddressLength as usize).min(8)].to_vec(),
            ipv4,
            has_gateway: !a.FirstGatewayAddress.is_null(),
        });
        p = a.Next;
    }
    out
}

fn reg_string(key: HKEY, name: &str) -> Option<String> {
    let name = super::wide(name);
    let mut kind = REG_VALUE_TYPE::default();
    let mut data = [0u16; 128];
    let mut len = (data.len() * 2) as u32;
    unsafe {
        RegQueryValueExW(
            key,
            super::pcwstr(&name),
            None,
            Some(&mut kind),
            Some(data.as_mut_ptr() as *mut u8),
            Some(&mut len),
        )
    }
    .ok()
    .ok()?;
    let n = (len as usize / 2).min(data.len());
    Some(
        String::from_utf16_lossy(&data[..n])
            .trim_end_matches('\0')
            .to_string(),
    )
}

/// Reads the adapter's `*WakeOnMagicPacket` and `WakeOnMagicPacketFromS5` from its driver key.
pub fn wake_settings(guid: &str) -> (Option<String>, Option<String>) {
    let class = super::wide(NET_CLASS);
    let mut root = HKEY::default();
    if unsafe {
        RegOpenKeyExW(
            HKEY_LOCAL_MACHINE,
            super::pcwstr(&class),
            None,
            KEY_READ,
            &mut root,
        )
    }
    .is_err()
    {
        return (None, None);
    }
    let mut found = (None, None);
    for i in 0.. {
        let mut name = [0u16; 64];
        let mut len = name.len() as u32;
        if unsafe {
            RegEnumKeyExW(
                root,
                i,
                Some(PWSTR(name.as_mut_ptr())),
                &mut len,
                None,
                None,
                None,
                None,
            )
        }
        .is_err()
        {
            break;
        }
        let mut sub = HKEY::default();
        if unsafe {
            RegOpenKeyExW(
                root,
                windows::core::PCWSTR(name.as_ptr()),
                None,
                KEY_READ,
                &mut sub,
            )
        }
        .is_err()
        {
            continue;
        }
        if reg_string(sub, "NetCfgInstanceId").is_some_and(|id| id.eq_ignore_ascii_case(guid)) {
            found = (
                reg_string(sub, "*WakeOnMagicPacket"),
                reg_string(sub, "WakeOnMagicPacketFromS5"),
            );
            unsafe {
                let _ = RegCloseKey(sub);
            }
            break;
        }
        unsafe {
            let _ = RegCloseKey(sub);
        }
    }
    unsafe {
        let _ = RegCloseKey(root);
    }
    found
}

pub fn addresses() -> Addresses {
    pick(&adapters()).addresses
}

pub fn wake() -> WakeInfo {
    let p = pick(&adapters());
    let (magic, s5) = p
        .wired
        .as_ref()
        .map(|a| wake_settings(&a.guid))
        .unwrap_or((None, None));
    let missing = wake_missing(p.wired.is_some(), magic.as_deref(), s5.as_deref());
    WakeInfo {
        ready: missing.is_empty(),
        missing,
        mac: p.wired.as_ref().map(|a| hex(&a.mac)).unwrap_or_default(),
        broadcast: p.broadcast,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn adapter(desc: &str, kind: u32, ip: &str, prefix: u8, gw: bool) -> Adapter {
        Adapter {
            guid: format!("{{{desc}}}"),
            description: desc.into(),
            friendly: desc.into(),
            if_type: kind,
            up: true,
            mac: vec![0x60, 0xcf, 0x84, 0x76, 0x58, 0x8f],
            ipv4: vec![(ip.parse().unwrap(), prefix)],
            has_gateway: gw,
        }
    }

    #[test]
    fn owner_pc_wired_with_tailscale() {
        let list = [
            adapter(
                "Intel(R) Ethernet Controller I226-V",
                IF_TYPE_ETHERNET,
                "192.168.31.166",
                24,
                true,
            ),
            adapter("Tailscale Tunnel", 53, "100.101.102.103", 32, false),
            adapter(
                "Hyper-V Virtual Ethernet Adapter",
                IF_TYPE_ETHERNET,
                "172.20.0.1",
                20,
                false,
            ),
        ];
        let p = pick(&list);
        assert_eq!(p.addresses.home.as_deref(), Some("192.168.31.166"));
        assert_eq!(p.addresses.tailscale.as_deref(), Some("100.101.102.103"));
        assert_eq!(p.broadcast, "192.168.31.255");
        assert_eq!(
            p.wired.unwrap().description,
            "Intel(R) Ethernet Controller I226-V"
        );
    }

    #[test]
    fn wifi_only_has_a_home_address_but_no_wake() {
        let mut eth = adapter("Intel", IF_TYPE_ETHERNET, "192.168.31.166", 24, true);
        eth.up = false;
        let list = [
            eth,
            adapter("MediaTek Wi-Fi 7", IF_TYPE_WIFI, "192.168.31.170", 24, true),
        ];
        let p = pick(&list);
        assert_eq!(p.addresses.home.as_deref(), Some("192.168.31.170"));
        assert!(p.wired.is_none());
        assert_eq!(
            wake_missing(false, None, None),
            ["No wired network: Wake works over Ethernet"]
        );
    }

    #[test]
    fn broadcast_addresses() {
        assert_eq!(
            broadcast("192.168.31.166".parse().unwrap(), 24).to_string(),
            "192.168.31.255"
        );
        assert_eq!(
            broadcast("10.1.2.3".parse().unwrap(), 8).to_string(),
            "10.255.255.255"
        );
        assert_eq!(
            broadcast("10.1.2.3".parse().unwrap(), 32).to_string(),
            "10.1.2.3"
        );
    }

    #[test]
    fn wake_settings_read_as_found_on_the_owner_pc() {
        // 2026-12-19 on the owner's I226-V: *WakeOnMagicPacket 0, WakeOnMagicPacketFromS5 2.
        assert_eq!(
            wake_missing(true, Some("0"), Some("2")),
            ["Wake on Magic Packet is off", "Wake from shut down is off"]
        );
        assert!(wake_missing(true, Some("1"), Some("1")).is_empty());
        assert!(wake_missing(true, Some("1"), None).is_empty());
    }

    #[test]
    fn reads_this_pc() {
        // Runs against the real Windows APIs; any PC has at least loopback-free answers without failing.
        let list = adapters();
        let _ = pick(&list);
        let _ = wake();
    }
}
