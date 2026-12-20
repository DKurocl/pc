//! `pc-agent install` and `pc-agent uninstall`, run once as administrator (SPEC.md section 4).

use crate::proto::PORT;
use std::path::Path;
use std::process::Command;

const FIREWALL_RULE: &str = "PC Agent";

fn run(program: &str, args: &[&str]) -> Result<String, String> {
    let out = Command::new(program)
        .args(args)
        .output()
        .map_err(|e| format!("{program}: {e}"))?;
    let text =
        String::from_utf8_lossy(&out.stdout).into_owned() + &String::from_utf8_lossy(&out.stderr);
    if out.status.success() {
        Ok(text)
    } else {
        Err(format!("{program} {}: {}", args.join(" "), text.trim()))
    }
}

fn sc(args: &[&str]) -> Result<String, String> {
    run("sc.exe", args)
}

fn elevated() -> bool {
    // `net session` needs administrator rights and changes nothing.
    Command::new("net")
        .arg("session")
        .output()
        .is_ok_and(|o| o.status.success())
}

fn service_exists() -> bool {
    sc(&["query", super::SERVICE_NAME]).is_ok()
}

fn stop_service() {
    if sc(&["stop", super::SERVICE_NAME]).is_ok() {
        for _ in 0..50 {
            if sc(&["query", super::SERVICE_NAME]).is_ok_and(|t| t.contains("STOPPED")) {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(200));
        }
    }
}

fn ps(script: &str) -> Result<String, String> {
    run(
        "powershell.exe",
        &["-NoProfile", "-NonInteractive", "-Command", script],
    )
}

/// Turns on Wake on Magic Packet (and from S5 where the driver has it) on the wired adapter, and lets it wake
/// the PC. The adapter restarts, so the network drops for a few seconds.
fn enable_wake() -> Result<String, String> {
    let picked = super::net::pick(&super::net::adapters());
    let Some(a) = picked.wired else {
        return Err("no wired adapter is up".into());
    };
    let desc = a.description.replace('\'', "''");
    let (magic, s5) = super::net::wake_settings(&a.guid);
    let mut done = Vec::new();
    for (keyword, value) in [
        ("*WakeOnMagicPacket", magic),
        ("WakeOnMagicPacketFromS5", s5),
    ] {
        if value.is_some() && value.as_deref() != Some("1") {
            ps(&format!(
                "Set-NetAdapterAdvancedProperty -InterfaceDescription '{desc}' -RegistryKeyword '{keyword}' -RegistryValue 1 -NoRestart"
            ))?;
            done.push(keyword);
        }
    }
    if !done.is_empty() {
        ps(&format!(
            "Restart-NetAdapter -InterfaceDescription '{desc}'"
        ))?;
    }
    let _ = run("powercfg.exe", &["/deviceenablewake", &a.description]);
    Ok(if done.is_empty() {
        format!("{}: wake settings already on", a.description)
    } else {
        format!("{}: turned on {}", a.description, done.join(", "))
    })
}

fn lock_down_data(dir: &Path) -> Result<(), String> {
    std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
    let d = dir.display().to_string();
    run(
        "icacls.exe",
        &[
            &d,
            "/inheritance:r",
            "/grant:r",
            "*S-1-5-18:(OI)(CI)F",
            "*S-1-5-32-544:(OI)(CI)F",
        ],
    )?;
    Ok(())
}

pub fn install() -> Result<(), String> {
    if !elevated() {
        return Err("run `pc-agent install` as administrator".into());
    }
    let me = std::env::current_exe().map_err(|e| e.to_string())?;
    let dir = super::install_dir();
    let target = dir.join("pc-agent.exe");
    if service_exists() {
        println!("Stopping the running PC Agent");
        stop_service();
    }
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    if !same_file(&me, &target) {
        // The old helper may still hold the file for a moment after the service stops.
        let mut copied = Err(String::new());
        for _ in 0..25 {
            copied = std::fs::copy(&me, &target)
                .map(|_| ())
                .map_err(|e| format!("copy to {}: {e}", target.display()));
            if copied.is_ok() {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(200));
        }
        copied?;
    }
    lock_down_data(&super::data_dir())?;
    install_tile(&dir)?;

    let bin = format!("\"{}\" service", target.display());
    if service_exists() {
        sc(&[
            "config",
            super::SERVICE_NAME,
            "binPath=",
            &bin,
            "start=",
            "auto",
        ])?;
    } else {
        sc(&[
            "create",
            super::SERVICE_NAME,
            "binPath=",
            &bin,
            "start=",
            "auto",
            "DisplayName=",
            super::DISPLAY_NAME,
        ])?;
    }
    sc(&[
        "description",
        super::SERVICE_NAME,
        "Lets your paired phone control this PC (PC app).",
    ])?;
    sc(&[
        "failure",
        super::SERVICE_NAME,
        "reset=",
        "86400",
        "actions=",
        "restart/5000/restart/5000/restart/60000",
    ])?;

    let _ = run(
        "netsh.exe",
        &[
            "advfirewall",
            "firewall",
            "delete",
            "rule",
            &format!("name={FIREWALL_RULE}"),
        ],
    );
    run(
        "netsh.exe",
        &[
            "advfirewall",
            "firewall",
            "add",
            "rule",
            &format!("name={FIREWALL_RULE}"),
            "dir=in",
            "action=allow",
            "protocol=TCP",
            &format!("localport={PORT}"),
            "remoteip=LocalSubnet,100.64.0.0/10",
            &format!("program={}", target.display()),
            "profile=any",
        ],
    )?;

    match enable_wake() {
        Ok(m) => println!("Wake: {m}"),
        Err(e) => println!("Wake not set up: {e}"),
    }
    sc(&["start", super::SERVICE_NAME])?;
    println!(
        "PC Agent {} is installed and running.",
        crate::agent::VERSION
    );
    println!("Its tray icon appears at sign-in; open Pair a phone from it.");
    println!("For Wake from shut down, turn on Power On By PCI-E and turn off ErP in the BIOS.");
    Ok(())
}

const PROVIDERS: &str =
    r"HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\Authentication\Credential Providers";
const CLASSES: &str = r"HKLM\SOFTWARE\Classes\CLSID";

/// Copies the sign-in tile's DLL from beside this program and registers it with LogonUI (SPEC.md 1.13).
/// LogonUI may hold the old DLL while a lock or sign-in screen shows: then it is moved aside and goes at the next start.
fn install_tile(dir: &Path) -> Result<(), String> {
    let me = std::env::current_exe().map_err(|e| e.to_string())?;
    let from = me.with_file_name(pc_logon::wire::DLL);
    let target = dir.join(pc_logon::wire::DLL);
    if !from.exists() {
        return Err(format!(
            "{} is not beside pc-agent.exe",
            pc_logon::wire::DLL
        ));
    }
    if !same_file(&from, &target) && std::fs::copy(&from, &target).is_err() {
        let aside = dir.join(format!("{}.old", pc_logon::wire::DLL));
        let _ = std::fs::remove_file(&aside);
        std::fs::rename(&target, &aside).map_err(|e| format!("{}: {e}", target.display()))?;
        delete_at_restart(&aside);
        std::fs::copy(&from, &target).map_err(|e| format!("{}: {e}", target.display()))?;
    }
    let class = format!(r"{CLASSES}\{}", pc_logon::wire::CLSID_TEXT);
    let dll = target.display().to_string();
    for args in [
        vec!["add", &class, "/ve", "/d", "PC Agent sign-in", "/f"],
        vec![
            "add",
            &format!(r"{class}\InprocServer32"),
            "/ve",
            "/d",
            &dll,
            "/f",
        ],
        vec![
            "add",
            &format!(r"{class}\InprocServer32"),
            "/v",
            "ThreadingModel",
            "/d",
            "Apartment",
            "/f",
        ],
        vec![
            "add",
            &format!(r"{PROVIDERS}\{}", pc_logon::wire::CLSID_TEXT),
            "/ve",
            "/d",
            "PC Agent",
            "/f",
        ],
    ] {
        run("reg.exe", &args)?;
    }
    Ok(())
}

fn uninstall_tile() {
    for key in [
        format!(r"{PROVIDERS}\{}", pc_logon::wire::CLSID_TEXT),
        format!(r"{CLASSES}\{}", pc_logon::wire::CLSID_TEXT),
    ] {
        let _ = run("reg.exe", &["delete", &key, "/f"]);
    }
}

fn delete_at_restart(path: &Path) {
    use windows::Win32::Storage::FileSystem::{MOVEFILE_DELAY_UNTIL_REBOOT, MoveFileExW};
    let p = super::wide(&path.display().to_string());
    unsafe {
        let _ = MoveFileExW(super::pcwstr(&p), None, MOVEFILE_DELAY_UNTIL_REBOOT);
    }
}

fn same_file(a: &Path, b: &Path) -> bool {
    match (a.canonicalize(), b.canonicalize()) {
        (Ok(x), Ok(y)) => x == y,
        _ => false,
    }
}

pub fn uninstall() -> Result<(), String> {
    if !elevated() {
        return Err("run `pc-agent uninstall` as administrator".into());
    }
    if service_exists() {
        stop_service();
        sc(&["delete", super::SERVICE_NAME])?;
    }
    uninstall_tile();
    let _ = run(
        "netsh.exe",
        &[
            "advfirewall",
            "firewall",
            "delete",
            "rule",
            &format!("name={FIREWALL_RULE}"),
        ],
    );
    let data = super::data_dir();
    if data.exists() {
        std::fs::remove_dir_all(&data).map_err(|e| format!("{}: {e}", data.display()))?;
    }
    let dir = super::install_dir();
    let me = std::env::current_exe().ok();
    let running_from_install = me
        .as_ref()
        .is_some_and(|m| m.starts_with(&dir) || same_file(m, &dir.join("pc-agent.exe")));
    if dir.exists() {
        // LogonUI may still hold the tile's DLL; it goes at the next start then.
        for name in [
            pc_logon::wire::DLL.to_string(),
            format!("{}.old", pc_logon::wire::DLL),
        ] {
            let f = dir.join(name);
            if f.exists() && std::fs::remove_file(&f).is_err() {
                delete_at_restart(&f);
            }
        }
        if running_from_install {
            println!(
                "Delete {} after this window closes (it holds this program).",
                dir.display()
            );
        } else {
            if let Err(e) = std::fs::remove_dir_all(&dir) {
                println!("{} goes at the next start ({e}).", dir.display());
            }
        }
    }
    println!("PC Agent is removed. The adapter's wake settings are left on.");
    Ok(())
}
