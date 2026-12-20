//! Short, user-triggered PresentMon console sample. Only aggregate data for the foreground PID is returned.
use super::{local, mirror, ordinary};
use crate::win::{audio, processes};
use serde_json::{Value, json};
use std::collections::BTreeMap;
use std::io::Read;
use std::os::windows::process::CommandExt;
use std::path::PathBuf;
use std::process::{Command, Stdio};
use std::sync::Mutex;
use std::time::{Duration, Instant};
use windows::Win32::System::Threading::CREATE_NO_WINDOW;
use windows::Win32::UI::WindowsAndMessaging::{GetForegroundWindow, GetWindowThreadProcessId};

const OFF: &str = "PresentMon console is unavailable";
const NO_DATA: &str = "No frame sample. Keep a game in front and check PresentMon permissions.";
static CAPTURE: Mutex<()> = Mutex::new(());

fn supported(file: &str) -> bool {
    let file = file.to_ascii_lowercase();
    if file == "presentmon.exe" {
        return true;
    }
    file.strip_prefix("presentmon-2.")
        .and_then(|s| s.strip_suffix("-x64.exe"))
        .is_some_and(|s| {
            s.split('.')
                .all(|v| !v.is_empty() && v.bytes().all(|b| b.is_ascii_digit()))
        })
}

pub(super) fn program() -> Option<PathBuf> {
    let base = PathBuf::from(std::env::var_os("ProgramFiles")?);
    if !local(&base) {
        return None;
    }
    for name in ["PresentMon", "PC Agent"] {
        let dir = base.join(name);
        if !ordinary(&dir, true) {
            continue;
        }
        let Ok(rd) = std::fs::read_dir(&dir) else {
            continue;
        };
        if let Some(path) = rd
            .flatten()
            .map(|e| e.path())
            .filter(|p| {
                p.file_name()
                    .and_then(|s| s.to_str())
                    .is_some_and(supported)
                    && ordinary(p, false)
            })
            .max()
        {
            return Some(path);
        }
    }
    None
}

#[derive(Default)]
struct Series {
    samples: Vec<f64>,
    gpu: Vec<f64>,
}

fn parse(csv: &str, pid: u32, exe: &str) -> Option<Value> {
    let mut lines = csv.lines();
    let header = lines.find(|s| s.contains("SwapChainAddress") && s.contains("ProcessID"))?;
    let cols: Vec<_> = header
        .split(',')
        .map(|s| s.trim().trim_matches('"'))
        .collect();
    // Count from the right so a comma in the process name cannot shift the numeric columns.
    let index = |name: &str| cols.iter().rev().position(|c| c.eq_ignore_ascii_case(name));
    let process = index("ProcessID")?;
    let chain = index("SwapChainAddress")?;
    let frame = index("MsBetweenPresents")?;
    let gpu = index("MsGPUTime").or_else(|| index("MsGPUActive"));
    let mut series: BTreeMap<&str, Series> = BTreeMap::new();
    for line in lines {
        let fields: Vec<_> = line
            .split(',')
            .rev()
            .map(|s| s.trim().trim_matches('"'))
            .collect();
        if fields.len() < cols.len() || fields[process].parse::<u32>().ok() != Some(pid) {
            continue;
        }
        let Some(ms) = fields[frame]
            .parse::<f64>()
            .ok()
            .filter(|t| *t > 0.0 && *t <= 2000.0)
        else {
            continue;
        };
        let group = series.entry(fields[chain]).or_default();
        group.samples.push(ms);
        if let Some(g) = gpu
            .and_then(|idx| fields[idx].parse::<f64>().ok())
            .filter(|t| (0.0..=2000.0).contains(t))
        {
            group.gpu.push(g);
        }
    }
    let mut main = series.into_values().max_by_key(|s| s.samples.len())?;
    let n = main.samples.len();
    if n < 2 {
        return None;
    }
    main.samples.sort_by(f64::total_cmp);
    let mean = |v: &[f64]| v.iter().sum::<f64>() / v.len() as f64;
    let average = mean(&main.samples);
    let p99 = main.samples[(99 * n).div_ceil(100) - 1];
    let gpu_ms = (!main.gpu.is_empty()).then(|| mean(&main.gpu));
    Some(json!({"app":exe,"frames":n,"fps":1000.0/average,"ms":average,"p99":p99,"gpuMs":gpu_ms}))
}

fn capture(file: PathBuf, pid: u32) -> Result<String, String> {
    let mut child = Command::new(&file)
        .current_dir(file.parent().ok_or(OFF)?)
        .args([
            "--process_id",
            &pid.to_string(),
            "--output_stdout",
            "--no_console_stats",
            "--no_track_input",
            "--v1_metrics",
            "--timed",
            "2",
            "--terminate_after_timed",
            "--session_name",
            "PC-Agent-Game",
        ])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .creation_flags(CREATE_NO_WINDOW.0)
        .spawn()
        .map_err(|_| OFF)?;
    let stdout = child.stdout.take();
    let reader = std::thread::spawn(move || {
        let mut bytes = vec![];
        stdout?.take(8 * 1024 * 1024).read_to_end(&mut bytes).ok()?;
        Some(bytes)
    });
    let start = Instant::now();
    loop {
        match child.try_wait() {
            Ok(Some(status)) if status.success() => break,
            Ok(Some(_)) => return Err(NO_DATA.into()),
            Ok(None) if start.elapsed() < Duration::from_secs(5) => {
                std::thread::sleep(Duration::from_millis(50))
            }
            _ => {
                let _ = child.kill();
                let _ = child.wait();
                return Err("PresentMon did not finish the sample".into());
            }
        }
    }
    let bytes = reader.join().ok().flatten().ok_or(NO_DATA)?;
    Ok(String::from_utf8_lossy(&bytes).into_owned())
}

pub(super) fn sample() -> Result<Value, String> {
    let _busy = CAPTURE
        .try_lock()
        .map_err(|_| "A frame sample is already running")?;
    let path = program().ok_or(OFF)?;
    let mut pid = 0;
    let window = unsafe { GetForegroundWindow() };
    if window.0.is_null() {
        return Err(NO_DATA.into());
    }
    unsafe {
        GetWindowThreadProcessId(window, Some(&mut pid));
    }
    if pid <= 4 || !processes::same_user(pid) {
        return Err(NO_DATA.into());
    }
    let (exe, _) = audio::program(pid).ok_or(NO_DATA)?;
    let name = exe.rsplit('\\').next().ok_or(NO_DATA)?;
    let csv = capture(path, pid)?;
    mirror::available()?;
    parse(&csv, pid, name).ok_or_else(|| NO_DATA.into())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_console_binaries_in_the_supported_location() {
        assert!(supported("PresentMon-2.3.1-x64.exe"));
        assert!(supported("PresentMon.exe"));
        for file in [
            "PresentMonUI.exe",
            "PresentMon-2.1-x64.cmd",
            "PresentMon-2.a-x64.exe",
        ] {
            assert!(!supported(file));
        }
    }

    #[test]
    fn samples_one_swap_chain_and_never_merges_processes() {
        let csv = "Application,ProcessID,SwapChainAddress,MsBetweenPresents,MsGPUActive\n\
            island.exe,52,0x123,7,6\nisland.exe,52,0x123,9,7\nisland.exe,52,0x123,11,5\n\
            island.exe,52,0x123,13,NA\nisland.exe,52,0x111,60,7\nother.exe,100,0x123,99,9";
        let fixture: Value = serde_json::from_str(include_str!(
            "../../../../protocol/fixtures/game-tools-frames.json"
        ))
        .unwrap();
        assert_eq!(parse(csv, 52, "island.exe"), Some(fixture));
        assert_eq!(parse(csv, 100, "other.exe"), None);
        assert_eq!(parse("not a sample", 52, "island.exe"), None);
    }
}
