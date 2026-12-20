//! One daily full copy to a different local volume. The helper remembers the plan while the phone is away.
use super::*;
use serde::{Deserialize, Serialize};
use std::fs::File;
use std::sync::Condvar;
use windows::Win32::Storage::FileSystem::{
    GetDriveTypeW, GetLogicalDrives, GetVolumeNameForVolumeMountPointW, MoveFileW,
};

#[derive(Clone, Serialize, Deserialize)]
struct Plan {
    source: String,
    drive: String,
    minute: i64,
}
#[derive(Default, Clone, Serialize, Deserialize)]
struct Status {
    plan: Option<Plan>,
    day: Option<i64>,
    last: Option<i64>,
    message: Option<String>,
    busy: bool,
}

static STATUS: LazyLock<Mutex<Status>> = LazyLock::new(|| Mutex::new(Status::default()));
static WAKE: Condvar = Condvar::new();

fn settings() -> Result<PathBuf, String> {
    let local = known(&FOLDERID_LocalAppData).ok_or("No local app folder")?;
    let dir = local.join(super::super::DISPLAY_NAME);
    if !dir.exists() {
        fs::create_dir(&dir).map_err(|e| e.to_string())?;
    }
    if !safe_dir(&dir) {
        return Err("The PC Agent settings folder is unavailable".into());
    }
    Ok(dir.join("backup.json"))
}

fn save(s: &Status) -> Result<(), String> {
    let dest = settings()?;
    let tmp = dest.with_extension("new");
    let data = serde_json::to_vec(s).map_err(|e| e.to_string())?;
    if tmp.try_exists().unwrap_or(true)
        && !fs::symlink_metadata(&tmp).is_ok_and(|m| m.is_file() && local(&m))
    {
        return Err("The backup settings file is unavailable".into());
    }
    fs::write(&tmp, data)
        .and_then(|()| fs::rename(tmp, dest))
        .map_err(|e| e.to_string())
}

fn volume(root: &str) -> Option<String> {
    let mut id = [0u16; 64];
    unsafe {
        let path = wide(root);
        if !matches!(GetDriveTypeW(pcwstr(&path)), 2 | 3) {
            return None;
        }
        GetVolumeNameForVolumeMountPointW(pcwstr(&path), &mut id).ok()?;
    }
    Some(fingerprint(String::from_utf16_lossy(&id).as_bytes()))
}

fn drives() -> Vec<(String, String)> {
    let Some(home) = known(&FOLDERID_Profile) else {
        return vec![];
    };
    let Some(src) = home
        .ancestors()
        .last()
        .and_then(|p| p.to_str())
        .and_then(volume)
    else {
        return vec![];
    };
    let mask = unsafe { GetLogicalDrives() };
    (0..26)
        .filter(|i| mask & (1 << i) != 0)
        .filter_map(|i| {
            let root = format!("{}:\\", (b'A' + i) as char);
            let id = volume(&root)?;
            (id != src).then_some((id, root))
        })
        .collect()
}

fn resolve(plan: &Plan) -> Result<(PathBuf, PathBuf), String> {
    if !(0..1440).contains(&plan.minute) {
        return Err("Choose a time".into());
    }
    let source = folders()
        .into_iter()
        .find(|(name, _)| *name == plan.source)
        .ok_or("Source folder unavailable")?
        .1;
    let root = drives()
        .into_iter()
        .find(|(id, _)| id == &plan.drive)
        .ok_or("Connect the other drive")?
        .1;
    Ok((source, PathBuf::from(root).join("PC backups")))
}

fn copy_tree(source: &Path, target: &Path) -> Result<u64, String> {
    let mut count = 0u64;
    let mut pending = vec![(source.to_path_buf(), target.to_path_buf())];
    while let Some((src, dst)) = pending.pop() {
        if !safe_dir(&src) || !safe_dir(&dst) {
            return Err("A folder changed during the backup".into());
        }
        for entry in fs::read_dir(&src).map_err(|e| e.to_string())? {
            let entry = entry.map_err(|e| e.to_string())?;
            let from = entry.path();
            let to = dst.join(entry.file_name());
            let m = fs::symlink_metadata(&from).map_err(|e| e.to_string())?;
            if !local(&m) {
                if entry.file_name().eq_ignore_ascii_case("desktop.ini") {
                    continue;
                }
                return Err("A link, system file or offline item cannot be copied".into());
            }
            if m.is_dir() {
                fs::create_dir(&to).map_err(|e| e.to_string())?;
                pending.push((from, to));
            } else if m.is_file() {
                let mut input = File::open(&from).map_err(|e| e.to_string())?;
                let mut output = File::create_new(&to).map_err(|e| e.to_string())?;
                let n = std::io::copy(&mut input, &mut output).map_err(|e| e.to_string())?;
                let end = input.metadata().map_err(|e| e.to_string())?;
                if n != m.len() || end.last_write_time() != m.last_write_time() {
                    return Err("A file changed during the backup".into());
                }
                if let Ok(time) = m.modified() {
                    output.set_modified(time).map_err(|e| e.to_string())?;
                }
                output.sync_all().map_err(|e| e.to_string())?;
                count += 1;
            }
        }
    }
    Ok(count)
}

fn copy(plan: &Plan) -> Result<String, String> {
    let _guard = BUSY.lock().unwrap();
    let (src, dest) = resolve(plan)?;
    if !dest.exists() {
        fs::create_dir(&dest).map_err(|e| e.to_string())?;
    }
    if !safe_dir(&dest) {
        return Err("Check the PC backups folder".into());
    }
    let name = format!("{}-{}", plan.source, now_unix());
    let partial = dest.join(format!("{name}.partial"));
    let complete = dest.join(&name);
    fs::create_dir(&partial).map_err(|e| e.to_string())?;
    let count = copy_tree(&src, &partial)?;
    // MoveFileW will not replace an existing destination.
    unsafe {
        MoveFileW(
            pcwstr(&wide(&partial.to_string_lossy())),
            pcwstr(&wide(&complete.to_string_lossy())),
        )
    }
    .map_err(|e| e.to_string())?;
    Ok(format!("Copied {count} files to {}", complete.display()))
}

fn local_time() -> i64 {
    now_unix() + super::super::power::utc_offset()
}
fn due(plan: &Plan, last: Option<i64>, now: i64) -> bool {
    last != Some(now / 86400) && now % 86400 >= plan.minute * 60
}

fn begin(s: &mut Status) -> Result<(), String> {
    let plan = s.plan.clone().ok_or("Save a schedule first")?;
    let mut next = s.clone();
    next.busy = true;
    next.day = Some(local_time() / 86400);
    next.message = Some("Copying files".into());
    save(&next)?;
    *s = next;
    std::thread::spawn(move || {
        let message = copy(&plan).unwrap_or_else(|e| format!("Backup incomplete. {e}"));
        let mut state = STATUS.lock().unwrap();
        state.busy = false;
        state.last = Some(now_unix());
        state.message = Some(message);
        if save(&state).is_err() {
            state.message = Some("Could not save the backup result".into());
        }
        WAKE.notify_one();
    });
    Ok(())
}

pub fn start() {
    if let Ok(file) = settings()
        && let Ok(data) = fs::read(file)
        && let Ok(mut s) = serde_json::from_slice::<Status>(&data)
    {
        if s.busy {
            s.busy = false;
            s.message = Some("The previous backup was interrupted".into());
        }
        *STATUS.lock().unwrap() = s;
    }
    std::thread::spawn(|| {
        let mut s = STATUS.lock().unwrap();
        loop {
            if s.plan.is_none() || s.busy {
                s = WAKE.wait(s).unwrap();
                continue;
            }
            if let Some(ref plan) = s.plan
                && due(plan, s.day, local_time())
                && let Err(e) = begin(&mut s)
            {
                s.message = Some(e);
            }
            s = WAKE.wait_timeout(s, Duration::from_secs(60)).unwrap().0;
        }
    });
}

pub fn request(args: &Value) -> Result<Value, String> {
    let mut s = STATUS.lock().unwrap();
    if let Some(action) = args.get("action") {
        if args["confirmed"] != true || s.busy {
            return Err("Confirm the change when the backup is idle".into());
        }
        match action.as_str() {
            Some("run") => begin(&mut s)?,
            Some("save") | Some("stop") => {
                let mut next = s.clone();
                if action == "save" {
                    let plan: Plan = serde_json::from_value(args.clone())
                        .map_err(|_| "Choose a folder, a drive and a time")?;
                    resolve(&plan)?;
                    next.day = due(&plan, None, local_time()).then(|| local_time() / 86400);
                    next.plan = Some(plan);
                } else {
                    next.plan = None;
                }
                save(&next)?;
                *s = next;
                WAKE.notify_one();
            }
            _ => return Err("Unknown backup action".into()),
        }
        return Ok(json!({}));
    }
    let sources = folders()
        .into_iter()
        .map(|(name, _)| name)
        .collect::<Vec<_>>();
    let targets = drives()
        .into_iter()
        .map(|(id, root)| json!({"id":id,"name":root}))
        .collect::<Vec<_>>();
    Ok(
        json!({"sources":sources,"drives":targets,"plan":s.plan,"busy":s.busy,"last":s.last,"message":s.message}),
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn backup_schedule_and_no_overwrites() {
        let plan = Plan {
            source: "Pictures".into(),
            drive: "other".into(),
            minute: 600,
        };
        assert!(!due(&plan, None, 35999));
        assert!(due(&plan, None, 36000));
        assert!(!due(&plan, Some(0), 36001));
        assert!(due(&plan, Some(0), 86400 + 36000));
        let dir = super::super::tests::test_dir();
        let src = dir.join("src");
        let dst = dir.join("dst");
        fs::create_dir(&src).unwrap();
        fs::create_dir(&dst).unwrap();
        fs::write(src.join("item"), b"first").unwrap();
        assert_eq!(copy_tree(&src, &dst).unwrap(), 1);
        assert!(copy_tree(&src, &dst).is_err());
        assert_eq!(fs::read(dst.join("item")).unwrap(), b"first");
    }
}
