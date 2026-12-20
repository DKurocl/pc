//! User-session storage tools. Phones choose ids from snapshots, never arbitrary filesystem paths.
mod backup;
mod recycle;
pub use backup::start;

use super::{now_unix, pcwstr, wide};
use aws_lc_rs::digest::{SHA256, digest};
use serde_json::{Value, json};
use std::fs::{self, Metadata};
use std::os::windows::fs::MetadataExt;
use std::path::{Path, PathBuf};
use std::sync::{LazyLock, Mutex};
use std::time::{Duration, SystemTime};
use windows::Win32::Storage::FileSystem::{
    FILE_ATTRIBUTE_HIDDEN, FILE_ATTRIBUTE_OFFLINE, FILE_ATTRIBUTE_REPARSE_POINT,
    FILE_ATTRIBUTE_SYSTEM,
};
use windows::Win32::System::Com::CoTaskMemFree;
use windows::Win32::UI::Shell::*;

static BUSY: Mutex<()> = Mutex::new(());
const CHANGED: &str = "The files changed. Refresh before confirming again.";
const IN_USE: &str = "A storage operation is already in progress";

fn fingerprint(data: &[u8]) -> String {
    crate::proto::hex(&digest(&SHA256, data).as_ref()[..16])
}

fn local(meta: &Metadata) -> bool {
    meta.file_attributes()
        & (FILE_ATTRIBUTE_REPARSE_POINT.0 | FILE_ATTRIBUTE_SYSTEM.0 | FILE_ATTRIBUTE_OFFLINE.0)
        == 0
}

fn safe_dir(path: &Path) -> bool {
    path.is_absolute()
        && path.ancestors().all(|p| {
            fs::symlink_metadata(p).is_ok_and(|m| m.is_dir() && (p.parent().is_none() || local(&m)))
        })
}

fn known(key: &windows::core::GUID) -> Option<PathBuf> {
    unsafe {
        let p = SHGetKnownFolderPath(key, KF_FLAG_DONT_VERIFY, None).ok()?;
        let value = p.to_string().ok();
        CoTaskMemFree(Some(p.0.cast()));
        value.map(PathBuf::from)
    }
}

fn folders() -> Vec<(&'static str, PathBuf)> {
    let Some(profile) = known(&FOLDERID_Profile) else {
        return vec![];
    };
    let mut out = vec![];
    for (name, key) in [
        ("Desktop", FOLDERID_Desktop),
        ("Documents", FOLDERID_Documents),
        ("Downloads", FOLDERID_Downloads),
        ("Music", FOLDERID_Music),
        ("Pictures", FOLDERID_Pictures),
        ("Videos", FOLDERID_Videos),
    ] {
        if let Some(path) = known(&key)
            && path.parent() == Some(profile.as_path())
            && !path.ends_with("AppData")
            && safe_dir(&path)
        {
            out.push((name, path));
        }
    }
    out
}

fn listing_id(files: &[(PathBuf, Metadata)]) -> String {
    let mut data = Vec::new();
    for (path, m) in files {
        data.extend(path.as_os_str().as_encoded_bytes());
        data.push(0);
        data.extend(m.len().to_le_bytes());
        data.extend(m.creation_time().to_le_bytes());
        data.extend(m.last_write_time().to_le_bytes());
    }
    fingerprint(&data)
}

fn temporary(dir: &Path, now: SystemTime) -> Result<Vec<(PathBuf, Metadata)>, String> {
    if !safe_dir(dir) {
        return Err("The temporary folder is unavailable".into());
    }
    let mut files = vec![];
    for f in fs::read_dir(dir).map_err(|e| e.to_string())?.flatten() {
        let path = f.path();
        if !path
            .extension()
            .is_some_and(|e| e.eq_ignore_ascii_case("tmp"))
        {
            continue;
        }
        if let Ok(m) = fs::symlink_metadata(&path)
            && m.is_file()
            && local(&m)
            && m.file_attributes() & FILE_ATTRIBUTE_HIDDEN.0 == 0
            && let Ok(changed) = m.modified()
            && now
                .duration_since(changed)
                .is_ok_and(|age| age >= Duration::from_secs(7 * 86400))
        {
            files.push((path, m));
        }
    }
    files.sort_by(|a, b| a.0.cmp(&b.0));
    Ok(files)
}

fn temp_files() -> Result<Vec<(PathBuf, Metadata)>, String> {
    let dir = known(&FOLDERID_LocalAppData)
        .ok_or("No local app data")?
        .join("Temp");
    temporary(&dir, SystemTime::now())
}

fn tree(path: &Path, budget: &mut usize) -> Result<(String, u64), String> {
    if !safe_dir(path) {
        return Err(CHANGED.into());
    }
    let mut pending = vec![path.to_path_buf()];
    let mut files = vec![];
    let mut size = 0u64;
    while let Some(dir) = pending.pop() {
        let m = fs::symlink_metadata(&dir).map_err(|_| CHANGED)?;
        if !local(&m) || m.file_attributes() & FILE_ATTRIBUTE_HIDDEN.0 != 0 {
            return Err(CHANGED.into());
        }
        files.push((dir.clone(), m));
        for entry in fs::read_dir(&dir).map_err(|_| CHANGED)? {
            *budget = budget.checked_sub(1).ok_or("Too many files")?;
            let child = entry.map_err(|_| CHANGED)?.path();
            let meta = fs::symlink_metadata(&child).map_err(|_| CHANGED)?;
            if !local(&meta) || meta.file_attributes() & FILE_ATTRIBUTE_HIDDEN.0 != 0 {
                return Err(CHANGED.into());
            }
            if meta.is_dir() {
                pending.push(child);
            } else if meta.is_file() {
                size = size.saturating_add(meta.len());
                files.push((child, meta));
            }
        }
    }
    files.sort_by(|a, b| a.0.cmp(&b.0));
    Ok((listing_id(&files), size))
}

#[derive(Clone)]
struct Candidate {
    id: String,
    name: String,
    path: PathBuf,
    bytes: u64,
}

#[derive(Default)]
struct Scan {
    busy: bool,
    scanned: bool,
    message: Option<String>,
    folders: Vec<Candidate>,
}

static SCAN: LazyLock<Mutex<Scan>> = LazyLock::new(|| Mutex::new(Scan::default()));

fn scan() -> (Vec<Candidate>, usize) {
    let mut list = vec![];
    let mut skipped = 0;
    let mut budget = 150_000;
    for (group, dir) in folders() {
        let Ok(entries) = fs::read_dir(&dir) else {
            skipped += 1;
            continue;
        };
        for entry in entries.flatten() {
            let path = entry.path();
            if !entry.file_type().is_ok_and(|t| t.is_dir()) {
                continue;
            }
            if budget == 0 {
                return (list, skipped + 1);
            }
            match tree(&path, &mut budget) {
                Ok((id, bytes)) if bytes > 0 => {
                    let name = format!("{group}\\{}", entry.file_name().to_string_lossy());
                    list.push(Candidate {
                        id,
                        name,
                        path,
                        bytes,
                    });
                }
                Ok(_) => {}
                Err(_) => skipped += 1,
            }
        }
    }
    (list, skipped)
}

fn operation(action: &str, target: &str) -> Result<String, String> {
    let _lock = BUSY.try_lock().map_err(|_| IN_USE)?;
    match action {
        "scan" => {
            let (mut folders, skipped) = scan();
            folders.sort_by_key(|m| std::cmp::Reverse(m.bytes));
            folders.truncate(20);
            let mut s = SCAN.lock().unwrap();
            s.folders = folders;
            s.scanned = true;
            Ok(if skipped > 0 {
                "Some folders were skipped or the scan reached its limit."
            } else {
                "Scan complete"
            }
            .into())
        }
        "trash" => {
            let item = SCAN
                .lock()
                .unwrap()
                .folders
                .iter()
                .find(|i| i.id == target)
                .cloned()
                .ok_or(CHANGED)?;
            if !folders()
                .iter()
                .any(|(_, dir)| item.path.parent() == Some(dir.as_path()))
                || tree(&item.path, &mut 150_000)?.0 != target
            {
                return Err(CHANGED.into());
            }
            recycle::move_items(&[item.path])?;
            SCAN.lock().unwrap().folders.retain(|i| i.id != target);
            Ok("Folder moved to the Recycle Bin".into())
        }
        "temp" => {
            let files = temp_files()?;
            if files.is_empty() || listing_id(&files) != target {
                return Err(CHANGED.into());
            }
            let paths = files.into_iter().map(|f| f.0).collect::<Vec<_>>();
            recycle::move_items(&paths)?;
            Ok("Old temporary files moved to the Recycle Bin".into())
        }
        "empty" => {
            let (id, count, _) = recycle::bin()?;
            if count == 0 || id != target {
                return Err(CHANGED.into());
            }
            recycle::empty()?;
            Ok("Recycle Bin emptied".into())
        }
        _ => Err("Unknown action".into()),
    }
}

pub fn request(op: &str, args: &Value) -> Result<Value, String> {
    if op == "backup" {
        return backup::request(args);
    }
    if let Some(action) = args.get("action") {
        let action = action.as_str().ok_or("Choose an action")?.to_string();
        let target = args["id"].as_str().unwrap_or_default().to_string();
        if action != "scan"
            && (args["confirmed"] != true
                || target.len() != 32
                || !matches!(action.as_str(), "trash" | "empty" | "temp"))
        {
            return Err("Confirm the selected items".into());
        }
        let mut s = SCAN.lock().unwrap();
        if s.busy {
            return Err(IN_USE.into());
        }
        s.busy = true;
        s.message = None;
        std::thread::spawn(move || {
            let message = operation(&action, &target).unwrap_or_else(|e| e);
            let mut s = SCAN.lock().unwrap();
            s.message = Some(message);
            s.busy = false;
        });
        return Ok(json!({}));
    }
    let bin = recycle::bin()
        .ok()
        .map(|(id, count, size)| json!({"id":id,"count":count,"bytes":size}));
    let temp=temp_files().ok().map(|files|json!({"id":listing_id(&files),"count":files.len(),"bytes":files.iter().map(|f|f.1.len()).sum::<u64>()}));
    let s = SCAN.lock().unwrap();
    Ok(
        json!({"bin":bin,"temp":temp,"busy":s.busy,"message":s.message,"scanned":s.scanned,
        "folders":s.folders.iter().map(|f|json!({"id":f.id,"name":f.name,"bytes":f.bytes})).collect::<Vec<_>>()}),
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    pub fn test_dir() -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "pc-cleanup-{}-{}",
            std::process::id(),
            SystemTime::now()
                .duration_since(SystemTime::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        fs::create_dir(&dir).unwrap();
        dir
    }

    #[test]
    fn temp_is_narrow_and_confirmation_expires_when_files_change() {
        let dir = test_dir();
        let nested = dir.join("a");
        fs::create_dir(&nested).unwrap();
        fs::write(dir.join("photo.jpg"), b"test").unwrap();
        fs::write(dir.join("old.tmp"), b"temp").unwrap();
        fs::write(nested.join("old.tmp"), b"test").unwrap();
        let now = SystemTime::now();
        assert!(temporary(&dir, now).unwrap().is_empty());
        let old = temporary(&dir, now + Duration::from_secs(8 * 86400)).unwrap();
        assert_eq!(old.len(), 1);
        let (before, size) = tree(&dir, &mut 10).unwrap();
        assert_eq!(size, 12);
        fs::write(nested.join("other"), b"more").unwrap();
        assert_ne!(before, tree(&dir, &mut 10).unwrap().0);
        assert!(tree(&dir, &mut 1).is_err());
        assert!(request("cleanup", &json!({"action":"empty","confirmed":false})).is_err());
    }
}
