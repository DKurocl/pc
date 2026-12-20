//! Monitoring (SPEC.md 1.10): what the service reads (raw counters, in [`Sample`]) and how two samples become what
//! the phone shows ([`Monitor`]). No Windows code here, so the arithmetic is tested on values recorded on the PC.

use crate::proto::{Battery, Disk, Gpu, Monitor};
use serde::{Deserialize, Serialize};

/// The counters read at one moment.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct Sample {
    /// Milliseconds since Windows started (GetTickCount64).
    pub tick_ms: u64,
    /// GetSystemTimes, in 100 ns: idle, kernel (which includes idle) and user.
    pub idle: u64,
    pub kernel: u64,
    pub user: u64,
    pub mem_total: u64,
    pub mem_avail: u64,
    /// Bytes received and sent so far by the physical network adapters that are up.
    pub net_in: u64,
    pub net_out: u64,
    pub disks: Vec<Disk>,
    pub gpu: Option<Gpu>,
    pub batteries: Vec<Battery>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub mains: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub update_restart: Option<bool>,
}

/// CPU load in percent between two samples.
pub fn cpu_load(a: &Sample, b: &Sample) -> u8 {
    let idle = b.idle.saturating_sub(a.idle);
    let total = b.kernel.saturating_sub(a.kernel) + b.user.saturating_sub(a.user);
    if total == 0 {
        return 0;
    }
    (100.0 * (total.saturating_sub(idle)) as f64 / total as f64).round() as u8
}

/// Bytes a second between two counters; an adapter going away or a counter starting again reads as 0, not as a
/// huge jump.
pub fn rate(a: u64, b: u64, ms: u64) -> u64 {
    if ms == 0 || b < a {
        return 0;
    }
    (b - a) * 1000 / ms
}

/// What the phone shows, from the previous sample and this one.
pub fn monitor(prev: &Sample, now: &Sample) -> Monitor {
    let ms = now.tick_ms.saturating_sub(prev.tick_ms);
    Monitor {
        cpu_load: cpu_load(prev, now),
        memory_used: now.mem_total.saturating_sub(now.mem_avail),
        memory_total: now.mem_total,
        gpu: now.gpu.clone(),
        disks: now.disks.clone(),
        net_down: rate(prev.net_in, now.net_in, ms),
        net_up: rate(prev.net_out, now.net_out, ms),
        uptime: now.tick_ms / 1000,
        batteries: now.batteries.clone(),
        mains: now.mains,
        update_restart: now.update_restart,
    }
}

/// Windows' name for a build: the registry's ProductName still says Windows 10 on Windows 11.
pub fn windows_name(build: u32, ubr: u32, display_version: &str) -> String {
    let product = if build >= 22000 {
        "Windows 11"
    } else {
        "Windows 10"
    };
    if display_version.is_empty() {
        format!("{product}, build {build}.{ubr}")
    } else {
        format!("{product} {display_version}, build {build}.{ubr}")
    }
}

/// A NUL-terminated name from a fixed buffer (NVML's device name).
pub fn c_name(buf: &[u8]) -> String {
    let n = buf.iter().position(|&b| b == 0).unwrap_or(buf.len());
    String::from_utf8_lossy(&buf[..n]).trim().to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn update_restart_uses_the_latest_known_status() {
        let states: Vec<serde_json::Value> =
            serde_json::from_str(include_str!("../../protocol/fixtures/update-restart.json"))
                .unwrap();
        let (a, mut b) = recorded();
        for state in states {
            b.update_restart = state["updateRestart"].as_bool();
            let json = serde_json::to_value(monitor(&a, &b)).unwrap();
            assert_eq!(json.get("updateRestart"), state.get("updateRestart"));
        }
    }

    fn recorded() -> (Sample, Sample) {
        let v: Vec<Sample> =
            serde_json::from_str(include_str!("../../protocol/fixtures/sensor-samples.json"))
                .unwrap();
        (v[0].clone(), v[1].clone())
    }

    #[test]
    fn two_recorded_samples_make_the_monitor() {
        let (a, b) = recorded();
        let m = monitor(&a, &b);
        let fixture: Monitor =
            serde_json::from_str(include_str!("../../protocol/fixtures/monitor.json")).unwrap();
        assert_eq!(m, fixture);
    }

    #[test]
    fn counters_that_go_back_read_as_zero() {
        assert_eq!(rate(1000, 500, 2000), 0);
        assert_eq!(rate(0, 2_000_000, 2000), 1_000_000);
        assert_eq!(rate(5, 9, 0), 0);
        let (a, _) = recorded();
        assert_eq!(cpu_load(&a, &a), 0);
        let busy = Sample {
            kernel: a.kernel + 1000,
            user: a.user + 1000,
            idle: a.idle + 500,
            ..a.clone()
        };
        assert_eq!(cpu_load(&a, &busy), 75);
    }

    #[test]
    fn windows_power_source_is_optional() {
        let (a, mut b) = recorded();
        assert!(monitor(&a, &b).mains.is_none());
        let states: Vec<serde_json::Value> =
            serde_json::from_str(include_str!("../../protocol/fixtures/mains.json")).unwrap();
        for state in states {
            b.mains = state["mains"].as_bool();
            let json = serde_json::to_value(monitor(&a, &b)).unwrap();
            assert_eq!(json.get("mains"), state.get("mains"));
        }
    }

    #[test]
    fn batteries_pass_through() {
        // The owner's PC has no device that reports a charge, so this one is made up.
        let (a, mut b) = recorded();
        b.batteries = vec![Battery {
            name: "Xbox Wireless Controller".into(),
            level: 40,
        }];
        assert_eq!(monitor(&a, &b).batteries, b.batteries);
    }

    #[test]
    fn names() {
        assert_eq!(
            windows_name(26200, 7462, "25H2"),
            "Windows 11 25H2, build 26200.7462"
        );
        assert_eq!(windows_name(19045, 1, ""), "Windows 10, build 19045.1");
        let mut b = [0u8; 96];
        b[..26].copy_from_slice(b"NVIDIA GeForce RTX 3070 Ti");
        assert_eq!(c_name(&b), "NVIDIA GeForce RTX 3070 Ti");
    }
}
