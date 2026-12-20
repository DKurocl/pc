//! Steam writes its own snapshots on disk. No account ID, process path or window title leaves this helper.
use crate::games::{Command, Profile, game_id};
use crate::launch::{Kv, library_paths, parse_kv};
use serde::Serialize;
use serde_json::{Value, json};
use std::collections::BTreeMap;
use std::io::Read;
use std::path::{Component, Path, PathBuf, Prefix};
use std::sync::Mutex;
use std::time::Duration;
use windows::Win32::Foundation::ERROR_SUCCESS;
use windows::Win32::System::Registry::{HKEY_CURRENT_USER, RRF_RT_REG_DWORD, RegGetValueW};
use windows::Win32::UI::WindowsAndMessaging::{GetForegroundWindow, GetWindowThreadProcessId};
use windows::core::w;

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Game {
    id: String,
    name: String,
    ready: bool,
    build: u64,
    size: u64,
    updated: u64,
    last_played: Option<u64>,
    minutes: Option<u32>,
    downloaded: u64,
    total: u64,
    staged: u64,
    stage_total: u64,
}

fn manifest(acf: &str, id: &str, stats: Option<&Kv>) -> Option<Game> {
    let (key, app) = parse_kv(acf)?;
    if !key.eq_ignore_ascii_case("AppState") || app.text("appid")? != id || !game_id(id) {
        return None;
    }
    let name: String = app
        .text("name")?
        .trim()
        .chars()
        .filter(|c| !c.is_control())
        .take(160)
        .collect();
    let flags: u32 = app.text("StateFlags")?.parse().ok()?;
    if name.is_empty() || flags == 0 || flags == 1 {
        return None;
    }
    // Steam keeps the previous totals even after the current build has finished.
    let ready = flags & 4 != 0 && flags & (2 | 1024 | 0x7f0000) == 0;
    let read = |key| {
        app.text(key)
            .and_then(|s| s.parse::<u64>().ok())
            .unwrap_or(0)
            .min(i64::MAX as u64)
    };
    let total = if ready { 0 } else { read("BytesToDownload") };
    let stage_total = if ready { 0 } else { read("BytesToStage") };
    let user = stats.and_then(|apps| apps.get(id));
    Some(Game {
        id: id.into(),
        name,
        ready,
        build: read("buildid"),
        size: read("SizeOnDisk"),
        updated: read("LastUpdated"),
        last_played: user
            .and_then(|v| v.text("LastPlayed")?.parse::<u32>().ok())
            .filter(|&v| v > 0)
            .map(u64::from),
        minutes: user.and_then(|v| v.text("Playtime")?.parse().ok()),
        downloaded: read("BytesDownloaded").min(total),
        total,
        staged: read("BytesStaged").min(stage_total),
        stage_total,
    })
}

fn active_user() -> Option<u32> {
    let mut id = 0u32;
    let mut len = size_of::<u32>() as u32;
    let rc = unsafe {
        RegGetValueW(
            HKEY_CURRENT_USER,
            w!(r"Software\Valve\Steam\ActiveProcess"),
            w!("ActiveUser"),
            RRF_RT_REG_DWORD,
            None,
            Some((&mut id as *mut u32).cast()),
            Some(&mut len),
        )
    };
    (rc == ERROR_SUCCESS && id != 0).then_some(id)
}

fn read(path: &Path, mb: u64) -> Option<String> {
    let max = mb * 1024 * 1024;
    let file = std::fs::File::open(path).ok()?;
    let info = file.metadata().ok()?;
    if !info.is_file() || info.len() > max {
        return None;
    }
    let mut s = String::new();
    file.take(max + 1).read_to_string(&mut s).ok()?;
    (s.len() as u64 <= max).then_some(s)
}

fn apps(config: &Kv) -> Option<&Kv> {
    config
        .get("software")?
        .get("valve")?
        .get("steam")?
        .get("apps")
}

fn local(p: &Path) -> bool {
    p.is_absolute()
        && matches!(p.components().next(), Some(Component::Prefix(x)) if matches!(x.kind(), Prefix::Disk(_)))
}

fn folders(root: &Path) -> Vec<PathBuf> {
    let main = root.join("steamapps");
    let mut dirs = vec![main.clone()];
    if let Some(vdf) = read(&main.join("libraryfolders.vdf"), 4) {
        for lib in library_paths(&vdf) {
            let dir = Path::new(&lib).join("steamapps");
            if local(&dir) && !dirs.contains(&dir) {
                dirs.push(dir);
            }
        }
    }
    dirs
}

fn library(root: &Path) -> Vec<Game> {
    let config = active_user()
        .and_then(|id| {
            read(
                &root
                    .join("userdata")
                    .join(id.to_string())
                    .join(r"config\localconfig.vdf"),
                32,
            )
        })
        .and_then(|s| parse_kv(&s));
    let stats = config.as_ref().and_then(|(_, kv)| apps(kv));
    let mut found = BTreeMap::new();
    for dir in folders(root) {
        let Ok(rd) = std::fs::read_dir(dir) else {
            continue;
        };
        for e in rd.flatten() {
            let name = e.file_name();
            let Some(id) = name
                .to_str()
                .and_then(|n| n.strip_prefix("appmanifest_")?.strip_suffix(".acf"))
            else {
                continue;
            };
            if game_id(id)
                && !found.contains_key(id)
                && e.file_type().is_ok_and(|f| f.is_file())
                && let Some(game) = read(&e.path(), 4).and_then(|acf| manifest(&acf, id, stats))
            {
                found.insert(id.to_owned(), game);
            }
        }
    }
    found.into_values().collect()
}

fn launch(
    root: &Path,
    id: &str,
    profile: Option<Profile>,
    audio: &super::audio::Audio,
) -> Result<Value, String> {
    let installed = folders(root).iter().any(|dir| {
        read(&dir.join(format!("appmanifest_{id}.acf")), 4)
            .and_then(|acf| manifest(&acf, id, None))
            .is_some_and(|g| g.ready)
    });
    if !installed {
        return Err("This game is no longer ready to play".into());
    }
    super::mirror::available()?;
    if let Some(p) = profile {
        if p.discord_mute {
            super::game_tools::mute_discord()?;
        }
        super::modes::stable(|| {
            if let Some(hz) = p.hz {
                super::display::request("display.refresh", &json!({"hz":hz}))?;
            }
            if let Some(on) = p.hdr {
                super::display::request("display.hdr", &json!({"on":on}))?;
            }
            if let Some(id) = p.output {
                audio.set_output(&id)?;
            }
            if let Some(muted) = p.mic_muted {
                audio.set_mic(None, Some(muted))?;
            }
            Ok(())
        })
        .map_err(|e| format!("{e}. Check changes already applied on the PC."))?;
    }
    super::launch::request("launch.run", &json!({"kind":"steam","target":id}))
}

// Off by default. A generation number retires the previous sampler even if quickly toggled off/on.
#[derive(Default)]
struct Usage {
    generation: u64,
    enabled: bool,
    seconds: BTreeMap<String, u64>,
}

impl Usage {
    fn set(&mut self, enabled: bool) -> Option<u64> {
        if enabled == self.enabled {
            return None;
        }
        self.enabled = enabled;
        self.generation += 1;
        self.seconds.clear();
        enabled.then_some(self.generation)
    }

    fn record(&mut self, generation: u64, exe: Option<String>) -> bool {
        if !self.enabled || self.generation != generation {
            return false;
        }
        if let Some(exe) = exe
            && (self.seconds.len() < 512 || self.seconds.contains_key(&exe))
        {
            *self.seconds.entry(exe).or_default() += SAMPLE;
        }
        true
    }
}

const SAMPLE: u64 = 5;
static USAGE: Mutex<Usage> = Mutex::new(Usage {
    generation: 0,
    enabled: false,
    seconds: BTreeMap::new(),
});

fn usage() -> std::sync::MutexGuard<'static, Usage> {
    USAGE.lock().unwrap_or_else(|e| e.into_inner())
}

fn active_app() -> Option<String> {
    super::mirror::available().ok()?;
    if super::power::idle_seconds().ok()? >= 300 {
        return None;
    }
    let mut pid = 0;
    let w = unsafe { GetForegroundWindow() };
    if w.0.is_null() {
        return None;
    }
    unsafe {
        GetWindowThreadProcessId(w, Some(&mut pid));
    }
    let (path, _) = super::audio::program(pid)?;
    Some(path.rsplit('\\').next()?.to_owned())
}

pub(super) fn clear() {
    usage().set(false);
}

fn tracking(enabled: bool) -> Result<(), String> {
    let mut state = usage();
    let Some(generation) = state.set(enabled) else {
        return Ok(());
    };
    std::thread::Builder::new()
        .spawn(move || {
            loop {
                std::thread::sleep(Duration::from_secs(SAMPLE));
                let mut state = usage();
                if state.generation != generation || !state.record(generation, active_app()) {
                    break;
                }
            }
        })
        .map_err(|e| {
            state.set(false);
            e.to_string()
        })?;
    Ok(())
}

pub fn request(args: Value, audio: &super::audio::Audio) -> Result<Value, String> {
    super::mirror::available()?;
    let root = super::launch::steam_path().filter(|p| local(p));
    if !args.is_null() {
        return match Command::checked(args)? {
            Command::Launch { id, profile } => launch(
                root.as_deref().ok_or("Steam is unavailable")?,
                &id,
                profile,
                audio,
            ),
            Command::ScreenTime { enabled } => {
                tracking(enabled)?;
                Ok(json!({}))
            }
        };
    }
    let games = root.as_deref().map(library).unwrap_or_default();
    super::mirror::available()?;
    let state = usage();
    let result = json!({"steam":root.is_some(), "games":games, "tracking":state.enabled, "seconds":state.seconds});
    if result.to_string().len() > 3 * 1024 * 1024 {
        return Err("Steam library too large to show".into());
    }
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn matches_the_active_steam_users_playtime_and_ignores_old_progress() {
        let config = r#""UserLocalConfigStore" { "Software" { "Valve" { "Steam" { "Apps" {
            "100" { "Playtime" "1325" "LastPlayed" "1766020700" } } } } } }"#;
        let (_, config) = parse_kv(config).unwrap();
        let acf = r#""AppState" { "appid" "100" "name" "Skyline Rally" "StateFlags" "4" "BuildId" "1094"
            "SizeOnDisk" "18253611008" "LastUpdated" "1766000700" "BytesDownloaded" "500" "BytesToDownload" "500" }"#;
        let g = manifest(acf, "100", apps(&config)).unwrap();
        let fixture: Value =
            serde_json::from_str(include_str!("../../../protocol/fixtures/games.json")).unwrap();
        assert_eq!(json!(g), fixture["games"][0]);
        assert!(manifest(acf, "101", None).is_none());
        assert!(manifest(acf, "100", None).unwrap().minutes.is_none());
    }

    #[test]
    fn download_is_not_a_playable_build() {
        let acf = r#""AppState" { "appid" "202" "name" "Orbital Run" "StateFlags" "1030" "BuildId" "213"
            "SizeOnDisk" "1145044992" "LastUpdated" "1765600700" "BytesDownloaded" "3221225472"
            "BytesToDownload" "5368709120" "BytesToStage" "8589934592" }"#;
        let fixture: Value =
            serde_json::from_str(include_str!("../../../protocol/fixtures/games.json")).unwrap();
        assert_eq!(
            json!(manifest(acf, "202", None).unwrap()),
            fixture["games"][1]
        );
    }

    #[test]
    fn no_time_when_idle_and_no_retained_usage_after_opt_out() {
        let mut s = Usage::default();
        let g = s.set(true).unwrap();
        assert!(s.record(g, None));
        assert!(s.record(g, Some("skyline.exe".into())));
        assert_eq!(s.seconds["skyline.exe"], 5);
        s.set(false);
        assert!(s.seconds.is_empty());
        s.set(true);
        assert!(!s.record(g, Some("skyline.exe".into())));
    }
}
