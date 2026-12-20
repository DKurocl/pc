//! PC Agent: the Windows side of PC, the owner's remote for this computer (SPEC.md section 4).
//!
//! `pc-agent install` and `uninstall` (as administrator), `service` (run by Windows), `helper` (run by the
//! service in the user's session), `console <dir>` (the service's work in this window, for checks).

mod agent;
mod audio_stream;
mod clipboard;
mod files;
mod game_tools;
mod games;
mod health;
mod history;
mod http;
mod input;
mod launch;
mod link;
mod logon;
mod mirror;
mod nightlight;
mod notes;
mod pairing;
mod processes;
mod proto;
mod quiet;
mod sensors;
mod server;
mod sound;
mod timer;
mod tls;
#[cfg(windows)]
mod win;
mod window;

use std::io::Write;
use std::path::Path;
use std::sync::{Mutex, OnceLock};

static LOG: OnceLock<Mutex<std::fs::File>> = OnceLock::new();
static LOG_PATH: OnceLock<std::path::PathBuf> = OnceLock::new();
const LOG_LIMIT: u64 = 1024 * 1024;

/// Sends `log` lines to this file from now on; a file past 1 MB is moved aside first.
pub fn open_log(path: &Path) {
    if std::fs::metadata(path).is_ok_and(|m| m.len() > LOG_LIMIT) {
        let _ = std::fs::rename(path, path.with_extension("old.log"));
    }
    if let Ok(f) = std::fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(path)
    {
        let _ = LOG.set(Mutex::new(f));
        let _ = LOG_PATH.set(path.to_path_buf());
    }
}

/// The lines of this process's log for Copy log: the last [`SHORT_LINES`], or all of it with the file moved aside.
pub fn log_text(full: bool) -> String {
    let Some(path) = LOG_PATH.get() else {
        return String::new();
    };
    let read =
        |p: &Path| String::from_utf8_lossy(&std::fs::read(p).unwrap_or_default()).into_owned();
    if full {
        return read(&path.with_extension("old.log")) + &read(path);
    }
    let text = read(path);
    let lines: Vec<&str> = text.lines().collect();
    lines[lines.len().saturating_sub(SHORT_LINES)..].join("\n") + "\n"
}

const SHORT_LINES: usize = 80;

/// One line to the log file, or to stderr when there is none.
pub fn log(line: &str) {
    let secs = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let entry = format!("{secs} {line}\n");
    match LOG.get() {
        Some(f) => {
            let _ = f
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .write_all(entry.as_bytes());
        }
        None => eprint!("{entry}"),
    }
}

#[cfg(windows)]
fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let result = match args.first().map(String::as_str) {
        Some("restore-network") if args.len() == 2 => win::repairs::restore_adapter(&args[1]),
        Some("service") => win::service::dispatch(),
        Some("helper") => win::helper::run(),
        Some("install") => win::install::install(),
        Some("uninstall") => win::install::uninstall(),
        Some("console") => {
            let dir = args
                .get(1)
                .map(std::path::PathBuf::from)
                .unwrap_or_else(|| std::env::temp_dir().join("pc-agent-console"));
            win::service::start(dir, false).map(|_core| {
                println!("Running in this window; start `pc-agent helper` with PC_AGENT_DEV=1 for the tray. Ctrl+C stops.");
                loop {
                    std::thread::park();
                }
            })
        }
        Some("--version") | Some("version") => {
            println!("pc-agent {}", agent::VERSION);
            Ok(())
        }
        _ => {
            println!(
                "PC Agent {}\n\nUsage (as administrator):\n  pc-agent install\n  pc-agent uninstall",
                agent::VERSION
            );
            Ok(())
        }
    };
    if let Err(e) = result {
        log(&format!("error: {e}"));
        eprintln!("PC Agent: {e}");
        std::process::exit(1);
    }
}

#[cfg(not(windows))]
fn main() {
    eprintln!("PC Agent runs on Windows; this build only runs the tests.");
}
