//! Launch in the signed-in session (SPEC.md 1.8): what the picker offers (the Start menu's shortcuts, Steam's
//! installed games) and starting a button with ShellExecute, as a double click in Explorer would.

use super::{pcwstr, wide};
use crate::launch::{self, Choice, Choices, Kind};
use serde_json::Value;
use std::path::{Component, Path, PathBuf};
use windows::Win32::Foundation::ERROR_SUCCESS;
use windows::Win32::System::Com::{
    COINIT_APARTMENTTHREADED, COINIT_DISABLE_OLE1DDE, CoInitializeEx, CoUninitialize,
};
use windows::Win32::System::Registry::{HKEY_CURRENT_USER, RRF_RT_REG_SZ, RegGetValueW};
use windows::Win32::UI::Shell::ShellExecuteW;
use windows::Win32::UI::WindowsAndMessaging::SW_SHOWNORMAL;

/// The two Start menu folders: this user's and everyone's.
fn start_menus() -> Vec<PathBuf> {
    let mut v = vec![];
    if let Some(a) = std::env::var_os("APPDATA") {
        v.push(PathBuf::from(a).join(r"Microsoft\Windows\Start Menu\Programs"));
    }
    if let Some(p) = std::env::var_os("ProgramData") {
        v.push(PathBuf::from(p).join(r"Microsoft\Windows\Start Menu\Programs"));
    }
    v
}

fn shortcuts(dir: &Path, depth: u32, out: &mut Vec<Choice>) {
    let Ok(rd) = std::fs::read_dir(dir) else {
        return;
    };
    for e in rd.flatten() {
        let path = e.path();
        let Ok(t) = e.file_type() else { continue };
        if t.is_dir() && depth < 4 {
            shortcuts(&path, depth + 1, out);
            continue;
        }
        let ext = path
            .extension()
            .and_then(|x| x.to_str())
            .map(str::to_ascii_lowercase);
        if !matches!(ext.as_deref(), Some("lnk" | "url")) {
            continue;
        }
        let Some(name) = path.file_stem().and_then(|s| s.to_str()) else {
            continue;
        };
        let l = name.to_lowercase();
        // The Start menu's folders also hold uninstallers and read-me files, which nobody launches from a phone.
        if l.contains("uninstall") || l.contains("readme") || l.contains("read me") {
            continue;
        }
        out.push(Choice {
            name: name.to_string(),
            target: path.to_string_lossy().into_owned(),
        });
    }
}

pub(super) fn steam_path() -> Option<PathBuf> {
    let mut buf = [0u16; 1024];
    let mut len = (buf.len() * 2) as u32;
    let r = unsafe {
        RegGetValueW(
            HKEY_CURRENT_USER,
            windows::core::w!(r"Software\Valve\Steam"),
            windows::core::w!("SteamPath"),
            RRF_RT_REG_SZ,
            None,
            Some(buf.as_mut_ptr() as _),
            Some(&mut len),
        )
    };
    if r != ERROR_SUCCESS {
        return None;
    }
    let n = (len as usize / 2).saturating_sub(1);
    Some(PathBuf::from(String::from_utf16_lossy(&buf[..n])))
}

fn games() -> Vec<Choice> {
    let Some(steam) = steam_path() else {
        return vec![];
    };
    let Ok(vdf) = std::fs::read_to_string(steam.join(r"steamapps\libraryfolders.vdf")) else {
        return vec![];
    };
    let mut out: Vec<Choice> = vec![];
    for lib in launch::library_paths(&vdf) {
        let Ok(rd) = std::fs::read_dir(Path::new(&lib).join("steamapps")) else {
            continue;
        };
        for e in rd.flatten() {
            let name = e.file_name();
            let name = name.to_string_lossy();
            if !(name.starts_with("appmanifest_") && name.ends_with(".acf")) {
                continue;
            }
            if let Ok(acf) = std::fs::read_to_string(e.path())
                && let Some(g) = launch::game(&acf)
                && !out.iter().any(|o| o.target == g.target)
            {
                out.push(g);
            }
        }
    }
    out.sort_by_key(|c| c.name.to_lowercase());
    out
}

pub fn choices() -> Choices {
    let mut apps = vec![];
    for m in start_menus() {
        shortcuts(&m, 0, &mut apps);
    }
    apps.sort_by_key(|c| c.name.to_lowercase());
    apps.dedup_by(|a, b| a.name.eq_ignore_ascii_case(&b.name));
    Choices {
        apps,
        games: games(),
    }
}

/// A shortcut is started only from inside a Start menu folder, so a button cannot run anything else.
fn in_start_menu(target: &str) -> bool {
    let p = Path::new(target);
    if p.components().any(|c| matches!(c, Component::ParentDir)) || !p.is_file() {
        return false;
    }
    let l = target.to_lowercase();
    start_menus().iter().any(|m| {
        let m = m.to_string_lossy().to_lowercase();
        l.starts_with(&m) && l[m.len()..].starts_with('\\')
    })
}

pub(super) fn open(what: &str) -> Result<(), String> {
    let w = wide(what);
    // ShellExecute needs a single-threaded apartment for shortcuts; a thread of its own keeps the helper's alone.
    std::thread::spawn(move || unsafe {
        let com = CoInitializeEx(None, COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE).is_ok();
        let r = ShellExecuteW(
            None,
            windows::core::w!("open"),
            pcwstr(&w),
            None,
            None,
            SW_SHOWNORMAL,
        );
        if com {
            CoUninitialize();
        }
        // Above 32 is success.
        r.0 as usize > 32
    })
    .join()
    .map_err(|_| "Windows did not start it".to_string())?
    .then_some(())
    .ok_or_else(|| "Windows did not start it".to_string())
}

pub fn request(op: &str, args: &Value) -> Result<Value, String> {
    match op {
        "launch.choices" => serde_json::to_value(choices()).map_err(|e| e.to_string()),
        "launch.run" => {
            let kind: Kind =
                serde_json::from_value(args["kind"].clone()).map_err(|_| "Which kind?")?;
            let target = args["target"].as_str().ok_or("What to start?")?;
            let item = launch::NewItem {
                kind,
                name: "x".into(),
                target: target.into(),
            };
            launch::check(&item).map_err(str::to_string)?;
            match kind {
                Kind::App if !in_start_menu(target) => {
                    return Err("That shortcut is not in the Start menu any more".into());
                }
                Kind::Place if target == "Game Mode" => open("ms-settings:gaming-gamemode")?,
                Kind::Place => {
                    let root = std::env::var_os("USERPROFILE").ok_or("No profile folder")?;
                    let path = PathBuf::from(root).join(target);
                    if !path.is_dir() {
                        return Err("That folder is unavailable".into());
                    }
                    open(&path.to_string_lossy())?;
                }
                Kind::App | Kind::Link => open(target)?,
                Kind::Steam => open(&format!("steam://rungameid/{target}"))?,
            }
            Ok(Value::Object(Default::default()))
        }
        _ => Err(format!("unknown request {op}")),
    }
}

#[cfg(test)]
mod tests {
    /// The real Start menu and Steam library on this PC: lists them without starting anything.
    #[test]
    fn reads_this_pc() {
        let c = super::choices();
        eprintln!(
            "{} apps, games: {:?}",
            c.apps.len(),
            c.games.iter().map(|g| &g.name).collect::<Vec<_>>()
        );
        assert!(c.apps.iter().all(|a| super::in_start_menu(&a.target)));
        assert!(!super::in_start_menu(r"C:\Windows\System32\cmd.exe"));
    }
}
