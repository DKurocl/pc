//! On-demand network measurements from the PC. No discovery packets or host names from the phone.
use serde_json::{Value, json};
use std::{
    collections::BTreeMap,
    net::Ipv4Addr,
    ptr::null_mut,
    sync::Mutex,
    time::{Duration, Instant},
};
use windows::{
    Win32::{
        Foundation::CloseHandle,
        NetworkManagement::IpHelper::*,
        Networking::{WinHttp::*, WinSock::*},
        System::Threading::*,
    },
    core::{PWSTR, w},
};

const FAIL: &str = "Windows could not complete this network check.";
static BUSY: Mutex<Option<Instant>> = Mutex::new(None);

pub fn request(args: &Value) -> Result<Value, String> {
    let mut last = BUSY
        .try_lock()
        .map_err(|_| "Another network check is running")?;
    match args["action"].as_str() {
        Some("local") => local(),
        Some("traffic") => traffic(),
        Some(action @ ("speed" | "ping")) => {
            if last.is_some_and(|t| t.elapsed() < Duration::from_secs(5)) {
                return Err("Wait a few seconds between tests.".into());
            }
            if action == "speed" {
                *last = Some(Instant::now());
                speed().map_err(|_| "Could not complete the 8 MiB Cloudflare download.".into())
            } else {
                let ip = public_ip(args["ip"].as_str().unwrap_or_default())
                    .ok_or("Enter a public IPv4 address.")?;
                *last = Some(Instant::now());
                ping(ip)
            }
        }
        _ => Err("Unknown network check".into()),
    }
}
fn public_ip(value: &str) -> Option<Ipv4Addr> {
    let ip: Ipv4Addr = value.parse().ok()?;
    let [a, b, _, _] = ip.octets();
    (!ip.is_private()
        && !ip.is_loopback()
        && !ip.is_link_local()
        && !ip.is_documentation()
        && a > 0
        && a < 224
        && !matches!((a, b), (100, 64..=127) | (198, 18..=19))
        && !value.starts_with("192.0.0.")
        && !value.starts_with("192.88.99."))
    .then_some(ip)
}
fn local() -> Result<Value, String> {
    let mut table = null_mut();
    let mut devices = BTreeMap::new();
    unsafe {
        GetIpNetTable2(AF_INET, &mut table).ok().map_err(|_| FAIL)?;
        if table.is_null() {
            return Err(FAIL.into());
        }
        let rows = std::slice::from_raw_parts(
            (&raw const (*table).Table).cast::<MIB_IPNET_ROW2>(),
            (*table).NumEntries as usize,
        );
        for r in rows {
            let ip = Ipv4Addr::from(r.Address.Ipv4.sin_addr.S_un.S_addr.to_ne_bytes());
            if !ip.is_private()
                || r.PhysicalAddressLength != 6
                || r.PhysicalAddress[0] & 1 != 0
                || r.PhysicalAddress[..6] == [0; 6]
                || ![NlnsReachable, NlnsStale, NlnsDelay, NlnsProbe].contains(&r.State)
            {
                continue;
            }
            let mac = r.PhysicalAddress[..6]
                .iter()
                .map(|b| format!("{b:02X}"))
                .collect::<Vec<_>>()
                .join(":");
            let reachable = r.State == NlnsReachable;
            devices.insert(
                (!reachable, ip),
                json!({"ip":ip,"mac":mac,"reachable":reachable}),
            );
        }
        FreeMibTable(table.cast());
    }
    Ok(json!({"devices":devices.into_values().take(96).collect::<Vec<_>>()}))
}
fn ping(ip: Ipv4Addr) -> Result<Value, String> {
    let mut times = Vec::new();
    let address = u32::from_ne_bytes(ip.octets());
    unsafe {
        let handle = IcmpCreateFile().map_err(|_| FAIL)?;
        for i in 0..5 {
            let mut buffer = [0u64; 32];
            let replies = IcmpSendEcho(
                handle,
                address,
                b"PC Agent".as_ptr().cast(),
                8,
                None,
                buffer.as_mut_ptr().cast(),
                256,
                500,
            );
            if replies > 0 {
                let reply = &*buffer.as_ptr().cast::<ICMP_ECHO_REPLY>();
                if reply.Status == 0 && reply.Address == address {
                    times.push(reply.RoundTripTime)
                }
            }
            if i != 4 {
                std::thread::sleep(Duration::from_millis(120))
            }
        }
        let _ = IcmpCloseHandle(handle);
    }
    Ok(json!({"ip":ip,"times":times,"sent":5}))
}
fn connections() -> Result<Vec<MIB_TCPROW_OWNER_PID>, String> {
    let mut len = 0;
    let table = |buf, n| unsafe {
        GetExtendedTcpTable(
            buf,
            n,
            false,
            AF_INET.0.into(),
            TCP_TABLE_OWNER_PID_CONNECTIONS,
            0,
        )
    };
    table(None, &mut len);
    for _ in 0..3 {
        if !(4..=4_194_304).contains(&len) {
            break;
        }
        let mut buffer = vec![0u32; (len as usize).div_ceil(4)];
        if table(Some(buffer.as_mut_ptr().cast()), &mut len) != 0 {
            continue;
        }
        let n = buffer[0] as usize;
        if n > (size_of_val(&buffer[..]) - 4) / size_of::<MIB_TCPROW_OWNER_PID>() {
            break;
        }
        // The table uses a DWORD count followed by rows of six DWORDs.
        return Ok(unsafe {
            std::slice::from_raw_parts(buffer[1..].as_ptr().cast::<MIB_TCPROW_OWNER_PID>(), n)
        }
        .to_vec());
    }
    Err(FAIL.into())
}
fn name(pid: u32) -> String {
    unsafe {
        if let Ok(p) = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid) {
            let mut buf = [0u16; 512];
            let mut n = buf.len() as u32;
            let ok =
                QueryFullProcessImageNameW(p, PROCESS_NAME_WIN32, PWSTR(buf.as_mut_ptr()), &mut n);
            let _ = CloseHandle(p);
            if ok.is_ok() {
                return String::from_utf16_lossy(&buf[..n as usize])
                    .rsplit('\\')
                    .next()
                    .unwrap_or_default()
                    .to_owned();
            }
        }
    }
    format!("PID {pid}")
}
fn counters(row: &MIB_TCPROW_LH) -> Option<(bool, u64, u64)> {
    let mut flags = [0u8; 1];
    // A byte buffer avoids reading padding from the native structure.
    let mut buf = [0u8; size_of::<TCP_ESTATS_DATA_ROD_v0>()];
    if unsafe {
        GetPerTcpConnectionEStats(
            row,
            TcpConnectionEstatsData,
            Some(&mut flags),
            0,
            None,
            0,
            Some(&mut buf),
            0,
        )
    } != 0
    {
        return None;
    }
    let data = unsafe {
        buf.as_ptr()
            .cast::<TCP_ESTATS_DATA_ROD_v0>()
            .read_unaligned()
    };
    Some((flags[0] != 0, data.DataBytesIn, data.DataBytesOut))
}
fn collect(row: &MIB_TCPROW_LH, on: bool) -> bool {
    unsafe { SetPerTcpConnectionEStats(row, TcpConnectionEstatsData, &[on.into()], 0, 0) == 0 }
}
fn traffic() -> Result<Value, String> {
    let mut tracked = Vec::new();
    let mut eligible = 0;
    for c in connections()? {
        if c.dwState != MIB_TCP_STATE_ESTAB.0 as u32
            || Ipv4Addr::from(c.dwRemoteAddr.to_ne_bytes()).is_loopback()
        {
            continue;
        }
        eligible += 1;
        if tracked.len() >= 256 {
            continue;
        }
        let row = MIB_TCPROW_LH {
            Anonymous: MIB_TCPROW_LH_0 { dwState: c.dwState },
            dwLocalAddr: c.dwLocalAddr,
            dwLocalPort: c.dwLocalPort,
            dwRemoteAddr: c.dwRemoteAddr,
            dwRemotePort: c.dwRemotePort,
        };
        let Some((enabled, mut down, mut up)) = counters(&row) else {
            continue;
        };
        if !enabled {
            if !collect(&row, true) {
                continue;
            }
            let Some((true, d, u)) = counters(&row) else {
                collect(&row, false);
                continue;
            };
            (down, up) = (d, u);
        }
        tracked.push((row, c.dwOwningPid, enabled, down, up, Instant::now()));
    }
    if tracked.is_empty() && eligible > 0 {
        return Err("Windows did not expose TCP counters.".into());
    }
    if !tracked.is_empty() {
        std::thread::sleep(Duration::from_secs(1))
    }
    let mut totals = BTreeMap::<u32, (u64, u64)>::new();
    let mut sampled = 0;
    for (row, pid, enabled, d, u, t) in tracked {
        let after = counters(&row);
        if !enabled {
            collect(&row, false);
        }
        if let Some((true, down, up)) = after {
            let secs = t.elapsed().as_secs_f64();
            sampled += 1;
            let rates = totals.entry(pid).or_default();
            rates.0 += (down.saturating_sub(d) as f64 / secs) as u64;
            rates.1 += (up.saturating_sub(u) as f64 / secs) as u64;
        }
    }
    let mut rows = totals.into_iter().collect::<Vec<_>>();
    rows.sort_by_key(|(_, (d, u))| std::cmp::Reverse(d + u));
    let apps = rows
        .into_iter()
        .take(24)
        .map(|(pid, (down, up))| json!({"name":name(pid),"pid":pid,"down":down,"up":up}))
        .collect::<Vec<_>>();
    Ok(json!({"apps":apps,"sampled":sampled,"eligible":eligible}))
}

struct Internet(*mut std::ffi::c_void);
impl Internet {
    fn new(p: *mut std::ffi::c_void) -> Result<Self, ()> {
        if p.is_null() { Err(()) } else { Ok(Self(p)) }
    }
}
impl Drop for Internet {
    fn drop(&mut self) {
        unsafe {
            let _ = WinHttpCloseHandle(self.0);
        }
    }
}
fn speed() -> Result<Value, ()> {
    unsafe {
        let session = Internet::new(WinHttpOpen(
            w!("PC Agent"),
            WINHTTP_ACCESS_TYPE_NO_PROXY,
            None,
            None,
            0,
        ))?;
        WinHttpSetTimeouts(session.0, 2500, 2500, 2500, 3000).map_err(|_| ())?;
        let server = Internet::new(WinHttpConnect(
            session.0,
            w!("speed.cloudflare.com"),
            443,
            0,
        ))?;
        let req = Internet::new(WinHttpOpenRequest(
            server.0,
            w!("GET"),
            w!("/__down?bytes=8388608"),
            None,
            None,
            std::ptr::null(),
            WINHTTP_FLAG_SECURE,
        ))?;
        let disabled =
            WINHTTP_DISABLE_REDIRECTS | WINHTTP_DISABLE_COOKIES | WINHTTP_DISABLE_AUTHENTICATION;
        WinHttpSetOption(
            Some(req.0),
            WINHTTP_OPTION_DISABLE_FEATURE,
            Some(&disabled.to_ne_bytes()),
        )
        .map_err(|_| ())?;
        let start = Instant::now();
        WinHttpSendRequest(req.0, None, None, 0, 0, 0).map_err(|_| ())?;
        WinHttpReceiveResponse(req.0, null_mut()).map_err(|_| ())?;
        let mut status = 0u32;
        WinHttpQueryHeaders(
            req.0,
            WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
            None,
            Some((&raw mut status).cast()),
            &mut 4,
            null_mut(),
        )
        .map_err(|_| ())?;
        if status != 200 {
            return Err(());
        }
        let mut chunk = [0u8; 32768];
        let mut bytes = 0;
        while start.elapsed() < Duration::from_secs(16) && bytes < 8_388_608 {
            let mut n = 0;
            WinHttpReadData(req.0, chunk.as_mut_ptr().cast(), chunk.len() as u32, &mut n)
                .map_err(|_| ())?;
            if n == 0 {
                break;
            }
            bytes += n;
        }
        if bytes != 8_388_608 {
            return Err(());
        }
        Ok(json!({"bytes":bytes,"ms":start.elapsed().as_millis().max(1)}))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn rejects_nonpublic_destinations_and_unknown_operations() {
        for bad in [
            "",
            "::1",
            "localhost",
            "1.1.1.1:53",
            "127.0.0.1",
            "0.0.0.0",
            "10.1.2.3",
            "192.168.1.1",
            "172.19.1.1",
            "169.254.169.254",
            "192.0.2.1",
            "198.19.0.1",
            "100.64.0.1",
            "255.255.255.255",
            "224.0.0.1",
        ] {
            assert_eq!(public_ip(bad), None)
        }
        assert!(public_ip("1.1.1.1").is_some());
        assert!(request(&json!({"action":"unknown"})).is_err());
    }
}
