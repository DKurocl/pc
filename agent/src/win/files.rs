//! All filesystem access runs with the signed-in user's rights. Requests never carry a path.
mod camera;
use crate::files::{CHUNK, Command, PAGE, Sort};
use serde_json::{Value, json};
use std::collections::HashMap;
use std::fs::{self, File, Metadata, OpenOptions};
use std::io::{Read, Seek, SeekFrom};
use std::os::windows::{
    ffi::OsStrExt,
    fs::{MetadataExt, OpenOptionsExt},
    io::AsRawHandle,
};
use std::path::{Component, Path, PathBuf, Prefix};
use std::sync::{LazyLock, Mutex};
use std::time::{Duration, Instant};
use windows::Win32::{Foundation::HANDLE, Storage::FileSystem::*, System::Com::*, UI::Shell::*};
use windows::core::{GUID, Interface, PCWSTR};

const CHANGED: &str = "The item changed or expired. Open its folder again.";
const UNAVAILABLE: &str = "This local folder is unavailable";
const DRIVE_FIXED: u32 = 3;
const TTL: Duration = Duration::from_secs(30 * 60);
const LIMIT: usize = 4096;
const EXCLUDED: u32 = FILE_ATTRIBUTE_HIDDEN.0
    | FILE_ATTRIBUTE_OFFLINE.0
    | FILE_ATTRIBUTE_SYSTEM.0
    | FILE_ATTRIBUTE_REPARSE_POINT.0
    | FILE_ATTRIBUTE_RECALL_ON_OPEN.0
    | FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS.0;

fn wide(path: &Path) -> Vec<u16> {
    path.as_os_str().encode_wide().chain(Some(0)).collect()
}

fn allowed(name: &str) -> bool {
    !name.is_empty()
        && !name.starts_with(['.', '$'])
        && !name.ends_with(['.', ' '])
        && !name.contains([':', '/', '\\', '\0'])
        && !matches!(
            name.to_ascii_lowercase().as_str(),
            "windows"
                | "programdata"
                | "program files"
                | "program files (x86)"
                | "appdata"
                | "system volume information"
                | "pc agent"
                | "recovery"
                | "ntuser.dat"
                | "desktop.ini"
        )
}

fn fixed(path: &Path) -> bool {
    let mut parts = path.components();
    let Some(Component::Prefix(p)) = parts.next() else {
        return false;
    };
    let Prefix::Disk(letter) = p.kind() else {
        return false;
    };
    if parts.next() != Some(Component::RootDir) {
        return false;
    }
    let root = [u16::from(letter), 58, 92, 0];
    unsafe { GetDriveTypeW(PCWSTR(root.as_ptr())) == DRIVE_FIXED }
}

// Check every ancestor again. A junction inserted after listing must not redirect a read.
fn local(path: &Path) -> bool {
    if !fixed(path) {
        return false;
    }
    let mut current = PathBuf::new();
    for part in path.components() {
        current.push(part);
        match part {
            Component::Prefix(_) | Component::RootDir => {}
            Component::Normal(s)
                if s.to_str().is_some_and(allowed)
                    && fs::symlink_metadata(&current)
                        .is_ok_and(|m| m.file_attributes() & EXCLUDED == 0) => {}
            _ => return false,
        }
    }
    true
}

fn known(id: &GUID) -> Option<PathBuf> {
    unsafe {
        let p = SHGetKnownFolderPath(id, KF_FLAG_DONT_VERIFY, None).ok()?;
        let text = p.to_string().ok();
        CoTaskMemFree(Some(p.0.cast()));
        text.map(PathBuf::from)
    }
}

#[derive(Clone)]
struct Entry {
    path: PathBuf,
    folder: bool,
    size: u64,
    created: u64,
    modified: u64,
    recycle: bool,
}

impl Entry {
    fn from(path: PathBuf, m: &Metadata, downloads: bool) -> Option<Self> {
        let name = path.file_name()?.to_str()?;
        if !allowed(name) || m.file_attributes() & EXCLUDED != 0 || !(m.is_dir() || m.is_file()) {
            return None;
        }
        if !m.is_dir()
            && path.extension().and_then(|s| s.to_str()).is_some_and(|e| {
                matches!(
                    e.to_lowercase().as_str(),
                    "crdownload" | "part" | "tmp" | "download" | "lnk" | "url"
                )
            })
        {
            return None;
        }
        Some(Self {
            path,
            folder: m.is_dir(),
            size: m.len(),
            created: m.creation_time(),
            modified: m.last_write_time(),
            recycle: downloads && m.is_file(),
        })
    }

    fn file(&self) -> Result<File, String> {
        if self.folder || !local(&self.path) {
            return Err(CHANGED.into());
        }
        let f = OpenOptions::new()
            .read(true)
            .custom_flags(FILE_FLAG_OPEN_REPARSE_POINT.0)
            .open(&self.path)
            .map_err(|_| CHANGED)?;
        let h = HANDLE(f.as_raw_handle());
        let mut info = BY_HANDLE_FILE_INFORMATION::default();
        unsafe { GetFileInformationByHandle(h, &mut info) }.map_err(|_| CHANGED)?;
        let meta = f.metadata().map_err(|_| CHANGED)?;
        if info.nNumberOfLinks != 1
            || meta.file_attributes() & EXCLUDED != 0
            || !meta.is_file()
            || meta.len() != self.size
            || meta.creation_time() != self.created
            || meta.last_write_time() != self.modified
        {
            return Err(CHANGED.into());
        }
        let mut path = vec![0u16; 32768];
        let n = unsafe { GetFinalPathNameByHandleW(h, &mut path, FILE_NAME_NORMALIZED) } as usize;
        if n == 0 || n >= path.len() {
            return Err(CHANGED.into());
        }
        let final_name = String::from_utf16_lossy(&path[..n]);
        let expected = self.path.to_string_lossy();
        if !final_name
            .strip_prefix(r"\\?\")
            .is_some_and(|name| name.eq_ignore_ascii_case(&expected))
        {
            return Err(CHANGED.into());
        }
        Ok(f)
    }

    fn read(&self, offset: u64) -> Result<Vec<u8>, String> {
        let size = self
            .size
            .checked_sub(offset)
            .ok_or(CHANGED)?
            .min(CHUNK as u64);
        let mut f = self.file()?;
        let mut block = vec![0; size as usize];
        f.seek(SeekFrom::Start(offset))
            .and_then(|_| f.read_exact(&mut block))
            .map_err(|_| CHANGED)?;
        Ok(block)
    }
}

struct Grant {
    owner: String,
    entry: Entry,
    touched: Instant,
}
static GRANTS: LazyLock<Mutex<HashMap<String, Grant>>> = LazyLock::new(Default::default);

fn resolve(phone: &str, id: &str) -> Result<Entry, String> {
    let mut cache = GRANTS.lock().unwrap_or_else(|e| e.into_inner());
    let item = cache
        .get_mut(id)
        .filter(|g| g.owner == phone && g.touched.elapsed() < TTL)
        .ok_or(CHANGED)?;
    item.touched = Instant::now();
    Ok(item.entry.clone())
}

fn issue(phone: &str, entries: Vec<Entry>, more: bool) -> Value {
    let mut cache = GRANTS.lock().unwrap_or_else(|e| e.into_inner());
    cache.retain(|_, g| g.touched.elapsed() < TTL);
    if cache.len() + entries.len() > LIMIT {
        let mut oldest = cache
            .iter()
            .map(|(k, g)| (g.touched, k.clone()))
            .collect::<Vec<_>>();
        oldest.sort_unstable();
        for (_, id) in oldest.into_iter().take(LIMIT / 4) {
            cache.remove(&id);
        }
    }
    let mut items = Vec::new();
    for entry in entries {
        let id = crate::proto::hex(&crate::pairing::random::<16>());
        let name = entry
            .path
            .file_name()
            .unwrap_or(entry.path.as_os_str())
            .to_string_lossy();
        items.push(json!({"id":id,"name":name,"folder":entry.folder,"size":entry.size,
            "modified":(entry.modified/10_000_000).saturating_sub(11644473600),"recycle":entry.recycle}));
        cache.insert(
            id,
            Grant {
                owner: phone.to_owned(),
                entry,
                touched: Instant::now(),
            },
        );
    }
    json!({"items":items,"more":more})
}

fn recent_target(link: &Path) -> Option<Entry> {
    // Read the shortcut's stored path without invoking Resolve, its target or any network lookup.
    unsafe {
        let shortcut: IShellLinkW =
            CoCreateInstance(&ShellLink, None, CLSCTX_INPROC_SERVER).ok()?;
        let persist: IPersistFile = shortcut.cast().ok()?;
        persist.Load(PCWSTR(wide(link).as_ptr()), STGM_READ).ok()?;
        let mut target = [0u16; 2048];
        shortcut
            .GetPath(&mut target, std::ptr::null_mut(), SLGP_RAWPATH.0 as u32)
            .ok()?;
        let p = PathBuf::from(
            String::from_utf16(&target[..target.iter().position(|&v| v == 0)?]).ok()?,
        );
        if !local(&p) {
            return None;
        }
        let m = fs::symlink_metadata(&p).ok()?;
        Entry::from(p, &m, false).filter(|e| !e.folder)
    }
}

fn recent() -> Result<Vec<Entry>, String> {
    // The Windows Recent directory itself lives under AppData. Only the targets leave this function.
    let dir = known(&FOLDERID_Recent)
        .filter(|p| fixed(p))
        .ok_or(UNAVAILABLE)?;
    let mut links = fs::read_dir(dir)
        .map_err(|_| UNAVAILABLE)?
        .flatten()
        .filter_map(|d| {
            let m = d.metadata().ok()?;
            (m.is_file()
                && m.file_attributes() & EXCLUDED == 0
                && d.path().extension()?.eq_ignore_ascii_case("lnk"))
            .then(|| (m.last_write_time(), d.path()))
        })
        .collect::<Vec<_>>();
    links.sort_by_key(|v| std::cmp::Reverse(v.0));
    Ok(links
        .into_iter()
        .take(100)
        .filter_map(|(_, link)| recent_target(&link))
        .collect())
}

fn directory(path: &Path, downloads: bool) -> Result<Vec<Entry>, String> {
    if !local(path) {
        return Err(UNAVAILABLE.into());
    }
    let mut items = Vec::new();
    for d in fs::read_dir(path).map_err(|_| UNAVAILABLE)?.flatten() {
        if let Ok(m) = d.metadata()
            && let Some(e) = Entry::from(d.path(), &m, downloads)
        {
            items.push(e);
            if items.len() > 60_000 {
                return Err("This folder has over 60,000 items".into());
            }
        }
    }
    Ok(items)
}

fn sort_entries(items: &mut [Entry], sort: Sort) {
    match sort {
        Sort::Name => items.sort_by_cached_key(|e| {
            (
                !e.folder,
                e.path
                    .file_name()
                    .map(|v| v.to_string_lossy().to_lowercase()),
            )
        }),
        Sort::Newest => items.sort_by_key(|e| (e.folder, std::cmp::Reverse(e.modified))),
        Sort::Largest => items.sort_by_key(|e| (e.folder, std::cmp::Reverse(e.size))),
    }
}

fn list(phone: &str, folder: &str, sort: Sort, page: u32) -> Result<Value, String> {
    let mut entries = match folder {
        "home" => {
            let drives = unsafe { GetLogicalDrives() };
            let mut roots = Vec::new();
            for n in 0..26 {
                if drives & (1 << n) == 0 {
                    continue;
                }
                let path = PathBuf::from(format!("{}:\\", char::from(b'A' + n)));
                if fixed(&path) {
                    roots.push(Entry {
                        path,
                        folder: true,
                        size: 0,
                        created: 0,
                        modified: 0,
                        recycle: false,
                    });
                }
            }
            if let Some(path) = known(&FOLDERID_Downloads)
                && let Ok(items) = directory(&path, true)
                && let Some(last) = items
                    .into_iter()
                    .filter(|e| !e.folder)
                    .max_by_key(|e| e.modified)
            {
                roots.push(last);
            }
            return Ok(issue(phone, roots, false));
        }
        "recent" => recent()?,
        "camera" => {
            let path = known(&FOLDERID_CameraRoll).ok_or(UNAVAILABLE)?;
            let mut photos = directory(&path, false)?;
            photos.retain(|e| !e.folder && camera::photo(&e.path));
            photos
        }
        "downloads" | "screenshots" | "videos" => {
            let id = match folder {
                "downloads" => FOLDERID_Downloads,
                "screenshots" => FOLDERID_Screenshots,
                _ => FOLDERID_Videos,
            };
            let path = known(&id).ok_or(UNAVAILABLE)?;
            directory(&path, folder == "downloads")?
        }
        _ => {
            let e = resolve(phone, folder)?;
            if !e.folder {
                return Err(UNAVAILABLE.into());
            }
            if e.created != 0
                && !fs::symlink_metadata(&e.path)
                    .is_ok_and(|m| m.creation_time() == e.created && m.is_dir())
            {
                return Err(CHANGED.into());
            }
            directory(&e.path, false)?
        }
    };
    if folder != "recent" || sort != Sort::Newest {
        sort_entries(&mut entries, sort);
    }
    let offset = page as usize * PAGE;
    let more = entries.len() > offset + PAGE;
    Ok(issue(
        phone,
        entries.into_iter().skip(offset).take(PAGE).collect(),
        more,
    ))
}

fn recycle(e: &Entry) -> Result<(), String> {
    if !e.recycle || e.folder || known(&FOLDERID_Downloads).as_deref() != e.path.parent() {
        return Err("Only individual files in Downloads can be recycled".into());
    }
    let _open = e.file()?;
    let run = || -> windows::core::Result<bool> {
        unsafe {
            let item: IShellItem =
                SHCreateItemFromParsingName(PCWSTR(wide(&e.path).as_ptr()), None)?;
            let op: IFileOperation = CoCreateInstance(&FileOperation, None, CLSCTX_INPROC_SERVER)?;
            op.SetOperationFlags(
                FOFX_RECYCLEONDELETE
                    | FOFX_ADDUNDORECORD
                    | FOF_WANTNUKEWARNING
                    | FOF_NOCONFIRMATION
                    | FOF_NOERRORUI
                    | FOF_SILENT
                    | FOFX_EARLYFAILURE,
            )?;
            op.DeleteItem(&item, None)?;
            op.PerformOperations()?;
            Ok(!op.GetAnyOperationsAborted()?.as_bool())
        }
    };
    if run().unwrap_or(false) && !e.path.try_exists().unwrap_or(true) {
        Ok(())
    } else {
        Err("Windows could not move this file to the Recycle Bin".into())
    }
}

pub fn request(args: Value) -> Result<Value, String> {
    super::mirror::available()?;
    let phone = args["phone"]
        .as_str()
        .filter(|s| !s.is_empty())
        .ok_or(CHANGED)?;
    let cmd: Command = serde_json::from_value(args["command"].clone()).map_err(|_| CHANGED)?;
    if matches!(cmd, Command::Camera {}) {
        camera::ask()?;
        return Ok(json!({}));
    }
    if let Command::Read { id, offset } = cmd {
        let data = resolve(phone, &id)?.read(offset)?;
        super::mirror::available()?;
        return Ok(json!({"data":crate::proto::base64(&data)}));
    }
    unsafe { CoInitializeEx(None, COINIT_APARTMENTTHREADED) }
        .ok()
        .map_err(|_| UNAVAILABLE)?;
    let result = match cmd {
        Command::List { folder, sort, page } => list(phone, &folder, sort, page),
        Command::Recycle { id, confirm: true } => resolve(phone, &id)
            .and_then(|e| recycle(&e))
            .map(|_| json!({})),
        _ => Err(CHANGED.into()),
    };
    unsafe { CoUninitialize() };
    super::mirror::available()?;
    result
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn no_paths_or_hidden_areas() {
        for name in [
            "..",
            ".ssh",
            "AppData",
            "$Recycle.Bin",
            "D:",
            "file.txt:stream",
            "Windows",
            "folder\\file",
            "test.",
        ] {
            assert!(!allowed(name));
        }
        assert!(!fixed(Path::new(r"\\server\share")));
    }

    #[test]
    fn grants_are_bound_to_phone_and_snapshot() {
        // Only a private synthetic file created by this test. Never enumerate a real user folder.
        let folder = std::env::current_dir()
            .unwrap()
            .join(format!("test-data-{}", std::process::id()));
        fs::create_dir(&folder).unwrap();
        let path = folder.join("sample.bin");
        let mut bytes = vec![9u8; CHUNK + 3];
        bytes[CHUNK..].copy_from_slice(&[1, 2, 3]);
        fs::write(&path, &bytes).unwrap();
        let entry = Entry::from(path.clone(), &fs::metadata(&path).unwrap(), false).unwrap();
        let list = issue("a", vec![entry], false);
        let id = list["items"][0]["id"].as_str().unwrap();
        assert!(resolve("b", id).is_err());
        let file = resolve("a", id).unwrap();
        assert_eq!(file.read(CHUNK as u64).unwrap(), [1, 2, 3]);
        assert_eq!(file.read(0).unwrap().len(), CHUNK);
        assert!(file.read((CHUNK + 4) as u64).is_err());
        fs::write(&path, [7]).unwrap();
        assert!(file.read(0).is_err());
        fs::remove_file(path).unwrap();
        fs::remove_dir(folder).unwrap();
    }
}
