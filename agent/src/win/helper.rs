//! `pc-agent helper`: runs in the signed-in user's session, started by the service. Sound, media, Lock and the
//! tray live here because they belong to the user's session, not to the service's.

use super::audio::{self, Audio};
use super::media::{self, MediaControl};
use super::tray::{self, Post, Poster};
use crate::link::{Handler, Link};
use crate::proto::{MediaRequest, Timer, base64};
use serde_json::{Value, json};
use std::sync::Arc;
use std::time::Duration;
use windows::Win32::Foundation::{ERROR_ALREADY_EXISTS, GetLastError};
use windows::Win32::System::Threading::CreateMutexW;
use windows::core::w;

struct HelperHandler {
    audio: Audio,
    loopback: super::loopback::Worker,
    media: Option<MediaControl>,
    ui: Poster,
}

impl Handler for HelperHandler {
    fn event(&self, op: &str, args: Value) {
        match op {
            "audio.start" => self.loopback.set(Some(args["mute"] == true)),
            "audio.stop" => self.loopback.set(None),
            "games.stop" => super::games::clear(),
            "timer.warn" => {
                if let Ok(t) = serde_json::from_value::<Timer>(args) {
                    self.ui.post(Post::TimerWarn(t));
                }
            }
            "timer.clear" => self.ui.post(Post::TimerClear),
            "note" => {
                if let Ok(n) = serde_json::from_value::<crate::proto::Note>(args) {
                    self.ui.post(Post::Note(n));
                }
            }
            "note.cancel" => self.ui.post(Post::NoteCancel(
                args["id"].as_str().unwrap_or_default().into(),
            )),
            "pair.done" => self.ui.post(Post::PairDone(
                args["name"].as_str().unwrap_or("your phone").into(),
            )),
            _ => {}
        }
    }

    fn request(&self, op: &str, args: Value) -> Result<Value, String> {
        let media = || {
            self.media
                .as_ref()
                .ok_or_else(|| "Media sessions are not available".to_string())
        };
        match op {
            "mirror" => return super::mirror::request(args),
            "repairs.check" => return super::mirror::available().map(|_| Value::Null),
            "repairs.explorer" => return super::repairs::explorer(),
            "privacy" => return super::privacy::read(),
            "cleanup" | "backup" => {
                super::mirror::available()?;
                return super::cleanup::request(op, &args);
            }
            "desk.tools" => {
                super::mirror::available()?;
                return super::desk_tools::request(args);
            }
            "files" => return super::files::request(args),
            "clipboard" => return super::clipboard::request(args, self.ui.clipboard_owner()),
            "windows" => return super::window::request(args),
            "sound.output" => self
                .audio
                .set_output(args["id"].as_str().ok_or("Which output?")?),
            "sound.volume" => self
                .audio
                .set_volume(args["volume"].as_u64().ok_or("Which volume?")?.min(100) as u8),
            "sound.mute" => self
                .audio
                .set_mute(args["muted"].as_bool().ok_or("Mute or not?")?),
            "sound.app" => self.audio.set_app(
                args["id"].as_str().ok_or("Which app?")?,
                args["volume"].as_u64().map(|v| v.min(100) as u8),
                args["muted"].as_bool(),
            ),
            "say" => {
                let voice = super::speech::say(args["text"].as_str().ok_or("What to say?")?)?;
                return Ok(json!({"voice": voice}));
            }
            "sound.mic" => self.audio.set_mic(
                args["volume"].as_u64().map(|v| v.min(100) as u8),
                args["muted"].as_bool(),
            ),
            "sound.mic.input" => self
                .audio
                .set_mic_input(args["id"].as_str().ok_or("Which microphone?")?),
            "media.command" => {
                let r: MediaRequest = serde_json::from_value(args).map_err(|e| e.to_string())?;
                media()?.command(r.action, r.session.as_deref(), r.position_ms)
            }
            "media.art" => {
                let (mime, data) =
                    media()?.art(args["session"].as_str().ok_or("Which session?")?)?;
                return Ok(json!({"mime": mime, "data": base64(&data)}));
            }
            "input" => {
                let events: Vec<crate::input::Input> =
                    serde_json::from_value(args).map_err(|e| e.to_string())?;
                return Ok(json!({ "taken": super::input::apply(&events) }));
            }
            "lock" => super::power::lock(),
            "idle" => return Ok(json!({ "seconds": super::power::idle_seconds()? })),
            "keyboard" => {
                return serde_json::to_value(super::input::keyboard()).map_err(|e| e.to_string());
            }
            "game.tools" => return super::game_tools::request(args),
            "games" => return super::games::request(args, &self.audio),
            "processes" => return super::processes::request(args),
            "foreground" => {
                return serde_json::to_value(super::input::foreground().ok_or("No app in front")?)
                    .map_err(|e| e.to_string());
            }
            "keyboard.layout" => {
                super::input::set_layout(args["id"].as_str().ok_or("Which layout?")?)
            }
            "startup" | "services" | "tasks" => return super::startup::request(op, &args),
            "devices" => return super::devices::request(&args),
            "discord" | "obs" | "qbt" => return super::studio::request(op, &args),
            "monitor.list" | "monitor.set" => return super::monitor::request(op, &args),
            "display.color" => return super::color::request(&args),
            "display.modes" => return super::modes::request(&args),
            "display.refresh" | "display.hdr" => {
                super::modes::stable(|| super::display::request(op, &args))
            }
            "display.wallpaper" => {
                super::wallpaper::set(args["jpeg"].as_str().ok_or("Missing photo")?)
            }
            op if op.starts_with("display.") => super::display::request(op, &args),
            op if op.starts_with("launch.") => return super::launch::request(op, &args),
            _ => Err(format!("unknown request {op}")),
        }
        .map(|_| json!({}))
    }
}

pub fn run() -> Result<(), String> {
    if let Some(dir) = std::env::var_os("LOCALAPPDATA") {
        let dir = std::path::PathBuf::from(dir).join(super::DISPLAY_NAME);
        let _ = std::fs::create_dir_all(&dir);
        crate::open_log(&dir.join("helper.log"));
    }
    // One helper per session.
    let _single = unsafe { CreateMutexW(None, false, w!("Local\\PCAgentHelper")) }
        .map_err(|e| e.to_string())?;
    if unsafe { GetLastError() } == ERROR_ALREADY_EXISTS {
        return Ok(());
    }
    let mut pipes = Err(String::new());
    for _ in 0..40 {
        pipes = super::pipe::connect();
        if pipes.is_ok() {
            break;
        }
        std::thread::sleep(Duration::from_millis(500));
    }
    let (from_service, to_service) = pipes.map_err(|e| format!("cannot reach the service: {e}"))?;
    let link = Link::new(Box::new(to_service));
    let ui = tray::create(link.clone())?;
    super::cleanup::start();

    let l = link.clone();
    let audio = audio::start(move |s| l.notify("sound", json!(s)));
    let l = link.clone();
    let media = media::start(move |m| l.notify("media", json!(m)))
        .map_err(|e| crate::log(&format!("media: {e}")))
        .ok();

    let l = link.clone();
    super::display::start(ui, move |d| l.notify("display", json!(d)));

    let loopback = super::loopback::Worker::new(link.clone());
    let handler = Arc::new(HelperHandler {
        audio,
        media,
        ui,
        loopback,
    });
    let l = link.clone();
    std::thread::spawn(move || {
        l.run(from_service, handler);
        super::modes::disconnect();
        crate::log("the service closed the link");
        ui.post(Post::Quit);
    });
    crate::log("helper running");
    tray::run_loop();
    Ok(())
}
