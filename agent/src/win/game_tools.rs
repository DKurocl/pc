//! Additional game stores and explicit local shortcuts. None of these paths come from the phone.
mod frames;
pub(super) mod mode;
use super::{launch, mirror, sensors};
use crate::game_tools::Action;
use crate::input::{CTRL, Input, SHIFT, WIN};
use aws_lc_rs::digest::{SHA256, digest};
use serde_json::{Value, json};
use std::io::Read;
use std::os::windows::fs::MetadataExt;
use std::path::{Component, Path, PathBuf, Prefix};
use windows::Win32::Foundation::{ERROR_NO_MORE_ITEMS, ERROR_SUCCESS};
use windows::Win32::System::Registry::{
    HKEY, HKEY_LOCAL_MACHINE, KEY_ENUMERATE_SUB_KEYS, RegCloseKey, RegEnumKeyExW, RegOpenKeyExW,
};
use windows::core::{HSTRING, PWSTR};

struct Item {
    kind: &'static str,
    id: String,
    name: String,
    target: String,
}

impl Item {
    fn new(kind: &'static str, name: &str, target: String, extra: &[u8]) -> Option<Self> {
        let name: String = name
            .trim()
            .chars()
            .filter(|c| !c.is_control())
            .take(160)
            .collect();
        if name.is_empty() || target.is_empty() || target.contains('\0') {
            return None;
        }
        let mut key = format!("{kind}\0{name}\0{target}\0").into_bytes();
        key.extend_from_slice(extra);
        let id = crate::proto::hex(&digest(&SHA256, &key).as_ref()[..16]);
        Some(Self {
            kind,
            id,
            name,
            target,
        })
    }

    fn row(&self) -> Value {
        json!({"id":self.id,"kind":self.kind,"name":self.name})
    }
}

fn local(path: &Path) -> bool {
    path.is_absolute()
        && matches!(path.components().next(), Some(Component::Prefix(p)) if matches!(p.kind(),Prefix::Disk(_)))
}

fn ordinary(path: &Path, dir: bool) -> bool {
    const REPARSE: u32 = 0x400;
    path.symlink_metadata().is_ok_and(|m| {
        m.file_attributes() & REPARSE == 0 && if dir { m.is_dir() } else { m.is_file() }
    })
}

fn read(path: &Path) -> Option<Vec<u8>> {
    const LIMIT: u64 = 2 * 1024 * 1024;
    if !ordinary(path, false) {
        return None;
    }
    let mut bytes = vec![];
    std::fs::File::open(path)
        .ok()?
        .take(LIMIT + 1)
        .read_to_end(&mut bytes)
        .ok()?;
    (bytes.len() as u64 <= LIMIT).then_some(bytes)
}

fn epic_uri(item: &Value) -> Option<String> {
    if item["bIsIncompleteInstall"] == true || item["bIsApplication"] == false {
        return None;
    }
    let field = |k: &str| {
        item[k].as_str().filter(|s| {
            !s.is_empty()
                && s.len() <= 128
                && s.bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b"_-.".contains(&b))
        })
    };
    let space = field("CatalogNamespace")?;
    let catalog = field("CatalogItemId")?;
    let artifact = field("AppName")?;
    Some(format!(
        "com.epicgames.launcher://apps/{space}%3A{catalog}%3A{artifact}?action=launch&silent=true"
    ))
}

fn epic(path: &Path) -> Option<Item> {
    let data = read(path)?;
    let value: Value =
        serde_json::from_slice(data.strip_prefix(&[0xef, 0xbb, 0xbf]).unwrap_or(&data)).ok()?;
    let dir = Path::new(value["InstallLocation"].as_str()?);
    if !local(dir) || !dir.is_dir() {
        return None;
    }
    Item::new(
        "epic",
        value["DisplayName"].as_str()?,
        epic_uri(&value)?,
        &[],
    )
}

fn command(path: &Path) -> Option<Item> {
    let content = read(path)?;
    if content.is_empty() {
        return None;
    }
    Item::new(
        "command",
        path.file_stem()?.to_str()?,
        path.to_str()?.into(),
        &content,
    )
}

fn files(root: &str, sub: &str, ext: &str, parse: fn(&Path) -> Option<Item>, out: &mut Vec<Item>) {
    let Some(base) = std::env::var_os(root) else {
        return;
    };
    let dir = PathBuf::from(base).join(sub);
    if !local(&dir) || !ordinary(&dir, true) {
        return;
    }
    let Ok(rd) = std::fs::read_dir(dir) else {
        return;
    };
    for entry in rd.flatten() {
        let path = entry.path();
        if path
            .extension()
            .is_some_and(|s| s.eq_ignore_ascii_case(ext))
            && let Some(item) = parse(&path)
        {
            out.push(item);
        }
    }
}

fn gog_entry(key: &str) -> Option<Item> {
    let dir = PathBuf::from(sensors::reg_string(key, "path"));
    let exe = PathBuf::from(sensors::reg_string(key, "exe"));
    if !local(&dir) || !local(&exe) || !exe.extension()?.eq_ignore_ascii_case("exe") {
        return None;
    }
    if !ordinary(&exe, false)
        || !exe
            .canonicalize()
            .ok()?
            .starts_with(dir.canonicalize().ok()?)
    {
        return None;
    }
    Item::new(
        "gog",
        &sensors::reg_string(key, "gameName"),
        exe.to_str()?.into(),
        &[],
    )
}

fn gog(key: &str, out: &mut Vec<Item>) {
    let mut root = HKEY::default();
    if unsafe {
        RegOpenKeyExW(
            HKEY_LOCAL_MACHINE,
            &HSTRING::from(key),
            None,
            KEY_ENUMERATE_SUB_KEYS,
            &mut root,
        )
    } != ERROR_SUCCESS
    {
        return;
    }
    for idx in 0..4096 {
        let mut id = [0u16; 64];
        let mut len = id.len() as u32;
        let status = unsafe {
            RegEnumKeyExW(
                root,
                idx,
                Some(PWSTR(id.as_mut_ptr())),
                &mut len,
                None,
                None,
                None,
                None,
            )
        };
        if status == ERROR_NO_MORE_ITEMS {
            break;
        }
        if status != ERROR_SUCCESS {
            continue;
        }
        let name = String::from_utf16_lossy(&id[..len as usize]);
        if !name.is_empty()
            && name.bytes().all(|b| b.is_ascii_digit())
            && let Some(item) = gog_entry(&format!("{key}\\{name}"))
        {
            out.push(item);
        }
    }
    let _ = unsafe { RegCloseKey(root) };
}

fn list() -> Vec<Item> {
    let mut items = vec![];
    files(
        "ProgramData",
        r"Epic\EpicGamesLauncher\Data\Manifests",
        "item",
        epic,
        &mut items,
    );
    files(
        "LOCALAPPDATA",
        r"PC Agent\Commands",
        "lnk",
        command,
        &mut items,
    );
    for key in [
        r"SOFTWARE\WOW6432Node\GOG.com\Games",
        r"SOFTWARE\GOG.com\Games",
    ] {
        gog(key, &mut items);
    }
    items.sort_by_cached_key(|i| (i.kind, i.name.to_lowercase(), i.id.clone()));
    items.dedup_by(|a, b| a.id == b.id);
    items
}

fn discord_control(items: &Value) -> Result<Option<&Value>, String> {
    let missing = "Show one Discord microphone control before launching";
    let mut buttons = items["items"]
        .as_array()
        .ok_or(missing)?
        .iter()
        .filter(|v| matches!(v["action"].as_str(), Some("mute" | "unmute")));
    let button = buttons.next().ok_or(missing)?;
    if buttons.next().is_some() || button["id"].as_str().is_none() {
        return Err(missing.into());
    }
    Ok((button["action"] == "mute").then_some(button))
}

pub(super) fn mute_discord() -> Result<(), String> {
    let state = super::studio::request("discord", &json!({}))?;
    if let Some(button) = discord_control(&state)? {
        super::studio::request("discord", button)?;
    }
    Ok(())
}

pub fn request(args: Value) -> Result<Value, String> {
    mirror::available()?;
    if args.is_null() {
        let rows: Vec<Value> = list().iter().map(Item::row).collect();
        mirror::available()?;
        let v = json!({"items":rows,"presentMon":frames::program().is_some()});
        if v.to_string().len() > 3 * 1024 * 1024 {
            return Err("Too many shortcuts to display".into());
        }
        return Ok(v);
    }
    match Action::checked(args)? {
        Action::Run { id, .. } => {
            let item = list()
                .into_iter()
                .find(|i| i.id == id)
                .ok_or("The game or shortcut changed. Refresh and try again.")?;
            mirror::available()?;
            launch::open(&item.target)?;
            Ok(json!({}))
        }
        Action::Reset { .. } => {
            if !super::input::apply(&[Input::Key {
                mods: WIN | CTRL | SHIFT,
                vk: b'B',
            }]) {
                return Err("Windows refused the graphics reset shortcut".into());
            }
            Ok(json!({}))
        }
        Action::Frames {} => frames::sample(),
        Action::Settings {} => mode::settings(None),
        Action::GameMode { enabled } => mode::settings(Some(enabled)),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn never_unmute_discord_when_applying_a_profile() {
        let button = json!({"id":"mic","action":"mute"});
        let on = json!({"items":[button]});
        assert_eq!(discord_control(&on).unwrap(), Some(&button));
        let off = json!({"items":[{"id":"mic","action":"unmute"}]});
        assert_eq!(discord_control(&off).unwrap(), None);
        assert!(discord_control(&json!({"items":[button,button]})).is_err());
        assert!(discord_control(&json!({"items":[]})).is_err());
    }

    #[test]
    fn epic_accepts_only_complete_manifests_with_safe_identifiers() {
        let mut m = json!({"CatalogNamespace":"aa","CatalogItemId":"7b","AppName":"run_2"});
        assert_eq!(
            epic_uri(&m).unwrap(),
            "com.epicgames.launcher://apps/aa%3A7b%3Arun_2?action=launch&silent=true"
        );
        m["bIsIncompleteInstall"] = json!(true);
        assert_eq!(epic_uri(&m), None);
        m["bIsIncompleteInstall"] = json!(false);
        m["AppName"] = json!("game?other=1");
        assert_eq!(epic_uri(&m), None);
    }

    #[test]
    fn local_shortcuts_are_bound_to_their_bytes() {
        let item = |bytes: &[u8]| {
            Item::new("command", "Setup", r"C:\Local\Setup.lnk".to_string(), bytes).unwrap()
        };
        let old = item(b"first");
        assert_ne!(old.id, item(b"other").id);
        assert!(!old.row().to_string().contains("Local"));
        assert_eq!(old.id.len(), 32);
        assert!(!local(Path::new(r"\\server\share\game.exe")));
    }
}
