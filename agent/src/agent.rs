//! The agent's state and its API, independent of Windows: every system call goes through [`System`] and the
//! tray helper through [`HelperLink`], so all of it is tested with fakes.

use crate::http::{Request, Response};
use crate::pairing::{self, PairError, Pairing, Phone};
use crate::proto::*;
use crate::timer::{EXTEND_MINUTES, Tick, Timers};
use serde::Serialize;
use serde::de::DeserializeOwned;
use serde_json::{Value, json};
use std::path::PathBuf;
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use std::time::Duration;

pub const VERSION: &str = env!("CARGO_PKG_VERSION");

/// What the service does on Windows itself.
pub trait System: Send + Sync + 'static {
    fn pc_name(&self) -> String;
    /// Sleep, Restart or Shut down (Lock goes to the helper, in the user's session).
    fn power(&self, action: TimerAction) -> Result<(), String>;
    fn wake(&self) -> WakeInfo;
    fn addresses(&self) -> Addresses;
    fn now(&self) -> i64;
    /// Starts reading the sensors (SPEC.md 1.10); dropped when no phone listens any more.
    fn sampler(&self) -> Box<dyn Sampler>;
    fn info(&self) -> Info;
    fn health(&self) -> crate::health::Health;
    fn network(&self, args: &serde_json::Value) -> Result<serde_json::Value, String>;
    fn journal(&self) -> serde_json::Value;
    fn repairs(
        &self,
        command: Option<RepairRequest>,
        helper: Arc<dyn HelperLink>,
    ) -> Result<Value, String>;
    fn updates(&self) -> Result<serde_json::Value, String>;
    /// Checks the password against the Windows account and keeps it sealed; returns the account's name.
    fn logon_store(&self, password: &str) -> Result<String, crate::logon::VaultError>;
    fn logon_clear(&self);
    /// The account whose password is stored.
    fn logon_account(&self) -> Option<String>;
    /// Holds Windows awake (a power request that names PC Agent), or lets it sleep as it is set to.
    fn keep_awake(&self, on: bool) -> Result<(), String>;
    /// Windows' power plans and the active one's id.
    fn plans(&self) -> (Vec<PowerPlan>, Option<String>);
    fn set_plan(&self, id: &str) -> Result<(), String>;
    /// Signs the console user out, or shows the sign-in screen with the session left running.
    fn session(&self, action: SessionAction) -> Result<(), String>;
    /// Restarts into the UEFI settings.
    fn firmware(&self) -> Result<(), String>;
    /// Windows' offset from UTC now, in seconds east (daylight saving included).
    fn utc_offset(&self) -> i64;
    /// The last week's power events from the event log, in any order, without who caused them.
    fn power_events(&self) -> Vec<PowerEvent>;
    /// What keeps Windows awake now.
    fn power_requests(&self) -> Vec<AwakeHolder>;
    /// The devices armed to wake the PC, and the name of the adapter Wake from the phone uses.
    fn wake_armed(&self) -> (Vec<String>, Option<String>);
    fn set_wake_device(&self, name: &str, armed: bool) -> Result<(), String>;
}

/// Reads the counters; holds what reading needs open (the GPU library) while monitoring runs.
pub trait Sampler: Send {
    fn sample(&mut self, batteries: bool) -> crate::sensors::Sample;
}

/// One phone's events stream, counted while it lasts: monitoring runs while any is open.
pub struct Watch(Arc<Agent>);

impl Drop for Watch {
    fn drop(&mut self) {
        self.0.lock().watchers -= 1;
    }
}

/// How often the sensors are read while a phone listens; batteries every [`BATTERY_EVERY`] readings.
const MONITOR_MS: u64 = 2000;
const BATTERY_EVERY: u32 = 15;

/// The connection to the tray helper in the signed-in user's session.
pub trait HelperLink: Send + Sync {
    fn call(&self, op: &str, args: Value) -> Result<Value, String>;
    fn notify(&self, op: &str, args: Value);
}

pub enum Reply {
    Http(Response),
    /// Serve the events stream to this phone.
    Events,
    Audio {
        phone: String,
        mute: bool,
    },
    /// Switch to the input stream (SPEC.md 1.6): answer 101, then read frames; `acks` when the phone asked for them.
    Input {
        acks: bool,
    },
}

struct Inner {
    audit: std::collections::VecDeque<Value>,
    version: u64,
    phones: Vec<Phone>,
    pairing: Pairing,
    timers: Timers,
    sound: Option<Sound>,
    media: Option<Media>,
    display: Option<Display>,
    launch: Vec<crate::launch::Item>,
    monitor: Option<Monitor>,
    trends: crate::health::Trends,
    watchers: usize,
    sampling: bool,
    relay: Option<RelaySeen>,
    stopping: bool,
    /// When Windows said it is going to sleep; cleared when it wakes (or after [`NAP_MAX`], should no wake come).
    napping: Option<std::time::Instant>,
    logon: crate::logon::Logons,
    awake_until: Option<i64>,
    plans: (Vec<PowerPlan>, Option<String>),
    schedule: Vec<PowerRule>,
    night_limit: Option<NightLimit>,
    night_schedule: Option<NightSchedule>,
    night_applied: Option<bool>,
    media_sleep: Option<i64>,
    reminders: Vec<Reminder>,
    /// The schedule's time last turned into a timer, so a cancelled one is not set again.
    schedule_armed: Option<i64>,
    quiet: Option<crate::quiet::Watch>,
    /// Who set the timer running now.
    timer_by: By,
    own: Vec<crate::history::Own>,
    /// Devices the phone stopped from waking the PC, so they can be allowed again.
    wake_off: Vec<String>,
}

/// The longest keep awake the phone can ask for.
pub const AWAKE_MAX_MINUTES: u32 = 24 * 60;

/// How long the agent counts the PC as going to sleep without hearing that it woke.
pub const NAP_MAX: Duration = Duration::from_secs(30);

pub struct Agent {
    sys: Box<dyn System>,
    dir: Option<PathBuf>,
    pub fingerprint: String,
    me: std::sync::Weak<Agent>,
    power_delay_ms: std::sync::atomic::AtomicU64,
    monitor_ms: std::sync::atomic::AtomicU64,
    quiet_ms: std::sync::atomic::AtomicU64,
    inner: Mutex<Inner>,
    changed: Condvar,
    timer_cv: Condvar,
    helper: Mutex<Option<Arc<dyn HelperLink>>>,
    pub audio: crate::audio_stream::Hub,
    night_change: Mutex<()>,
}

fn load<T: DeserializeOwned>(dir: &Option<PathBuf>, name: &str) -> Option<T> {
    let text = std::fs::read(dir.as_ref()?.join(name)).ok()?;
    serde_json::from_slice(&text).ok()
}

fn not_signed_in() -> Response {
    Response::error(503, "not_signed_in", "Sign in on the PC")
}

fn parse<T: DeserializeOwned>(req: &Request) -> Result<T, Response> {
    serde_json::from_slice(&req.body)
        .map_err(|_| Response::error(400, "bad_request", "The request is not valid"))
}

impl Agent {
    /// `dir` keeps phones and the timer; `None` keeps them in memory only (tests).
    pub fn new(sys: Box<dyn System>, dir: Option<PathBuf>, fingerprint: String) -> Arc<Agent> {
        let phones = load(&dir, "phones.json").unwrap_or_default();
        let timer: Option<Timer> = load(&dir, "timer.json").unwrap_or_default();
        let launch = load(&dir, "launch.json").unwrap_or_default();
        let relay = load(&dir, "relay.json");
        let schedule = load(&dir, "schedule.json").unwrap_or_default();
        let night_schedule = load(&dir, "night-schedule.json");
        let night_limit = load(&dir, "night-limit.json").unwrap_or_default();
        let reminders = load(&dir, "reminders.json").unwrap_or_default();
        let own = load(&dir, "power-log.json").unwrap_or_default();
        let wake_off = load(&dir, "wake-off.json").unwrap_or_default();
        let restarted = dir
            .as_ref()
            .is_some_and(|d| std::fs::remove_file(d.join(crate::logon::RESTART_MARK)).is_ok());
        let logon = crate::logon::Logons::new(
            sys.logon_account(),
            load(&dir, crate::logon::SETTINGS).unwrap_or_default(),
            restarted,
        );
        Arc::new_cyclic(|me| Agent {
            sys,
            dir,
            fingerprint,
            me: me.clone(),
            power_delay_ms: std::sync::atomic::AtomicU64::new(400),
            monitor_ms: std::sync::atomic::AtomicU64::new(MONITOR_MS),
            quiet_ms: std::sync::atomic::AtomicU64::new(crate::quiet::QUIET_EVERY_MS),
            inner: Mutex::new(Inner {
                audit: Default::default(),
                version: 1,
                phones,
                pairing: Pairing::default(),
                timers: Timers::restore(timer),
                sound: None,
                media: None,
                display: None,
                launch,
                monitor: None,
                trends: crate::health::Trends::default(),
                watchers: 0,
                sampling: false,
                relay,
                stopping: false,
                napping: None,
                logon,
                awake_until: None,
                plans: (Vec::new(), None),
                schedule,
                night_limit,
                night_schedule,
                night_applied: None,
                media_sleep: None,
                reminders,
                schedule_armed: None,
                quiet: None,
                timer_by: By::Timer,
                own,
                wake_off,
            }),
            changed: Condvar::new(),
            timer_cv: Condvar::new(),
            helper: Mutex::new(None),
            audio: Default::default(),
            night_change: Mutex::new(()),
        })
    }

    #[cfg(test)]
    pub fn with_power_delay(self: Arc<Self>, d: Duration) -> Arc<Self> {
        self.power_delay_ms
            .store(d.as_millis() as u64, std::sync::atomic::Ordering::Relaxed);
        self
    }

    #[cfg(test)]
    pub fn with_quiet_every(self: Arc<Self>, d: Duration) -> Arc<Self> {
        self.quiet_ms
            .store(d.as_millis() as u64, std::sync::atomic::Ordering::Relaxed);
        self
    }

    #[cfg(test)]
    pub fn with_monitor_every(self: Arc<Self>, d: Duration) -> Arc<Self> {
        self.monitor_ms
            .store(d.as_millis() as u64, std::sync::atomic::Ordering::Relaxed);
        self
    }

    /// Counts a phone's events stream; the first one starts reading the sensors.
    pub fn watch(&self) -> Watch {
        let me = self
            .me
            .upgrade()
            .expect("the agent is alive while it serves");
        let start = {
            let mut g = self.lock();
            g.watchers += 1;
            !std::mem::replace(&mut g.sampling, true)
        };
        if start {
            let m = me.clone();
            std::thread::spawn(move || m.monitor_loop());
        }
        Watch(me)
    }

    fn monitor_loop(&self) {
        let mut sampler = self.sys.sampler();
        let mut prev = sampler.sample(true);
        let mut batteries = prev.batteries.clone();
        let mut update_restart = prev.update_restart;
        let mut n = 0u32;
        loop {
            std::thread::sleep(Duration::from_millis(
                self.monitor_ms.load(std::sync::atomic::Ordering::Relaxed),
            ));
            {
                let mut g = self.lock();
                if g.watchers == 0 || g.stopping {
                    g.sampling = false;
                    g.monitor = None;
                    return;
                }
            }
            n += 1;
            let fresh = n.is_multiple_of(BATTERY_EVERY);
            let mut now = sampler.sample(fresh);
            if fresh {
                batteries = now.batteries.clone();
                update_restart = now.update_restart;
            } else {
                now.batteries = batteries.clone();
                now.update_restart = update_restart;
            }
            let m = crate::sensors::monitor(&prev, &now);
            prev = now;
            let mut g = self.lock();
            g.trends.record(self.sys.now(), &m);
            if g.monitor.as_ref() != Some(&m) {
                g.monitor = Some(m);
                self.bump(&mut g);
            }
        }
    }

    fn lock(&self) -> MutexGuard<'_, Inner> {
        self.inner.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn save<T: Serialize>(&self, name: &str, value: &T) {
        let Some(dir) = &self.dir else { return };
        let tmp = dir.join(format!("{name}.tmp"));
        if let Ok(bytes) = serde_json::to_vec_pretty(value)
            && std::fs::write(&tmp, bytes).is_ok()
        {
            let _ = std::fs::rename(&tmp, dir.join(name));
        }
    }

    fn bump(&self, g: &mut Inner) {
        g.version += 1;
        self.changed.notify_all();
    }

    fn timer_changed(&self, g: &mut Inner) {
        self.save("timer.json", &g.timers.current);
        self.bump(g);
        self.timer_cv.notify_all();
    }

    pub fn helper(&self) -> Option<Arc<dyn HelperLink>> {
        self.helper
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }

    pub fn listen(&self, mute: bool) -> Option<crate::audio_stream::Listener<'_>> {
        let current = self.helper.lock().unwrap_or_else(|e| e.into_inner());
        Some(self.audio.listen(current.as_ref()?.clone(), mute))
    }

    /// The tray helper connected (`Some`) or left (`None`).
    pub fn set_helper(&self, link: Option<Arc<dyn HelperLink>>) {
        let connected = link.is_some();
        {
            let mut current = self.helper.lock().unwrap_or_else(|e| e.into_inner());
            self.audio.reset();
            *current = link;
        }
        let mut g = self.lock();
        if !connected {
            g.sound = None;
            g.media = None;
            g.display = None;
            g.night_applied = None;
        }
        let warn = g
            .timers
            .warned()
            .then(|| g.timers.current.clone())
            .flatten();
        let lock = connected && g.logon.lock_due();
        self.bump(&mut g);
        drop(g);
        if let (true, Some(t)) = (connected, warn) {
            self.notify_helper("timer.warn", json!(t));
        }
        if lock {
            // Signed in from the phone with lock: the session runs, behind the lock screen.
            let me = self.me.upgrade();
            std::thread::spawn(move || {
                std::thread::sleep(Duration::from_millis(1500));
                if let Some(h) = me.and_then(|m| m.helper()) {
                    match h.call("lock", json!({})) {
                        Ok(_) => crate::log("locked the session signed in from the phone"),
                        Err(e) => crate::log(&format!("lock after sign-in failed: {e}")),
                    }
                }
            });
        }
    }

    fn notify_helper(&self, op: &str, args: Value) {
        if let Some(h) = self.helper() {
            h.notify(op, args);
        }
    }

    pub fn state(&self) -> State {
        let g = self.lock();
        let logon = LogonState {
            account: g.logon.account.clone(),
            screen: g.logon.screen(),
            after_restart: g.logon.settings.after_restart,
        };
        let power = PowerState {
            awake_until: g.awake_until,
            plans: g.plans.0.clone(),
            plan: g.plans.1.clone(),
            schedule: g.schedule.clone(),
            quiet: g.quiet.as_ref().map(|w| w.want.clone()),
        };
        let night_schedule = g.night_schedule;
        let (night_limit, media_sleep) = (g.night_limit.clone(), g.media_sleep);
        let mut reminders = g.reminders.clone();
        reminders.sort_by_key(|r| r.at_unix);
        let (timer, sound, media, display, launch, monitor) = (
            g.timers.current.clone(),
            g.sound.clone(),
            g.media.clone(),
            g.display.clone(),
            g.launch.clone(),
            g.monitor.clone(),
        );
        drop(g);
        State {
            pc: PcInfo {
                name: self.sys.pc_name(),
                version: VERSION.into(),
                signed_in: self.helper().is_some(),
            },
            wake: self.sys.wake(),
            addresses: self.sys.addresses(),
            timer,
            sound,
            media,
            display,
            launch,
            monitor,
            logon,
            power,
            night_limit,
            night_schedule,
            media_sleep,
            reminders,
        }
    }

    pub fn version(&self) -> u64 {
        self.lock().version
    }

    /// Waits until the state changes from `seen`; `None` on timeout or when the agent stops.
    pub fn wait_change(&self, seen: u64, timeout: Duration) -> Option<u64> {
        let g = self.lock();
        let (g, _) = self
            .changed
            .wait_timeout_while(g, timeout, |g| g.version == seen && !g.stopping)
            .unwrap_or_else(|e| e.into_inner());
        (g.version != seen && !g.stopping).then_some(g.version)
    }

    /// The PC woke up: look at the timer now rather than at the end of the current wait.
    pub fn poke_timers(&self) {
        let _g = self.lock();
        self.timer_cv.notify_all();
    }

    pub fn stopping(&self) -> bool {
        self.lock().stopping
    }

    pub fn stop(&self) {
        let mut g = self.lock();
        g.stopping = true;
        self.changed.notify_all();
        self.timer_cv.notify_all();
    }

    /// Windows is going to sleep: the live streams end and requests are refused from now on, so phones stop showing
    /// the PC as up at once instead of when their connection times out.
    pub fn suspending(&self) {
        let mut g = self.lock();
        g.napping = Some(std::time::Instant::now());
        self.bump(&mut g);
    }

    /// Windows woke up (or never went to sleep after all).
    pub fn resumed(&self) {
        let mut g = self.lock();
        g.napping = None;
        self.bump(&mut g);
    }

    // ---- The sign-in tile (SPEC.md 1.13) ----

    /// A sign-in tile connected; returns its id and where its go arrives.
    pub fn logon_shown(&self, screen: LogonScreen) -> (u64, std::sync::mpsc::Receiver<()>) {
        let mut g = self.lock();
        let shown = g.logon.show(screen);
        if g.logon.auto_go().is_some() {
            crate::log("signing in by itself after the phone's restart");
        }
        self.bump(&mut g);
        shown
    }

    pub fn logon_answer(&self, id: u64, status: i32) {
        let mut g = self.lock();
        g.logon.answer(id, status);
        crate::log(&format!("sign-in answered {:#x}", status as u32));
        self.bump(&mut g);
    }

    pub fn logon_gone(&self, id: u64) {
        let mut g = self.lock();
        g.logon.gone(id);
        self.bump(&mut g);
    }

    fn logon_store(&self, password: &str) -> Result<Response, Response> {
        use crate::logon::VaultError;
        if password.is_empty() {
            return Err(Response::error(400, "bad_request", "Type the password"));
        }
        let account = self.sys.logon_store(password).map_err(|e| match e {
            VaultError::WrongPassword => {
                Response::error(403, "wrong_password", "Windows did not take this password")
            }
            VaultError::NoAccount => {
                Response::error(409, "no_account", "Sign in on the PC once first")
            }
            VaultError::Failed(m) => Response::error(500, "store_failed", &m),
        })?;
        let mut g = self.lock();
        g.logon.account = Some(account);
        self.bump(&mut g);
        Ok(Response::empty(204))
    }

    fn logon_go(&self, phone: &str, lock: bool) -> Result<Response, Response> {
        let mut g = self.lock();
        if g.logon.account.is_none() {
            return Err(Response::error(
                409,
                "no_password",
                "Store the Windows password first",
            ));
        }
        let name = g
            .phones
            .iter()
            .find(|p| p.id == phone)
            .map(|p| p.name.clone())
            .unwrap_or_default();
        let Some(id) = g.logon.go(lock) else {
            return Err(Response::error(
                409,
                "no_screen",
                "The PC is not at the sign-in or lock screen",
            ));
        };
        crate::log(&format!("sign-in asked by {name}"));
        let deadline = std::time::Instant::now() + crate::logon::ANSWER_WAIT;
        let answer = loop {
            if let Some(a) = g.logon.answered(id) {
                break Some(a);
            }
            let left = deadline.saturating_duration_since(std::time::Instant::now());
            if left.is_zero() {
                break None;
            }
            g = self
                .changed
                .wait_timeout(g, left)
                .unwrap_or_else(|e| e.into_inner())
                .0;
        };
        match answer {
            Some(0) => Ok(Response::empty(204)),
            Some(pc_logon::wire::STATUS_LOGON_FAILURE) => Err(Response::error(
                403,
                "wrong_password",
                "Windows did not take the stored password. Store it again.",
            )),
            Some(s) => Err(Response::error(
                500,
                "sign_in_failed",
                &format!("Windows answered {:#x}", s as u32),
            )),
            None => Err(Response::error(
                504,
                "no_answer",
                "The sign-in screen did not answer",
            )),
        }
    }

    pub fn paired(&self, phone: &str) -> bool {
        self.lock().phones.iter().any(|p| p.id == phone)
    }

    pub fn napping(&self) -> bool {
        self.lock().napping.is_some_and(|t| t.elapsed() < NAP_MAX)
    }

    // ---- The phone's API ----

    pub fn handle(&self, req: &Request) -> Reply {
        let route = (req.method.as_str(), req.path.as_str());
        if route == ("POST", "/v1/pair") {
            return Reply::Http(self.pair(req));
        }
        if !req.path.starts_with("/v1/") {
            return Reply::Http(Response::error(404, "not_found", "Not found"));
        }
        let phone = {
            let g = self.lock();
            req.bearer()
                .and_then(|t| pairing::find(&g.phones, t))
                .map(|p| p.id.clone())
        };
        let Some(phone) = phone else {
            return Reply::Http(Response::error(401, "not_paired", "Not paired any more"));
        };
        let r = match route {
            ("GET", "/v1/events") => return Reply::Events,
            ("GET", "/v1/audio") => {
                if self.helper().is_none() {
                    return Reply::Http(not_signed_in());
                }
                return Reply::Audio {
                    phone,
                    mute: req.query == "mute=1",
                };
            }
            ("GET", "/v1/input") => {
                if !req
                    .header("upgrade")
                    .is_some_and(|u| u.eq_ignore_ascii_case(crate::input::UPGRADE))
                {
                    return Reply::Http(Response::error(
                        426,
                        "upgrade",
                        "Ask for the pc-input stream",
                    ));
                }
                if self.helper().is_none() {
                    return Reply::Http(not_signed_in());
                }
                return Reply::Input {
                    acks: req.header(crate::input::ACKS_HEADER) == Some("1"),
                };
            }
            ("GET", "/v1/audit") => Ok(Response::json(200, &json!({"requests":self.lock().audit}))),
            ("GET", "/v1/state") => Ok(Response::json(200, &self.state())),
            ("DELETE", "/v1/pair") => {
                self.remove_phone(&phone);
                Ok(Response::empty(204))
            }
            ("POST", "/v1/power") => parse::<PowerRequest>(req).and_then(|r| self.power(r.action)),
            ("PUT", "/v1/power/awake") => {
                parse::<AwakeRequest>(req).and_then(|r| self.set_awake(r.minutes))
            }
            ("PUT", "/v1/power/plan") => {
                parse::<PlanRequest>(req).and_then(|r| self.set_plan(&r.id))
            }
            ("PUT", "/v1/power/schedule") => {
                parse::<ScheduleRequest>(req).and_then(|r| self.set_schedule(r.rules))
            }
            ("PUT", "/v1/power/quiet") => parse::<Quiet>(req).and_then(|q| self.set_quiet(Some(q))),
            ("DELETE", "/v1/power/quiet") => self.set_quiet(None),
            ("GET", "/v1/power/history") => Ok(Response::json(200, &self.history())),
            ("GET" | "POST", "/v1/desk") => self.helper().ok_or_else(not_signed_in).and_then(|h| {
                let args = if req.method == "POST" {
                    parse::<Value>(req)?
                } else {
                    json!({})
                };
                h.call("desk.tools", args)
                    .map(|v| Response::json(200, &v))
                    .map_err(|m| Response::error(409, "desk", &m))
            }),
            ("GET" | "POST", "/v1/cleanup" | "/v1/backup") => {
                let op = &req.path[4..];
                self.helper().ok_or_else(not_signed_in).and_then(|h| {
                    if req.method == "GET" {
                        return h
                            .call(op, json!({}))
                            .map(|v| Response::json(200, &v))
                            .map_err(|m| Response::error(409, "storage", &m));
                    }
                    let v = parse::<Value>(req)?;
                    let action = v["action"].as_str().unwrap_or_default();
                    if !(op == "cleanup" && action == "scan"
                        || v["confirmed"] == true
                            && matches!(
                                (op, action),
                                ("cleanup", "trash" | "empty" | "temp")
                                    | ("backup", "save" | "stop" | "run")
                            ))
                    {
                        return Err(Response::error(
                            400,
                            "confirmation",
                            "Confirm the storage action",
                        ));
                    }
                    h.call(op, v)
                        .map(|_| Response::empty(204))
                        .map_err(|m| Response::error(409, "storage", &m))
                })
            }
            ("GET" | "POST", "/v1/startup" | "/v1/services" | "/v1/tasks") => {
                let category = &req.path[4..];
                self.helper().ok_or_else(not_signed_in).and_then(|h| {
                    if req.method == "GET" {
                        return h
                            .call(category, json!({}))
                            .map(|v| Response::json(200, &v))
                            .map_err(|m| Response::error(503, "list", &m));
                    }
                    let r = parse::<WindowsItemAction>(req)?;
                    if !r.confirmed
                        || r.id.len() != 16
                        || !r.id.bytes().all(|b| b.is_ascii_hexdigit())
                        || !matches!(
                            (category, r.action.as_str()),
                            ("startup", "enable" | "disable")
                                | ("services", "start" | "stop")
                                | ("tasks", "run")
                        )
                    {
                        return Err(Response::error(
                            400,
                            "bad_action",
                            "Confirm an available action",
                        ));
                    }
                    h.call(category, json!({"id":r.id,"action":r.action}))
                        .map(|_| Response::empty(204))
                        .map_err(|m| Response::error(409, "windows_action", &m))
                })
            }
            ("GET" | "POST", "/v1/devices") => {
                self.helper().ok_or_else(not_signed_in).and_then(|h| {
                    if req.method == "GET" {
                        return h
                            .call("devices", json!({}))
                            .map(|v| Response::json(200, &v))
                            .map_err(|m| Response::error(503, "devices", &m));
                    }
                    let r = parse::<WindowsItemAction>(req)?;
                    if !r.confirmed
                        || r.id.len() != 16
                        || !r.id.bytes().all(|b| b.is_ascii_hexdigit())
                        || !matches!(
                            r.action.as_str(),
                            "connect"
                                | "disconnect"
                                | "defaultPrinter"
                                | "autoShutdown"
                                | "autoHibernate"
                        )
                    {
                        return Err(Response::error(
                            400,
                            "bad_action",
                            "Confirm an available device action",
                        ));
                    }
                    h.call("devices", json!({"id":r.id,"action":r.action}))
                        .map(|_| Response::empty(204))
                        .map_err(|m| Response::error(409, "device", &m))
                })
            }
            ("GET" | "POST", "/v1/studio/discord" | "/v1/studio/obs" | "/v1/studio/qbt") => {
                self.helper().ok_or_else(not_signed_in).and_then(|h| {
                    let app = &req.path["/v1/studio/".len()..];
                    if req.method == "GET" {
                        return h
                            .call(app, json!({}))
                            .map(|v| Response::json(200, &v))
                            .map_err(|m| Response::error(503, "studio", &m));
                    }
                    let r = parse::<WindowsItemAction>(req)?;
                    if !r.confirmed
                        || r.id.len() != 16
                        || !r.id.bytes().all(|b| b.is_ascii_hexdigit())
                        || !matches!(
                            (app, r.action.as_str()),
                            (
                                "discord",
                                "mute" | "unmute" | "deafen" | "undeafen" | "leave"
                            ) | (
                                "obs",
                                "record" | "endRecord" | "goLive" | "endLive" | "scene"
                            ) | ("qbt", "start" | "stop")
                        )
                    {
                        return Err(Response::error(
                            400,
                            "bad_action",
                            "Confirm an available action",
                        ));
                    }
                    h.call(app, json!({"id":r.id,"action":r.action}))
                        .map(|_| Response::empty(204))
                        .map_err(|m| Response::error(409, "studio", &m))
                })
            }
            ("GET", "/v1/monitors") => self.helper().ok_or_else(not_signed_in).and_then(|h| {
                h.call("monitor.list", json!({}))
                    .map(|v| Response::json(200, &v))
                    .map_err(|m| Response::error(503, "monitors", &m))
            }),
            ("PUT", "/v1/monitors") => parse::<MonitorRequest>(req).and_then(|r| {
                let h = self.helper().ok_or_else(not_signed_in)?;
                h.call("monitor.set", json!(r))
                    .map_err(|m| Response::error(409, "monitor", &m))?;
                Ok(Response::empty(204))
            }),
            ("GET" | "POST", "/v1/processes") => crate::processes::serve(self, req),
            ("GET" | "POST", "/v1/game-tools") => crate::game_tools::serve(self, req),
            ("GET" | "POST", "/v1/games") => crate::games::serve(self, req),
            ("POST", "/v1/mirror") => crate::mirror::serve(self, req),
            ("POST", "/v1/files") => crate::files::serve(self, req, &phone),
            ("POST", "/v1/clipboard") => crate::clipboard::serve(self, req),
            ("GET" | "POST", "/v1/windows") => crate::window::serve(self, req),
            ("PUT", "/v1/display/wallpaper") => {
                if !req.query.is_empty()
                    || !req
                        .header("content-type")
                        .is_some_and(|v| v.eq_ignore_ascii_case("image/jpeg"))
                    || !crate::http::wallpaper_photo(&req.body)
                {
                    Err(Response::error(
                        400,
                        "bad_photo",
                        "Choose a JPEG photo up to 2 MB",
                    ))
                } else {
                    self.helper().ok_or_else(not_signed_in).and_then(|h| {
                        h.call("display.wallpaper", json!({"jpeg":base64(&req.body)}))
                            .map(|_| Response::empty(204))
                            .map_err(|m| Response::error(409, "wallpaper", &m))
                    })
                }
            }
            ("GET", "/v1/keyboard") => self.keyboard(),
            ("GET", "/v1/foreground") => self.foreground(),
            ("POST", "/v1/input/once") => {
                parse::<InputOnce>(req).and_then(|r| self.input_once(&r.inputs))
            }
            ("PUT", "/v1/keyboard/layout") => parse::<LayoutRequest>(req).and_then(|r| {
                let h = self.helper().ok_or_else(not_signed_in)?;
                h.call("keyboard.layout", json!({ "id": r.id }))
                    .map_err(|m| Response::error(404, "no_layout", &m))?;
                Ok(Response::empty(204))
            }),
            ("PUT", "/v1/power/wake-device") => {
                parse::<WakeDeviceRequest>(req).and_then(|r| self.wake_device(&r.name, r.armed))
            }
            ("PUT", "/v1/timer") => parse::<Timer>(req).and_then(|t| self.set_timer(t)),
            ("DELETE", "/v1/timer") => {
                self.cancel_timer();
                Ok(Response::empty(204))
            }
            ("POST", "/v1/timer/extend") => {
                parse::<ExtendRequest>(req).and_then(|r| self.extend_timer(r.minutes))
            }
            ("PUT", "/v1/sound/output") => parse::<OutputRequest>(req)
                .and_then(|r| self.call("sound.output", json!({"id": r.id}))),
            ("PUT", "/v1/sound/volume") => parse::<VolumeRequest>(req).and_then(|r| {
                if r.volume > 100 {
                    return Err(Response::error(400, "bad_request", "Volume is 0 to 100"));
                }
                self.call("sound.volume", json!({"volume": r.volume}))
            }),
            ("PUT", "/v1/sound/mute") => parse::<MuteRequest>(req)
                .and_then(|r| self.call("sound.mute", json!({"muted": r.muted}))),
            ("PUT", "/v1/sound/app") => parse::<AppVolumeRequest>(req).and_then(|r| {
                if r.volume.is_some_and(|v| v > 100) || (r.volume.is_none() && r.muted.is_none()) {
                    return Err(Response::error(400, "bad_request", "Volume is 0 to 100"));
                }
                self.call("sound.app", json!(r))
            }),
            ("POST", "/v1/media") => parse::<MediaRequest>(req).and_then(|r| {
                if r.action == MediaAction::Seek && r.position_ms.is_none() {
                    return Err(Response::error(
                        400,
                        "bad_request",
                        "A seek needs positionMs",
                    ));
                }
                self.call("media.command", json!(r))
            }),
            ("PUT", "/v1/media/sleep") => {
                parse::<MediaSleepRequest>(req).and_then(|r| self.set_media_sleep(Some(r.minutes)))
            }
            ("DELETE", "/v1/media/sleep") => self.set_media_sleep(None),
            ("PUT", "/v1/sound/night-limit") => {
                parse::<NightLimit>(req).and_then(|l| self.set_night_limit(Some(l)))
            }
            ("DELETE", "/v1/sound/night-limit") => self.set_night_limit(None),
            ("POST", "/v1/message") => {
                parse::<TextRequest>(req).and_then(|r| self.message(&r.text))
            }
            ("POST", "/v1/say") => parse::<TextRequest>(req).and_then(|r| self.say(&r.text)),
            ("POST", "/v1/reminders") => {
                parse::<ReminderRequest>(req).and_then(|r| self.add_reminder(r))
            }
            ("DELETE", "/v1/reminders") => self.remove_reminder(req),
            ("PUT", "/v1/sound/mic") => parse::<MicRequest>(req).and_then(|r| {
                if r.volume.is_some_and(|v| v > 100) || (r.volume.is_none() && r.muted.is_none()) {
                    return Err(Response::error(400, "bad_request", "Volume is 0 to 100"));
                }
                self.call("sound.mic", json!(r))
            }),
            ("PUT", "/v1/sound/mic/input") => parse::<OutputRequest>(req)
                .and_then(|r| self.call("sound.mic.input", json!({"id": r.id}))),
            ("GET", "/v1/media/art") => self.art(req),
            ("GET", "/v1/display/color") => self.display_color(Value::Null),
            ("PUT", "/v1/display/color") => parse::<Value>(req).and_then(|args| {
                if !args["monitor"].is_string()
                    || !args["hdr"].is_boolean()
                    || !args["profile"].is_string()
                {
                    return Err(Response::error(
                        400,
                        "bad_request",
                        "Choose a color profile",
                    ));
                }
                self.display_color(args)
            }),
            ("GET", "/v1/display/modes") => self.display_modes(Value::Null),
            ("POST", "/v1/display/modes") => parse::<Value>(req).and_then(|args| {
                if !args.is_object() {
                    return Err(Response::error(
                        400,
                        "bad_request",
                        "Expected a display change",
                    ));
                }
                self.display_modes(args)
            }),
            ("PUT", "/v1/display/screen") => parse::<SwitchRequest>(req)
                .and_then(|r| self.call("display.screen", json!({"on": r.on}))),
            ("PUT", "/v1/display/hdr") => parse::<SwitchRequest>(req).and_then(|r| {
                self.display_has(|d| d.hdr.is_some(), "no_hdr", "This monitor has no HDR")?;
                self.call("display.hdr", json!({"on": r.on}))
            }),
            ("PUT", "/v1/display/refresh") => parse::<RefreshRequest>(req).and_then(|r| {
                self.display_has(
                    |d| d.rates.contains(&r.hz),
                    "bad_rate",
                    "The monitor does not offer this rate",
                )?;
                self.call("display.refresh", json!({"hz": r.hz}))
            }),
            ("PUT", "/v1/display/night-schedule") => {
                parse::<NightSchedule>(req).and_then(|s| self.set_night_schedule(Some(s)))
            }
            ("DELETE", "/v1/display/night-schedule") => self.set_night_schedule(None),
            ("PUT", "/v1/display/nightlight") => parse::<SwitchRequest>(req).and_then(|r| {
                self.display_has(
                    |d| d.night_light.is_some(),
                    "night_light_unknown",
                    "Windows keeps night light in a new format; PC Agent leaves it alone",
                )?;
                self.call("display.nightlight", json!({"on": r.on}))
            }),
            ("GET", "/v1/info") => Ok(Response::json(200, &self.sys.info())),
            ("GET" | "POST", "/v1/repairs") => {
                self.helper().ok_or_else(not_signed_in).and_then(|h| {
                    let request = if req.method == "POST" {
                        let change = parse::<RepairRequest>(req)?;
                        if !change.valid() {
                            return Err(Response::error(
                                400,
                                "bad_repair",
                                "Confirm an available repair",
                            ));
                        }
                        Some(change)
                    } else {
                        None
                    };
                    h.call("repairs.check", json!({}))
                        .map_err(|m| Response::error(409, "desktop", &m))?;
                    self.sys
                        .repairs(request, h)
                        .map(|v| Response::json(200, &v))
                        .map_err(|m| Response::error(409, "repair", &m))
                })
            }
            ("GET", "/v1/privacy") => self.helper().ok_or_else(not_signed_in).and_then(|h| {
                h.call("privacy", json!({}))
                    .map(|v| Response::json(200, &v))
                    .map_err(|m| Response::error(409, "privacy", &m))
            }),
            ("POST", "/v1/network") => parse::<serde_json::Value>(req).and_then(|args| {
                self.sys
                    .network(&args)
                    .map(|v| Response::json(200, &v))
                    .map_err(|m| Response::error(409, "network", &m))
            }),
            ("GET", "/v1/journal") => Ok(Response::json(200, &self.sys.journal())),
            ("GET", "/v1/updates") => self
                .sys
                .updates()
                .map(|v| Response::json(200, &v))
                .map_err(|m| Response::error(503, "updates", &m)),
            ("GET", "/v1/health") => {
                let mut report = self.sys.health();
                report.at = self.sys.now();
                report.points = self.lock().trends.points(report.at);
                Ok(Response::json(200, &report))
            }
            ("PUT", "/v1/logon") => {
                parse::<PasswordRequest>(req).and_then(|r| self.logon_store(&r.password))
            }
            ("DELETE", "/v1/logon") => {
                self.sys.logon_clear();
                let mut g = self.lock();
                g.logon.account = None;
                self.bump(&mut g);
                Ok(Response::empty(204))
            }
            ("PUT", "/v1/logon/auto") => parse::<SwitchRequest>(req).map(|r| {
                let mut g = self.lock();
                g.logon.settings.after_restart = r.on;
                self.save(crate::logon::SETTINGS, &g.logon.settings);
                self.bump(&mut g);
                Response::empty(204)
            }),
            ("POST", "/v1/logon/go") => {
                parse::<GoRequest>(req).and_then(|r| self.logon_go(&phone, r.lock))
            }
            ("PUT", "/v1/relay") => parse::<RelaySeen>(req).map(|r| {
                let mut g = self.lock();
                self.save("relay.json", &r);
                g.relay = Some(r);
                Response::empty(204)
            }),
            ("DELETE", "/v1/relay") => {
                let mut g = self.lock();
                g.relay = None;
                if let Some(d) = &self.dir {
                    let _ = std::fs::remove_file(d.join("relay.json"));
                }
                Ok(Response::empty(204))
            }
            ("GET", "/v1/launch/choices") => {
                let h = self.helper().ok_or_else(not_signed_in);
                h.and_then(|h| {
                    h.call("launch.choices", json!({}))
                        .map(|v| Response::json(200, &v))
                        .map_err(|m| Response::error(500, "helper_failed", &m))
                })
            }
            ("POST", "/v1/launch/open") => parse::<crate::launch::NewItem>(req).and_then(|n| {
                if !matches!(
                    n.kind,
                    crate::launch::Kind::Link | crate::launch::Kind::Place
                ) {
                    return Err(Response::error(
                        400,
                        "bad_request",
                        "Choose a link or a listed place",
                    ));
                }
                crate::launch::check(&n).map_err(|m| Response::error(400, "bad_request", m))?;
                self.call("launch.run", json!({"kind": n.kind, "target": n.target}))
            }),
            ("POST", "/v1/launch") => {
                parse::<crate::launch::NewItem>(req).and_then(|n| self.add_launch(n))
            }
            ("POST", "/v1/launch/remove") => {
                parse::<IdRequest>(req).and_then(|r| self.remove_launch(&r.id))
            }
            ("POST", "/v1/launch/run") => parse::<IdRequest>(req).and_then(|r| {
                let item = self.lock().launch.iter().find(|i| i.id == r.id).cloned();
                let item =
                    item.ok_or_else(|| Response::error(404, "no_button", "That button is gone"))?;
                self.call(
                    "launch.run",
                    json!({"kind": item.kind, "target": item.target}),
                )
            }),
            (_, p) if KNOWN.contains(&p) => {
                Err(Response::error(405, "method", "Method not allowed"))
            }
            _ => Err(Response::error(404, "not_found", "Not found")),
        };
        let response = r.unwrap_or_else(|e| e);
        if req.method != "GET" && response.status != 404 && response.status != 405 {
            let mut g = self.lock();
            let name = g
                .phones
                .iter()
                .find(|p| p.id == phone)
                .map(|p| p.name.clone())
                .unwrap_or_else(|| "Removed phone".into());
            let path = if req.path.len() <= 80 {
                req.path.as_str()
            } else {
                "other"
            };
            g.audit.push_front(json!({"time":self.sys.now(),"phone":name,"method":req.method,"path":path,"status":response.status}));
            g.audit.truncate(100);
        }
        Reply::Http(response)
    }

    fn add_launch(&self, n: crate::launch::NewItem) -> Result<Response, Response> {
        crate::launch::check(&n).map_err(|m| Response::error(400, "bad_request", m))?;
        let mut g = self.lock();
        if g.launch.len() >= crate::launch::MAX_ITEMS {
            return Err(Response::error(409, "full", "Launch holds 24 buttons"));
        }
        let item = crate::launch::Item {
            id: hex(&pairing::random::<6>()),
            kind: n.kind,
            name: n.name.trim().to_string(),
            target: n.target,
        };
        g.launch.push(item.clone());
        self.save("launch.json", &g.launch);
        self.bump(&mut g);
        Ok(Response::json(201, &item))
    }

    fn remove_launch(&self, id: &str) -> Result<Response, Response> {
        let mut g = self.lock();
        let before = g.launch.len();
        g.launch.retain(|i| i.id != id);
        if g.launch.len() == before {
            return Err(Response::error(404, "no_button", "That button is gone"));
        }
        self.save("launch.json", &g.launch);
        self.bump(&mut g);
        Ok(Response::empty(204))
    }

    fn pair(&self, req: &Request) -> Response {
        let Ok(body) = serde_json::from_slice::<PairRequest>(&req.body) else {
            return Response::error(400, "bad_request", "The request is not valid");
        };
        let now = self.sys.now();
        let mut g = self.lock();
        let Inner {
            pairing, phones, ..
        } = &mut *g;
        match pairing.pair(phones, &body.secret, &body.name, now) {
            Ok((phone, token)) => {
                self.save("phones.json", &g.phones);
                self.bump(&mut g);
                drop(g);
                self.notify_helper("pair.done", json!({"name": phone.name}));
                Response::json(
                    200,
                    &PairResponse {
                        token,
                        phone_id: phone.id,
                        state: self.state(),
                    },
                )
            }
            Err(e) => match e {
                PairError::NotOpen => {
                    Response::error(403, "pairing_closed", "Open Pair a phone on the PC")
                }
                PairError::Expired => Response::error(
                    403,
                    "pairing_expired",
                    "The code expired; show a new one on the PC",
                ),
                PairError::Wrong => {
                    Response::error(403, "pairing_wrong", "The code does not match")
                }
                PairError::TooMany => {
                    Response::error(429, "pairing_wait", "Too many tries; wait a minute")
                }
                PairError::Full => Response::error(
                    409,
                    "pairing_full",
                    "Too many phones are paired; remove one on the PC",
                ),
            },
        }
    }

    fn remove_phone(&self, id: &str) -> bool {
        let mut g = self.lock();
        let before = g.phones.len();
        g.phones.retain(|p| p.id != id);
        let removed = g.phones.len() != before;
        if removed {
            self.save("phones.json", &g.phones);
            self.bump(&mut g);
        }
        let last = removed && g.phones.is_empty();
        drop(g);
        if last {
            self.notify_helper("games.stop", json!({}));
        }
        removed
    }

    fn call(&self, op: &str, args: Value) -> Result<Response, Response> {
        let h = self.helper().ok_or_else(not_signed_in)?;
        h.call(op, args)
            .map_err(|m| Response::error(500, "helper_failed", &m))?;
        Ok(Response::empty(204))
    }

    /// Refuses a display control the monitor as last reported cannot do.
    fn display_has(
        &self,
        ok: impl Fn(&Display) -> bool,
        code: &str,
        message: &str,
    ) -> Result<(), Response> {
        match &self.lock().display {
            None => Err(Response::error(
                503,
                "no_display",
                "The PC reports no monitor",
            )),
            Some(d) if !ok(d) => Err(Response::error(409, code, message)),
            Some(_) => Ok(()),
        }
    }

    fn power(&self, action: PowerAction) -> Result<Response, Response> {
        let action = match action {
            PowerAction::Lock => return self.call("lock", json!({})),
            PowerAction::Sleep => TimerAction::Sleep,
            PowerAction::Restart => TimerAction::Restart,
            PowerAction::Shutdown => TimerAction::Shutdown,
            PowerAction::Signout | PowerAction::Switchuser => {
                if self.helper().is_none() {
                    return Err(not_signed_in());
                }
                let what = if action == PowerAction::Signout {
                    SessionAction::SignOut
                } else {
                    SessionAction::Switch
                };
                self.later(move |me| me.sys.session(what), "session");
                return Ok(Response::empty(204));
            }
            PowerAction::Firmware => {
                self.later(|me| me.sys.firmware(), "firmware restart");
                return Ok(Response::empty(204));
            }
        };
        self.run_power_later(action);
        Ok(Response::empty(204))
    }

    /// Runs `f` a moment after the response is written, as [`Agent::run_power_later`] does.
    fn later(
        &self,
        f: impl FnOnce(&Agent) -> Result<(), String> + Send + 'static,
        what: &'static str,
    ) {
        let me = self.me.upgrade();
        let delay = Duration::from_millis(
            self.power_delay_ms
                .load(std::sync::atomic::Ordering::Relaxed),
        );
        std::thread::spawn(move || {
            std::thread::sleep(delay);
            if let Some(me) = me
                && let Err(e) = f(&me)
            {
                crate::log(&format!("{what} failed: {e}"));
            }
        });
    }

    /// Keep awake for `minutes` from now, or stop with 0.
    fn set_awake(&self, minutes: u32) -> Result<Response, Response> {
        if minutes > AWAKE_MAX_MINUTES {
            return Err(Response::error(400, "awake", "Up to 24 hours"));
        }
        let on = minutes > 0;
        self.sys
            .keep_awake(on)
            .map_err(|e| Response::error(500, "awake_failed", &e))?;
        let now = self.sys.now();
        let mut g = self.lock();
        g.awake_until = on.then(|| now + i64::from(minutes) * 60);
        self.bump(&mut g);
        self.timer_cv.notify_all();
        Ok(Response::empty(204))
    }

    fn set_plan(&self, id: &str) -> Result<Response, Response> {
        if !self.lock().plans.0.iter().any(|p| p.id == id) {
            return Err(Response::error(
                404,
                "no_plan",
                "Windows has no such power plan",
            ));
        }
        self.sys
            .set_plan(id)
            .map_err(|e| Response::error(500, "plan_failed", &e))?;
        self.power_tick();
        Ok(Response::empty(204))
    }

    fn foreground(&self) -> Result<Response, Response> {
        let h = self.helper().ok_or_else(not_signed_in)?;
        let v = h
            .call("foreground", json!({}))
            .map_err(|m| Response::error(404, "no_window", &m))?;
        let f: Foreground = serde_json::from_value(v)
            .map_err(|_| Response::error(404, "no_window", "No app in front"))?;
        Ok(Response::json(200, &f))
    }

    /// Keys and text from a scene; a key left held is let go at the end, as when the stream ends.
    fn input_once(&self, inputs: &[crate::input::Input]) -> Result<Response, Response> {
        if !crate::input::valid(inputs) {
            return Err(Response::error(
                400,
                "bad_request",
                "The input is not valid",
            ));
        }
        let mut held = Vec::new();
        crate::input::track_held(inputs, &mut held);
        let mut all = inputs.to_vec();
        all.extend(crate::input::let_go(&held));
        match self.forward_input(&all) {
            None => Err(not_signed_in()),
            Some(crate::input::Ack::Refused) => Err(Response::error(
                409,
                "refused",
                "Windows did not take it: an app running as administrator, or the lock screen, is in front",
            )),
            Some(crate::input::Ack::Taken) => Ok(Response::empty(204)),
        }
    }

    fn display_color(&self, args: Value) -> Result<Response, Response> {
        let h = self.helper().ok_or_else(not_signed_in)?;
        let value = h
            .call("display.color", args)
            .map_err(|m| Response::error(409, "color_unavailable", &m))?;
        Ok(Response::json(200, &value))
    }

    fn display_modes(&self, args: Value) -> Result<Response, Response> {
        let h = self.helper().ok_or_else(not_signed_in)?;
        let value = h
            .call("display.modes", args)
            .map_err(|m| Response::error(409, "mode_unavailable", &m))?;
        Ok(Response::json(200, &value))
    }

    fn keyboard(&self) -> Result<Response, Response> {
        let h = self.helper().ok_or_else(not_signed_in)?;
        let v = h
            .call("keyboard", json!({}))
            .map_err(|m| Response::error(500, "keyboard_failed", &m))?;
        let k: KeyboardState = serde_json::from_value(v)
            .map_err(|_| Response::error(500, "keyboard_failed", "The PC sent no keyboard"))?;
        Ok(Response::json(200, &k))
    }

    fn history(&self) -> PowerHistory {
        let events = self.sys.power_events();
        let requests = self.sys.power_requests();
        let (armed, network) = self.sys.wake_armed();
        let g = self.lock();
        let mut devices: Vec<WakeDevice> = armed
            .iter()
            .map(|n| WakeDevice {
                name: n.clone(),
                armed: true,
                network: network.as_deref() == Some(n.as_str()),
            })
            .collect();
        for n in &g.wake_off {
            if !armed.contains(n) {
                devices.push(WakeDevice {
                    name: n.clone(),
                    armed: false,
                    network: network.as_deref() == Some(n.as_str()),
                });
            }
        }
        PowerHistory {
            events: crate::history::join(events, &g.own),
            requests,
            wake_devices: devices,
        }
    }

    /// Stops a device waking the PC, or lets it again; never the adapter Wake from the phone needs.
    fn wake_device(&self, name: &str, armed: bool) -> Result<Response, Response> {
        let (list, network) = self.sys.wake_armed();
        if !armed && network.as_deref() == Some(name) {
            return Err(Response::error(
                409,
                "wake_needed",
                "Wake from the phone needs this device",
            ));
        }
        let known =
            list.iter().any(|n| n == name) || self.lock().wake_off.iter().any(|n| n == name);
        if !known {
            return Err(Response::error(404, "no_device", "No such wake device"));
        }
        self.sys
            .set_wake_device(name, armed)
            .map_err(|e| Response::error(500, "wake_device_failed", &e))?;
        let mut g = self.lock();
        g.wake_off.retain(|n| n != name);
        if !armed {
            g.wake_off.push(name.to_string());
        }
        self.save("wake-off.json", &g.wake_off);
        Ok(Response::empty(204))
    }

    fn set_schedule(&self, rules: Vec<PowerRule>) -> Result<Response, Response> {
        crate::quiet::check(&rules).map_err(|m| Response::error(400, "schedule", m))?;
        let mut g = self.lock();
        self.save("schedule.json", &rules);
        g.schedule = rules;
        g.schedule_armed = None;
        self.bump(&mut g);
        drop(g);
        self.power_tick();
        Ok(Response::empty(204))
    }

    /// Turns the volume down to the night limit when it is above it (on its own thread: the helper's reply would
    /// come on the thread that delivers this event).
    fn keep_night_limit(&self, g: &Inner, volume: Option<u8>) {
        let Some(max) = volume.and_then(|v| {
            crate::sound::clamp(
                g.night_limit.as_ref(),
                v,
                self.sys.now(),
                self.sys.utc_offset(),
            )
        }) else {
            return;
        };
        if let Some(h) = self.helper() {
            std::thread::spawn(move || {
                if let Err(e) = h.call("sound.volume", json!({"volume": max})) {
                    crate::log(&format!("night limit: {e}"));
                }
            });
        }
    }

    fn set_night_schedule(&self, schedule: Option<NightSchedule>) -> Result<Response, Response> {
        let _serial = self.night_change.lock().unwrap();
        if let Some(s) = schedule {
            if s.from >= 1440 || s.to >= 1440 || s.from == s.to {
                return Err(Response::error(
                    400,
                    "bad_request",
                    "Choose two different times",
                ));
            }
            self.display_has(
                |d| d.night_light.is_some(),
                "night_light_unknown",
                "Night light unavailable",
            )?;
        }
        let applied = self.apply_night(schedule, None)?;
        let mut g = self.lock();
        self.save("night-schedule.json", &schedule);
        g.night_schedule = schedule;
        g.night_applied = applied;
        self.bump(&mut g);
        Ok(Response::empty(204))
    }

    // Only apply on a boundary or after sign-in. A manual override lasts to the next boundary.
    fn apply_night(
        &self,
        schedule: Option<NightSchedule>,
        previous: Option<bool>,
    ) -> Result<Option<bool>, Response> {
        let Some(s) = schedule else { return Ok(None) };
        let on = crate::sound::within(s.from, s.to, self.sys.now(), self.sys.utc_offset());
        if Some(on) != previous {
            let Some(current) = self.lock().display.as_ref().and_then(|d| d.night_light) else {
                return Ok(None);
            };
            if current != on {
                self.call("display.nightlight", json!({"on":on}))?;
            }
        }
        Ok(Some(on))
    }

    fn set_night_limit(&self, limit: Option<NightLimit>) -> Result<Response, Response> {
        if limit.as_ref().is_some_and(|l| !crate::sound::valid(l)) {
            return Err(Response::error(
                400,
                "bad_request",
                "The limit is from and to a minute of the day (0 to 1439, not the same) and a volume of 0 to 100",
            ));
        }
        let mut g = self.lock();
        match &limit {
            Some(l) => self.save("night-limit.json", l),
            None => self.save("night-limit.json", &Value::Null),
        }
        g.night_limit = limit;
        let volume = g.sound.as_ref().map(|s| s.volume);
        self.keep_night_limit(&g, volume);
        self.bump(&mut g);
        Ok(Response::empty(204))
    }

    fn text_ok(text: &str) -> Result<(), Response> {
        if text.trim().is_empty() || text.chars().count() > crate::notes::MAX_TEXT {
            return Err(Response::error(
                400,
                "bad_request",
                "The text is 1 to 300 characters",
            ));
        }
        Ok(())
    }

    fn new_id() -> String {
        hex(&crate::pairing::random::<4>())
    }

    /// Shows a message on the PC's screen.
    fn message(&self, text: &str) -> Result<Response, Response> {
        Self::text_ok(text)?;
        let h = self.helper().ok_or_else(not_signed_in)?;
        h.notify(
            "note",
            json!(Note {
                id: Self::new_id(),
                kind: NoteKind::Message,
                text: text.trim().into(),
                until: None
            }),
        );
        Ok(Response::empty(204))
    }

    /// Reads text aloud through the PC's speakers in a voice for its language.
    fn say(&self, text: &str) -> Result<Response, Response> {
        Self::text_ok(text)?;
        let h = self.helper().ok_or_else(not_signed_in)?;
        let v = h
            .call("say", json!({"text": text.trim()}))
            .map_err(|m| Response::error(409, "no_voice", &m))?;
        Ok(Response::json(200, &v))
    }

    fn add_reminder(&self, r: ReminderRequest) -> Result<Response, Response> {
        let now = self.sys.now();
        let mut g = self.lock();
        crate::notes::check(&r.text, r.at_unix, now, g.reminders.len())
            .map_err(|m| Response::error(400, "bad_request", m))?;
        let reminder = Reminder {
            id: Self::new_id(),
            text: r.text.trim().into(),
            at_unix: r.at_unix,
            countdown: r.countdown,
        };
        g.reminders.push(reminder.clone());
        self.save("reminders.json", &g.reminders);
        self.bump(&mut g);
        drop(g);
        self.timer_cv.notify_all();
        // A countdown shows at once and counts down on the PC by itself.
        if reminder.countdown {
            self.notify_helper(
                "note",
                json!(Note {
                    id: reminder.id.clone(),
                    kind: NoteKind::Countdown,
                    text: reminder.text.clone(),
                    until: Some(reminder.at_unix),
                }),
            );
        }
        Ok(Response::json(201, &json!({"id": reminder.id})))
    }

    fn remove_reminder(&self, req: &Request) -> Result<Response, Response> {
        let id = req
            .query
            .split('&')
            .find_map(|kv| kv.strip_prefix("id="))
            .and_then(unpct)
            .ok_or_else(|| Response::error(400, "bad_request", "Which reminder?"))?;
        let mut g = self.lock();
        let before = g.reminders.len();
        g.reminders.retain(|r| r.id != id);
        if g.reminders.len() == before {
            return Err(Response::error(404, "not_found", "No such reminder"));
        }
        self.save("reminders.json", &g.reminders);
        self.bump(&mut g);
        drop(g);
        self.notify_helper("note.cancel", json!({"id": id}));
        Ok(Response::empty(204))
    }

    /// Shows the reminders that came due while someone is signed in; returns the seconds to the next one.
    pub fn reminders_tick(&self) -> Option<i64> {
        let now = self.sys.now();
        let helper = self.helper();
        let mut g = self.lock();
        let had = g.reminders.len();
        let (due, mut left) = crate::notes::due(std::mem::take(&mut g.reminders), now);
        let mut shown = Vec::new();
        for r in due {
            match &helper {
                Some(_) => shown.push(r),
                // Nobody to show it to yet: it waits (until it is stale).
                None => left.push(r),
            }
        }
        g.reminders = left;
        if g.reminders.len() != had {
            self.save("reminders.json", &g.reminders);
            self.bump(&mut g);
        }
        let next = crate::notes::next_wait(&g.reminders, now);
        drop(g);
        if let Some(h) = helper {
            for r in shown.into_iter().filter(|r| !r.countdown) {
                h.notify(
                    "note",
                    json!(Note {
                        id: r.id,
                        kind: NoteKind::Reminder,
                        text: r.text,
                        until: None
                    }),
                );
            }
        }
        next
    }

    /// Shows reminders on time until [`Agent::stop`]; call on its own thread.
    pub fn run_reminders(self: &Arc<Self>) {
        loop {
            let next = self.reminders_tick();
            let g = self.lock();
            if g.stopping {
                return;
            }
            let wait = next.unwrap_or(30).clamp(1, 30) as u64;
            let _ = self
                .timer_cv
                .wait_timeout(g, Duration::from_secs(wait))
                .unwrap_or_else(|e| e.into_inner());
        }
    }

    /// Pauses the media in `minutes`, fading the volume over the last [`crate::sound::FADE`] seconds, or stops.
    fn set_media_sleep(&self, minutes: Option<u32>) -> Result<Response, Response> {
        if minutes.is_some_and(|m| m == 0 || m > crate::sound::MAX_SLEEP_MINUTES) {
            return Err(Response::error(
                400,
                "bad_request",
                "The media sleep timer is 1 to 240 minutes",
            ));
        }
        if minutes.is_some() && self.helper().is_none() {
            return Err(not_signed_in());
        }
        let mut g = self.lock();
        let start = g.media_sleep.is_none() && minutes.is_some();
        g.media_sleep = minutes.map(|m| self.sys.now() + m as i64 * 60);
        self.bump(&mut g);
        drop(g);
        self.timer_cv.notify_all();
        if start && let Some(me) = self.me.upgrade() {
            std::thread::spawn(move || me.media_sleep_loop());
        }
        Ok(Response::empty(204))
    }

    /// Waits for the media sleep timer, fades and pauses; a cancelled timer puts the volume back.
    fn media_sleep_loop(&self) {
        let mut start: Option<u8> = None;
        let restore = |start: Option<u8>| {
            if let (Some(v), Some(h)) = (start, self.helper()) {
                let _ = h.call("sound.volume", json!({"volume": v}));
            }
        };
        loop {
            let g = self.lock();
            if g.stopping {
                return;
            }
            let Some(due) = g.media_sleep else {
                drop(g);
                restore(start);
                return;
            };
            let volume = g.sound.as_ref().map(|s| s.volume);
            drop(g);
            let left = due - self.sys.now();
            if left <= 0 {
                if let Some(h) = self.helper() {
                    let media: Option<Media> = self.lock().media.clone();
                    for s in media.iter().flat_map(|m| &m.sessions).filter(|s| s.playing) {
                        let _ =
                            h.call("media.command", json!({"action": "pause", "session": s.id}));
                    }
                }
                std::thread::sleep(Duration::from_millis(
                    self.power_delay_ms
                        .load(std::sync::atomic::Ordering::Relaxed),
                ));
                restore(start);
                let mut g = self.lock();
                if g.media_sleep == Some(due) {
                    g.media_sleep = None;
                    self.bump(&mut g);
                }
                crate::log("the media sleep timer paused the media");
                return;
            }
            if left <= crate::sound::FADE {
                let from = *start.get_or_insert(volume.unwrap_or(0));
                let v = crate::sound::faded(from, left);
                if volume != Some(v)
                    && let Some(h) = self.helper()
                {
                    let _ = h.call("sound.volume", json!({"volume": v}));
                }
            }
            let wait = if left <= crate::sound::FADE + 1 {
                1
            } else {
                (left - crate::sound::FADE).min(30)
            };
            let g = self.lock();
            let _ = self
                .timer_cv
                .wait_timeout(g, Duration::from_secs(wait as u64))
                .unwrap_or_else(|e| e.into_inner());
        }
    }

    /// Starts watching for the PC to go quiet, or stops.
    fn set_quiet(&self, want: Option<Quiet>) -> Result<Response, Response> {
        if let Some(q) = &want {
            crate::quiet::check_quiet(q).map_err(|m| Response::error(400, "quiet", m))?;
        }
        let mut g = self.lock();
        let start = g.quiet.is_none() && want.is_some();
        g.quiet = want.map(crate::quiet::Watch::new);
        self.bump(&mut g);
        drop(g);
        if start && let Some(me) = self.me.upgrade() {
            std::thread::spawn(move || me.quiet_loop());
        }
        Ok(Response::empty(204))
    }

    /// Reads the PC every few seconds while a watch for quiet is on; when it has gone quiet, sets the timer a
    /// little ahead, so the warning and Cancel work as for any timer.
    fn quiet_loop(&self) {
        let mut sampler = self.sys.sampler();
        let mut prev = sampler.sample(false);
        loop {
            std::thread::sleep(Duration::from_millis(
                self.quiet_ms.load(std::sync::atomic::Ordering::Relaxed),
            ));
            if self.lock().quiet.is_none() || self.lock().stopping {
                return;
            }
            let now_sample = sampler.sample(false);
            let m = crate::sensors::monitor(&prev, &now_sample);
            prev = now_sample;
            let idle = self
                .helper()
                .and_then(|h| h.call("idle", json!({})).ok())
                .and_then(|v| v["seconds"].as_u64());
            let reading = crate::quiet::Reading {
                net_down: m.net_down,
                cpu: m.cpu_load,
                idle,
            };
            let now = self.sys.now();
            let mut g = self.lock();
            let Some(w) = g.quiet.as_mut() else { return };
            if !w.step(reading, now) {
                continue;
            }
            let action = w.want.action;
            g.quiet = None;
            let timer = Timer {
                action,
                due_unix: now + crate::quiet::QUIET_TIMER,
            };
            if g.timers.set(timer, now).is_ok() {
                g.timer_by = By::Quiet;
                crate::log(&format!("the PC went quiet: {action:?} by the timer"));
                self.timer_changed(&mut g);
            } else {
                self.bump(&mut g);
            }
            drop(g);
            self.notify_helper("timer.clear", json!({}));
            return;
        }
    }

    /// Reads the power plans again, ends a keep awake that ran out, keeps the night volume limit as its window
    /// starts, and turns the schedule's next time into a timer [`crate::quiet::ARM_LEAD`] ahead of it.
    pub fn power_tick(&self) {
        {
            let _serial = self.night_change.lock().unwrap();
            let (schedule, previous) = {
                let g = self.lock();
                (g.night_schedule, g.night_applied)
            };
            if let Ok(applied) = self.apply_night(schedule, previous) {
                self.lock().night_applied = applied;
            }
        }
        {
            let g = self.lock();
            if g.media_sleep.is_none() {
                self.keep_night_limit(&g, g.sound.as_ref().map(|s| s.volume));
            }
        }
        let plans = self.sys.plans();
        let now = self.sys.now();
        let offset = self.sys.utc_offset();
        let mut g = self.lock();
        if let Some((at, action)) = crate::quiet::next(&g.schedule, now, offset)
            && at - now <= crate::quiet::ARM_LEAD
            && g.timers.current.is_none()
            && g.schedule_armed != Some(at)
            && g.timers
                .set(
                    Timer {
                        action,
                        due_unix: at,
                    },
                    now,
                )
                .is_ok()
        {
            g.schedule_armed = Some(at);
            g.timer_by = By::Schedule;
            crate::log(&format!("the schedule set the timer: {action:?}"));
            self.timer_changed(&mut g);
        }
        let mut changed = g.plans != plans;
        g.plans = plans;
        let over = g.awake_until.is_some_and(|t| now >= t);
        if over {
            g.awake_until = None;
            changed = true;
        }
        if changed {
            self.bump(&mut g);
        }
        drop(g);
        if over && let Err(e) = self.sys.keep_awake(false) {
            crate::log(&format!("keep awake off failed: {e}"));
        }
    }

    /// Looks at the power plans and keep awake every 30 s until [`Agent::stop`]; call on its own thread.
    pub fn run_power(self: &Arc<Self>) {
        loop {
            self.power_tick();
            let g = self.lock();
            if g.stopping {
                return;
            }
            let wait = match g.awake_until {
                Some(t) => (t - self.sys.now()).clamp(1, 30) as u64,
                None => 30,
            };
            let g = self
                .timer_cv
                .wait_timeout(g, Duration::from_secs(wait))
                .unwrap_or_else(|e| e.into_inner())
                .0;
            if g.stopping {
                return;
            }
        }
    }

    /// Sleep, Restart or Shut down now. A restart leaves a mark, so the agent that starts next knows the phone
    /// started it (and may sign in by itself, SPEC.md 1.13).
    fn power_now(&self, action: TimerAction, by: By) -> Result<(), String> {
        let now = self.sys.now();
        {
            let mut g = self.lock();
            g.own.push(crate::history::Own {
                at: now,
                action,
                by,
            });
            let over = g.own.len().saturating_sub(crate::history::MAX_OWN);
            g.own.drain(..over);
            self.save("power-log.json", &g.own);
        }
        if action == TimerAction::Restart
            && let Some(d) = &self.dir
        {
            let _ = std::fs::write(d.join(crate::logon::RESTART_MARK), b"");
        }
        self.sys.power(action)
    }

    /// Answers the phone first: the action runs a moment after the response is written.
    fn run_power_later(&self, action: TimerAction) {
        let me = self.me.upgrade();
        let delay = Duration::from_millis(
            self.power_delay_ms
                .load(std::sync::atomic::Ordering::Relaxed),
        );
        std::thread::spawn(move || {
            std::thread::sleep(delay);
            if let Some(me) = me
                && let Err(e) = me.power_now(action, By::Phone)
            {
                crate::log(&format!("power {action:?} failed: {e}"));
            }
        });
    }

    fn set_timer(&self, t: Timer) -> Result<Response, Response> {
        let now = self.sys.now();
        let mut g = self.lock();
        g.timers
            .set(t, now)
            .map_err(|m| Response::error(400, "timer", m))?;
        g.timer_by = By::Timer;
        self.timer_changed(&mut g);
        drop(g);
        self.notify_helper("timer.clear", json!({}));
        Ok(Response::empty(204))
    }

    pub fn cancel_timer(&self) -> bool {
        let mut g = self.lock();
        let had = g.timers.cancel();
        if had {
            self.timer_changed(&mut g);
        }
        drop(g);
        self.notify_helper("timer.clear", json!({}));
        had
    }

    fn extend_timer(&self, minutes: u32) -> Result<Response, Response> {
        let now = self.sys.now();
        let mut g = self.lock();
        g.timers
            .extend(minutes, now)
            .map_err(|m| Response::error(409, "timer", m))?;
        self.timer_changed(&mut g);
        drop(g);
        self.notify_helper("timer.clear", json!({}));
        Ok(Response::empty(204))
    }

    fn art(&self, req: &Request) -> Result<Response, Response> {
        let session = req
            .query
            .split('&')
            .find_map(|kv| kv.strip_prefix("session="))
            .and_then(unpct)
            .ok_or_else(|| Response::error(400, "bad_request", "Which session?"))?;
        let h = self.helper().ok_or_else(not_signed_in)?;
        let v = h
            .call("media.art", json!({"session": session}))
            .map_err(|m| Response::error(404, "no_art", &m))?;
        let data = v["data"]
            .as_str()
            .and_then(unbase64)
            .ok_or_else(|| Response::error(404, "no_art", "No artwork"))?;
        let content_type = match v["mime"].as_str() {
            Some("image/png") => "image/png",
            Some("image/jpeg") => "image/jpeg",
            Some("image/bmp") => "image/bmp",
            Some("image/gif") => "image/gif",
            _ => "application/octet-stream",
        };
        Ok(Response {
            status: 200,
            content_type,
            body: data,
        })
    }

    /// Hands input from the phone to the helper and says what Windows did with it; `None` when nobody is signed in
    /// any more. Pings alone are taken without asking the helper.
    pub fn forward_input(&self, events: &[crate::input::Input]) -> Option<crate::input::Ack> {
        use crate::input::{Ack, Input};
        let h = self.helper()?;
        if events.iter().all(|e| *e == Input::Ping) {
            return Some(Ack::Taken);
        }
        Some(match h.call("input", json!(events)) {
            Ok(v) if v["taken"] == false => Ack::Refused,
            Ok(_) => Ack::Taken,
            Err(e) => {
                crate::log(&format!("input: {e}"));
                Ack::Refused
            }
        })
    }

    // ---- The tray helper's side ----

    /// A state change pushed by the helper.
    pub fn on_helper_event(&self, op: &str, args: Value) {
        if op == "audio" {
            self.audio.publish(&args);
            return;
        }
        let mut g = self.lock();
        match op {
            "sound" => {
                g.sound = serde_json::from_value(args).ok();
                let volume = g.sound.as_ref().map(|s| s.volume);
                // Not while the media sleep timer fades: it turns the volume down itself and back up after.
                if g.media_sleep.is_none() {
                    self.keep_night_limit(&g, volume);
                }
            }
            "media" => g.media = serde_json::from_value(args).ok(),
            "display" => g.display = serde_json::from_value(args).ok(),
            _ => return,
        }
        self.bump(&mut g);
    }

    /// A request from the helper (its tray menu and windows).
    pub fn on_helper_request(&self, op: &str, args: &Value) -> Result<Value, String> {
        match op {
            "pair.open" => {
                let now = self.sys.now();
                let (secret, expires) = self.lock().pairing.open(now);
                let wake = self.sys.wake();
                let a = self.sys.addresses();
                let q = QrPayload {
                    name: self.sys.pc_name(),
                    home: a.home.clone(),
                    port: a.port,
                    tailscale: a.tailscale.clone(),
                    mac: wake.mac,
                    broadcast: wake.broadcast,
                    fingerprint: self.fingerprint.clone(),
                    secret: secret.clone(),
                };
                Ok(json!({
                    "uri": q.to_uri(), "name": q.name, "home": q.home, "tailscale": q.tailscale, "port": q.port,
                    "fingerprint": q.fingerprint, "expiresIn": expires - now,
                }))
            }
            "pair.close" => {
                self.lock().pairing.close();
                Ok(json!({}))
            }
            "phones" => {
                let g = self.lock();
                Ok(json!(
                    g.phones
                        .iter()
                        .map(|p| json!({"id": p.id, "name": p.name, "pairedUnix": p.paired_unix}))
                        .collect::<Vec<_>>()
                ))
            }
            "phones.remove" => {
                let id = args["id"].as_str().ok_or("Which phone?")?;
                if self.remove_phone(id) {
                    Ok(json!({}))
                } else {
                    Err("No such phone".into())
                }
            }
            "timer" => Ok(json!(self.lock().timers.current)),
            "log" => Ok(json!({"text": crate::log_text(args["full"].as_bool().unwrap_or(false))})),
            "status" => {
                let g = self.lock();
                let (phones, timer, relay, watchers) = (
                    g.phones.iter().map(|p| p.name.clone()).collect::<Vec<_>>(),
                    g.timers.current.clone(),
                    g.relay.clone(),
                    g.watchers,
                );
                drop(g);
                Ok(json!({
                    "version": VERSION,
                    "now": self.sys.now(),
                    "port": crate::proto::PORT,
                    "wake": self.sys.wake(),
                    "addresses": self.sys.addresses(),
                    "phones": phones,
                    "listening": watchers,
                    "timer": timer,
                    "relay": relay,
                }))
            }
            "timer.cancel" => {
                self.cancel_timer();
                Ok(json!({}))
            }
            "timer.extend" => {
                self.extend_timer(EXTEND_MINUTES)
                    .map_err(|r| String::from_utf8_lossy(&r.body).into_owned())?;
                Ok(json!({}))
            }
            _ => Err(format!("unknown request {op}")),
        }
    }

    // ---- The timer ----

    /// Runs the timer until [`Agent::stop`]; call on its own thread.
    pub fn run_timers(self: &Arc<Self>) {
        let mut g = self.lock();
        loop {
            if g.stopping {
                return;
            }
            let now = self.sys.now();
            match g.timers.tick(now) {
                Tick::Idle => g = self.timer_cv.wait(g).unwrap_or_else(|e| e.into_inner()),
                Tick::Wait(s) => {
                    // At most 30 s at a time: the wall clock, not the sleeping CPU, decides when a timer is due.
                    let d = Duration::from_secs(s.clamp(1, 30) as u64);
                    g = self
                        .timer_cv
                        .wait_timeout(g, d)
                        .unwrap_or_else(|e| e.into_inner())
                        .0;
                }
                Tick::Warn(t) => {
                    self.bump(&mut g);
                    drop(g);
                    self.notify_helper("timer.warn", json!(t));
                    g = self.lock();
                }
                Tick::Fire(action) => {
                    let by = g.timer_by;
                    self.save("timer.json", &g.timers.current);
                    self.bump(&mut g);
                    drop(g);
                    self.notify_helper("timer.clear", json!({}));
                    crate::log(&format!("timer: {action:?}"));
                    if let Err(e) = self.power_now(action, by) {
                        crate::log(&format!("timer {action:?} failed: {e}"));
                    }
                    g = self.lock();
                }
                Tick::Dropped(t) => {
                    self.save("timer.json", &g.timers.current);
                    self.bump(&mut g);
                    drop(g);
                    self.notify_helper("timer.clear", json!({}));
                    crate::log(&format!(
                        "timer missed while the PC was off or asleep: {t:?}"
                    ));
                    g = self.lock();
                }
            }
        }
    }
}

const KNOWN: &[&str] = &[
    "/v1/pair",
    "/v1/events",
    "/v1/input",
    "/v1/state",
    "/v1/power",
    "/v1/power/awake",
    "/v1/power/plan",
    "/v1/power/schedule",
    "/v1/power/quiet",
    "/v1/power/history",
    "/v1/keyboard",
    "/v1/processes",
    "/v1/game-tools",
    "/v1/games",
    "/v1/mirror",
    "/v1/files",
    "/v1/clipboard",
    "/v1/windows",
    "/v1/foreground",
    "/v1/input/once",
    "/v1/keyboard/layout",
    "/v1/power/wake-device",
    "/v1/timer",
    "/v1/timer/extend",
    "/v1/sound/output",
    "/v1/sound/volume",
    "/v1/sound/mute",
    "/v1/sound/app",
    "/v1/sound/mic",
    "/v1/sound/mic/input",
    "/v1/sound/night-limit",
    "/v1/audio",
    "/v1/display/night-schedule",
    "/v1/media/sleep",
    "/v1/message",
    "/v1/say",
    "/v1/reminders",
    "/v1/launch",
    "/v1/info",
    "/v1/health",
    "/v1/repairs",
    "/v1/privacy",
    "/v1/network",
    "/v1/updates",
    "/v1/journal",
    "/v1/relay",
    "/v1/launch/choices",
    "/v1/launch/open",
    "/v1/launch/remove",
    "/v1/launch/run",
    "/v1/media",
    "/v1/media/art",
    "/v1/display/modes",
    "/v1/display/color",
    "/v1/display/screen",
    "/v1/display/hdr",
    "/v1/display/refresh",
    "/v1/display/nightlight",
];

#[cfg(test)]
pub mod tests {
    use super::*;
    use std::sync::atomic::{AtomicI64, Ordering};

    pub struct FakeSystem {
        pub now: Arc<AtomicI64>,
        pub powered: Arc<Mutex<Vec<TimerAction>>>,
        /// Keep awake, plan, session and firmware calls, in order, as words.
        pub calls: Arc<Mutex<Vec<String>>>,
    }

    /// The adapter Wake from the phone uses, in protocol/fixtures/power-history.json.
    pub const NIC: &str = "Realtek PCIe 2.5GbE Family Controller";
    /// Kyiv in winter, UTC+2.
    pub const KYIV: i64 = 7200;
    /// The plans in protocol/fixtures/state.json.
    pub const BALANCED: &str = "381b4222-f694-41f0-9685-ff5bb260df2e";
    pub const HIGH: &str = "8c5e7fda-e8bf-4a96-9a85-a6e23a8c635c";

    impl System for FakeSystem {
        fn pc_name(&self) -> String {
            "DESKTOP 7800X3D".into()
        }
        fn power(&self, action: TimerAction) -> Result<(), String> {
            self.powered.lock().unwrap().push(action);
            Ok(())
        }
        fn wake(&self) -> WakeInfo {
            WakeInfo {
                ready: true,
                missing: vec![],
                mac: "60cf8476588f".into(),
                broadcast: "192.168.31.255".into(),
            }
        }
        fn addresses(&self) -> Addresses {
            Addresses {
                home: Some("192.168.31.166".into()),
                tailscale: None,
                port: PORT,
            }
        }
        fn now(&self) -> i64 {
            self.now.load(Ordering::SeqCst)
        }
        fn sampler(&self) -> Box<dyn Sampler> {
            Box::new(Recorded(0))
        }
        fn network(&self, _: &serde_json::Value) -> Result<serde_json::Value, String> {
            Ok(serde_json::from_str(include_str!("../../protocol/fixtures/network.json")).unwrap())
        }
        fn journal(&self) -> serde_json::Value {
            serde_json::from_str(include_str!("../../protocol/fixtures/journal.json")).unwrap()
        }
        fn repairs(
            &self,
            command: Option<RepairRequest>,
            _: Arc<dyn HelperLink>,
        ) -> Result<Value, String> {
            let mut value: Value =
                serde_json::from_str(include_str!("../../protocol/fixtures/repairs.json")).unwrap();
            if let Some(r) = command {
                value["active"] = json!(r.action);
            }
            Ok(value)
        }
        fn updates(&self) -> Result<serde_json::Value, String> {
            Ok(serde_json::from_str(include_str!("../../protocol/fixtures/updates.json")).unwrap())
        }
        fn health(&self) -> crate::health::Health {
            crate::health::Health::default()
        }
        fn info(&self) -> Info {
            serde_json::from_str(include_str!("../../protocol/fixtures/info.json")).unwrap()
        }
        fn keep_awake(&self, on: bool) -> Result<(), String> {
            self.calls.lock().unwrap().push(format!("awake {on}"));
            Ok(())
        }
        fn plans(&self) -> (Vec<PowerPlan>, Option<String>) {
            let active = self
                .calls
                .lock()
                .unwrap()
                .iter()
                .rev()
                .find_map(|c| c.strip_prefix("plan ").map(String::from))
                .unwrap_or_else(|| BALANCED.into());
            let plan = |id: &str, name: &str| PowerPlan {
                id: id.into(),
                name: name.into(),
            };
            (
                vec![plan(BALANCED, "Balanced"), plan(HIGH, "High performance")],
                Some(active),
            )
        }
        fn set_plan(&self, id: &str) -> Result<(), String> {
            self.calls.lock().unwrap().push(format!("plan {id}"));
            Ok(())
        }
        fn session(&self, action: SessionAction) -> Result<(), String> {
            self.calls
                .lock()
                .unwrap()
                .push(format!("session {action:?}"));
            Ok(())
        }
        fn firmware(&self) -> Result<(), String> {
            self.calls.lock().unwrap().push("firmware".into());
            Ok(())
        }
        fn utc_offset(&self) -> i64 {
            KYIV
        }
        fn power_events(&self) -> Vec<PowerEvent> {
            let e = |at, kind, source: Option<&str>| PowerEvent {
                at,
                kind,
                by: None,
                source: source.map(String::from),
            };
            vec![
                e(1_765_990_000, PowerEventKind::Boot, None),
                e(1_766_003_000, PowerEventKind::Wake, Some(NIC)),
                e(1_766_000_002, PowerEventKind::Sleep, None),
            ]
        }
        fn power_requests(&self) -> Vec<AwakeHolder> {
            crate::history::requests("DISPLAY:\n[PROCESS] C:\\Apps\\chrome.exe\nVideo Wake Lock\n")
        }
        fn wake_armed(&self) -> (Vec<String>, Option<String>) {
            let calls = self.calls.lock().unwrap();
            let off = |n: &str| {
                calls
                    .iter()
                    .rev()
                    .find_map(|c| c.strip_prefix(&format!("wake {n} ")))
                    == Some("false")
            };
            let armed = [NIC, "HID Keyboard Device"]
                .into_iter()
                .filter(|n| !off(n))
                .map(String::from)
                .collect();
            (armed, Some(NIC.into()))
        }
        fn set_wake_device(&self, name: &str, armed: bool) -> Result<(), String> {
            self.calls
                .lock()
                .unwrap()
                .push(format!("wake {name} {armed}"));
            Ok(())
        }
        fn logon_store(&self, password: &str) -> Result<String, crate::logon::VaultError> {
            match password {
                PASSWORD => Ok("dkurocl".into()),
                "no account" => Err(crate::logon::VaultError::NoAccount),
                _ => Err(crate::logon::VaultError::WrongPassword),
            }
        }
        fn logon_clear(&self) {}
        fn logon_account(&self) -> Option<String> {
            None
        }
    }

    /// The password in protocol/fixtures/logon-password.json.
    pub const PASSWORD: &str = "correct horse battery staple";

    /// The samples recorded on the owner's PC, over and over.
    struct Recorded(usize);

    impl Sampler for Recorded {
        fn sample(&mut self, _: bool) -> crate::sensors::Sample {
            let v: Vec<crate::sensors::Sample> =
                serde_json::from_str(include_str!("../../protocol/fixtures/sensor-samples.json"))
                    .unwrap();
            self.0 += 1;
            v[(self.0 - 1) % 2].clone()
        }
    }

    pub struct FakeHelper {
        pub calls: Mutex<Vec<(String, Value)>>,
        pub notes: Mutex<Vec<(String, Value)>>,
        /// What the helper says Windows did with input; `None` is no answer.
        pub input_taken: Mutex<Option<bool>>,
    }

    impl Default for FakeHelper {
        fn default() -> Self {
            FakeHelper {
                calls: Mutex::default(),
                notes: Mutex::default(),
                input_taken: Mutex::new(Some(true)),
            }
        }
    }

    impl HelperLink for FakeHelper {
        fn call(&self, op: &str, args: Value) -> Result<Value, String> {
            self.calls.lock().unwrap().push((op.into(), args.clone()));
            match op {
                "media.art" if args["session"] == "Spotify.exe" => {
                    Ok(json!({"mime": "image/png", "data": base64(b"\x89PNG")}))
                }
                "media.art" => Err("No artwork".into()),
                "startup" | "services" | "tasks" if args.get("id").is_none() => {
                    Ok(serde_json::from_str(match op {
                        "startup" => include_str!("../../protocol/fixtures/startup.json"),
                        "services" => include_str!("../../protocol/fixtures/services.json"),
                        _ => include_str!("../../protocol/fixtures/tasks.json"),
                    })
                    .unwrap())
                }
                "devices" if args.get("id").is_none() => Ok(serde_json::from_str(include_str!(
                    "../../protocol/fixtures/devices.json"
                ))
                .unwrap()),
                "devices" if args["id"] == "0000000000000000" => Err("Refresh".into()),
                "discord" | "obs" | "qbt" if args.get("id").is_none() => {
                    Ok(serde_json::from_str(match op {
                        "discord" => include_str!("../../protocol/fixtures/studio-discord.json"),
                        "obs" => include_str!("../../protocol/fixtures/studio-obs.json"),
                        _ => include_str!("../../protocol/fixtures/studio-qbt.json"),
                    })
                    .unwrap())
                }
                "monitor.list" => Ok(serde_json::from_str(include_str!(
                    "../../protocol/fixtures/monitor-ddc.json"
                ))
                .unwrap()),
                "monitor.set" if args["id"] == "gone" => Err("No monitor".into()),
                "display.color" => Ok(serde_json::from_str(include_str!(
                    "../../protocol/fixtures/display-color.json"
                ))
                .unwrap()),
                "display.modes" => Ok(serde_json::from_str(include_str!(
                    "../../protocol/fixtures/display-modes.json"
                ))
                .unwrap()),
                "keyboard" => Ok(serde_json::from_str(include_str!(
                    "../../protocol/fixtures/keyboard.json"
                ))
                .unwrap()),
                "keyboard.layout" if args["id"] == "nope" => Err("No such layout".into()),
                "say" if args["text"] == "no voice" => Err("The PC has no Ukrainian voice".into()),
                "say" => Ok(json!({"voice": "Microsoft Zira"})),
                "foreground" => Ok(serde_json::from_str(include_str!(
                    "../../protocol/fixtures/foreground.json"
                ))
                .unwrap()),
                "sound.output" if args["id"] == "missing" => Err("No such output".into()),
                "input" => match *self.input_taken.lock().unwrap() {
                    Some(taken) => Ok(json!({ "taken": taken })),
                    None => Err("no answer to input".into()),
                },
                "launch.choices" => Ok(serde_json::from_str(include_str!(
                    "../../protocol/fixtures/launch-choices.json"
                ))
                .unwrap()),
                _ => Ok(json!({})),
            }
        }
        fn notify(&self, op: &str, args: Value) {
            self.notes.lock().unwrap().push((op.into(), args));
        }
    }

    pub struct Rig {
        pub agent: Arc<Agent>,
        pub now: Arc<AtomicI64>,
        pub powered: Arc<Mutex<Vec<TimerAction>>>,
        pub calls: Arc<Mutex<Vec<String>>>,
        pub token: String,
    }

    pub fn rig_in(dir: Option<PathBuf>) -> Rig {
        let now = Arc::new(AtomicI64::new(1_766_000_000));
        let powered = Arc::new(Mutex::new(Vec::new()));
        let calls = Arc::new(Mutex::new(Vec::new()));
        let agent = Agent::new(
            Box::new(FakeSystem {
                now: now.clone(),
                powered: powered.clone(),
                calls: calls.clone(),
            }),
            dir,
            "ab".repeat(32),
        )
        .with_power_delay(Duration::ZERO);
        let mut rig = Rig {
            agent,
            now,
            powered,
            calls,
            token: String::new(),
        };
        let open = rig
            .agent
            .on_helper_request("pair.open", &json!({}))
            .unwrap();
        let secret = QrPayload::parse(open["uri"].as_str().unwrap())
            .unwrap()
            .secret;
        let r = rig.send(
            "POST",
            "/v1/pair",
            None,
            &json!({"secret": secret, "name": "Pixel"}).to_string(),
        );
        assert_eq!(r.status, 200);
        let pr: PairResponse = serde_json::from_slice(&r.body).unwrap();
        rig.token = pr.token;
        rig
    }

    pub fn rig() -> Rig {
        rig_in(None)
    }

    impl Rig {
        pub fn send(&self, method: &str, path: &str, token: Option<&str>, body: &str) -> Response {
            let (path, query) = path.split_once('?').unwrap_or((path, ""));
            let mut headers = vec![];
            if let Some(t) = token {
                headers.push(("Authorization".into(), format!("Bearer {t}")));
            }
            let req = Request {
                method: method.into(),
                path: path.into(),
                query: query.into(),
                headers,
                body: body.as_bytes().to_vec(),
            };
            match self.agent.handle(&req) {
                Reply::Http(r) => r,
                Reply::Events | Reply::Audio { .. } => Response::empty(299),
                Reply::Input { .. } => Response::empty(101),
            }
        }
        pub fn ok(&self, method: &str, path: &str, body: &str) -> Response {
            self.send(method, path, Some(&self.token.clone()), body)
        }
    }

    fn wait_for(cond: impl Fn() -> bool) {
        for _ in 0..200 {
            if cond() {
                return;
            }
            std::thread::sleep(Duration::from_millis(5));
        }
        panic!("condition not met in time");
    }

    #[test]
    fn network_is_private_and_post_only() {
        let r = rig();
        let uri = "/v1/network";
        assert_eq!(r.send("POST", uri, None, "{}").status, 401);
        assert_eq!(r.ok("GET", uri, "").status, 405);
        assert_eq!(r.ok("POST", uri, "bad").status, 400);
        let v: serde_json::Value =
            serde_json::from_slice(&r.ok("POST", uri, r#"{"action":"local"}"#).body).unwrap();
        assert_eq!(v["devices"][0]["ip"], "192.168.1.1");
    }

    #[test]
    fn needs_a_token() {
        let r = rig();
        assert_eq!(r.send("GET", "/v1/state", None, "").status, 401);
        assert_eq!(
            r.send("GET", "/v1/state", Some(&"00".repeat(32)), "")
                .status,
            401
        );
        assert_eq!(r.ok("GET", "/v1/state", "").status, 200);
        assert_eq!(r.ok("GET", "/v1/events", "").status, 299);
        assert_eq!(r.ok("GET", "/v1/nothing", "").status, 404);
        assert_eq!(r.ok("GET", "/v1/power", "").status, 405);
        assert_eq!(r.send("GET", "/", None, "").status, 404);
    }

    #[test]
    fn pairing_answers() {
        let r = rig();
        let bad = |body: &str| r.send("POST", "/v1/pair", None, body);
        assert_eq!(bad("{").status, 400);
        let closed = bad(r#"{"secret":"00","name":"x"}"#);
        assert_eq!(closed.status, 403);
        assert!(String::from_utf8_lossy(&closed.body).contains("pairing_closed"));
        r.agent.on_helper_request("pair.open", &json!({})).unwrap();
        assert!(
            String::from_utf8_lossy(&bad(r#"{"secret":"00","name":"x"}"#).body)
                .contains("pairing_wrong")
        );
        r.agent.on_helper_request("pair.close", &json!({})).unwrap();
        assert!(
            String::from_utf8_lossy(&bad(r#"{"secret":"00","name":"x"}"#).body)
                .contains("pairing_closed")
        );
    }

    #[test]
    fn keep_awake_runs_out_and_stops() {
        let r = rig();
        let awake = include_str!("../../protocol/fixtures/power-awake.json");
        assert_eq!(r.ok("PUT", "/v1/power/awake", awake).status, 204);
        let start = r.now.load(Ordering::SeqCst);
        assert_eq!(r.agent.state().power.awake_until, Some(start + 3600));
        assert_eq!(
            r.ok("PUT", "/v1/power/awake", r#"{"minutes":1441}"#).status,
            400
        );
        r.now.store(start + 3599, Ordering::SeqCst);
        r.agent.power_tick();
        assert_eq!(r.agent.state().power.awake_until, Some(start + 3600));
        r.now.store(start + 3600, Ordering::SeqCst);
        r.agent.power_tick();
        assert_eq!(r.agent.state().power.awake_until, None);
        assert_eq!(r.ok("PUT", "/v1/power/awake", awake).status, 204);
        assert_eq!(
            r.ok("PUT", "/v1/power/awake", r#"{"minutes":0}"#).status,
            204
        );
        assert_eq!(r.agent.state().power.awake_until, None);
        assert_eq!(
            *r.calls.lock().unwrap(),
            ["awake true", "awake false", "awake true", "awake false"]
        );
    }

    #[test]
    fn power_plan_matches_the_fixture_and_changes() {
        let r = rig();
        r.agent.power_tick();
        let fixture: State =
            serde_json::from_str(include_str!("../../protocol/fixtures/state.json")).unwrap();
        let s = r.agent.state();
        assert_eq!(
            (s.power.plans, s.power.plan.clone()),
            (fixture.power.plans, fixture.power.plan)
        );
        let plan = include_str!("../../protocol/fixtures/power-plan.json");
        assert_eq!(r.ok("PUT", "/v1/power/plan", plan).status, 204);
        assert_eq!(r.agent.state().power.plan.as_deref(), Some(HIGH));
        assert_eq!(
            r.ok("PUT", "/v1/power/plan", r#"{"id":"nope"}"#).status,
            404
        );
    }

    #[test]
    fn the_schedule_sets_the_timer_ten_minutes_ahead_once() {
        let r = rig();
        // Friday 2026-12-18 20:00 in Kyiv; the weekday rule fires at 23:30.
        let fri_20 = 1_797_616_800;
        let at = fri_20 + 3 * 3600 + 1800;
        r.now.store(fri_20, Ordering::SeqCst);
        let rules = include_str!("../../protocol/fixtures/power-schedule.json");
        assert_eq!(r.ok("PUT", "/v1/power/schedule", rules).status, 204);
        let fixture: State =
            serde_json::from_str(include_str!("../../protocol/fixtures/state.json")).unwrap();
        assert_eq!(r.agent.state().power.schedule, fixture.power.schedule);
        assert_eq!(r.agent.state().timer, None);
        r.now
            .store(at - crate::quiet::ARM_LEAD - 1, Ordering::SeqCst);
        r.agent.power_tick();
        assert_eq!(r.agent.state().timer, None);
        r.now.store(at - crate::quiet::ARM_LEAD, Ordering::SeqCst);
        r.agent.power_tick();
        let sleep_at = Timer {
            action: TimerAction::Sleep,
            due_unix: at,
        };
        assert_eq!(r.agent.state().timer, Some(sleep_at));
        // Cancelled from the phone: that time is not set again.
        assert!(r.agent.cancel_timer());
        r.now.store(at - 60, Ordering::SeqCst);
        r.agent.power_tick();
        assert_eq!(r.agent.state().timer, None);
        let bad = r#"{"rules":[{"days":[],"hour":1,"minute":0,"action":"sleep"}]}"#;
        assert_eq!(r.ok("PUT", "/v1/power/schedule", bad).status, 400);
        let unknown = r#"{"rules":[{"days":[1],"hour":1,"minute":0,"action":"nap"}]}"#;
        assert_eq!(r.ok("PUT", "/v1/power/schedule", unknown).status, 400);
    }

    #[test]
    fn a_quiet_pc_gets_the_timer_and_the_watch_ends() {
        let r = rig();
        let agent = r.agent.clone().with_quiet_every(Duration::from_millis(5));
        let fixture: State =
            serde_json::from_str(include_str!("../../protocol/fixtures/state.json")).unwrap();
        let quiet = include_str!("../../protocol/fixtures/power-quiet.json");
        assert_eq!(r.ok("PUT", "/v1/power/quiet", quiet).status, 204);
        assert_eq!(agent.state().power.quiet, fixture.power.quiet);
        assert_eq!(r.ok("DELETE", "/v1/power/quiet", "").status, 204);
        assert_eq!(agent.state().power.quiet, None);
        let nothing = r#"{"action":"sleep","downloads":false,"work":false,"idleMinutes":null}"#;
        assert_eq!(r.ok("PUT", "/v1/power/quiet", nothing).status, 400);
        // Nobody signed in counts as nobody at the PC.
        let idle = r#"{"action":"shutdown","downloads":false,"work":false,"idleMinutes":30}"#;
        assert_eq!(r.ok("PUT", "/v1/power/quiet", idle).status, 204);
        wait_for(|| agent.state().timer.is_some());
        let now = r.now.load(Ordering::SeqCst);
        let s = agent.state();
        assert_eq!(
            s.timer,
            Some(Timer {
                action: TimerAction::Shutdown,
                due_unix: now + crate::quiet::QUIET_TIMER
            })
        );
        assert_eq!(s.power.quiet, None);
    }

    #[test]
    fn history_matches_the_fixture_and_says_who_did_it() {
        let r = rig();
        assert_eq!(
            r.ok("POST", "/v1/power", r#"{"action":"sleep"}"#).status,
            204
        );
        wait_for(|| r.agent.lock().own.len() == 1);
        let res = r.ok("GET", "/v1/power/history", "");
        assert_eq!(res.status, 200);
        let got: Value = serde_json::from_slice(&res.body).unwrap();
        let want: Value =
            serde_json::from_str(include_str!("../../protocol/fixtures/power-history.json"))
                .unwrap();
        // Before the phone turns the keyboard off, it is armed.
        let mut before = want.clone();
        before["wakeDevices"][1]["armed"] = json!(true);
        assert_eq!(got, before);
        let body = |name: &str, armed: bool| json!({"name": name, "armed": armed}).to_string();
        assert_eq!(
            r.ok("PUT", "/v1/power/wake-device", &body(NIC, false))
                .status,
            409
        );
        assert_eq!(
            r.ok("PUT", "/v1/power/wake-device", &body("Nope", false))
                .status,
            404
        );
        let keyboard = "HID Keyboard Device";
        assert_eq!(
            r.ok("PUT", "/v1/power/wake-device", &body(keyboard, false))
                .status,
            204
        );
        let got: Value =
            serde_json::from_slice(&r.ok("GET", "/v1/power/history", "").body).unwrap();
        assert_eq!(got, want);
        // Turned off from the phone, it stays listed so it can be allowed again.
        assert_eq!(
            r.ok("PUT", "/v1/power/wake-device", &body(keyboard, true))
                .status,
            204
        );
        assert_eq!(r.agent.history().wake_devices.len(), 2);
        assert!(r.agent.history().wake_devices.iter().all(|d| d.armed));
    }

    #[test]
    fn foreground_and_input_once() {
        let r = rig();
        let once = include_str!("../../protocol/fixtures/input-once.json");
        assert_eq!(r.ok("GET", "/v1/foreground", "").status, 503);
        assert_eq!(r.ok("POST", "/v1/input/once", once).status, 503);
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        let res = r.ok("GET", "/v1/foreground", "");
        let got: Foreground = serde_json::from_slice(&res.body).unwrap();
        assert_eq!(
            (got.exe.as_str(), got.name.as_str()),
            ("chrome.exe", "Google Chrome")
        );
        assert_eq!(r.ok("POST", "/v1/input/once", once).status, 204);
        let sent: Vec<crate::input::Input> = {
            let calls = h.calls.lock().unwrap();
            serde_json::from_value(
                calls
                    .iter()
                    .rfind(|(op, _)| op == "input")
                    .unwrap()
                    .1
                    .clone(),
            )
            .unwrap()
        };
        let want: Value = serde_json::from_str(once).unwrap();
        let want: Vec<crate::input::Input> =
            serde_json::from_value(want["inputs"].clone()).unwrap();
        assert_eq!(sent, want);
        // A key held and not let go is let go.
        let held = r#"{"inputs":[{"t":"hold","vk":162,"down":true}]}"#;
        assert_eq!(r.ok("POST", "/v1/input/once", held).status, 204);
        let last: Value = h
            .calls
            .lock()
            .unwrap()
            .iter()
            .rfind(|(op, _)| op == "input")
            .unwrap()
            .1
            .clone();
        assert_eq!(last[1], json!({"t": "hold", "vk": 162, "down": false}));
        assert_eq!(
            r.ok(
                "POST",
                "/v1/input/once",
                r#"{"inputs":[{"t":"key","mods":16,"vk":65}]}"#
            )
            .status,
            400
        );
        *h.input_taken.lock().unwrap() = Some(false);
        assert_eq!(r.ok("POST", "/v1/input/once", once).status, 409);
    }

    #[test]
    fn color_profiles_are_paired_and_validated() {
        let r = rig();
        let path = "/v1/display/color";
        assert_eq!(r.send("GET", path, None, "").status, 401);
        assert_eq!(r.ok("GET", path, "").status, 503);
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        let result: Value = serde_json::from_slice(&r.ok("GET", path, "").body).unwrap();
        assert_eq!(result["gsync"], "fullscreen");
        assert_eq!(r.ok("PUT", path, "{}").status, 400);
        assert_eq!(
            r.ok(
                "PUT",
                path,
                include_str!("../../protocol/fixtures/display-color-change.json")
            )
            .status,
            200
        );
        assert_eq!(
            h.calls.lock().unwrap()[1].1["profile"],
            "sRGB Color Space Profile.icm"
        );
    }

    #[test]
    fn display_modes_need_a_paired_phone_and_a_helper() {
        let r = rig();
        let path = "/v1/display/modes";
        assert_eq!(r.send("GET", path, None, "").status, 401);
        assert_eq!(r.ok("GET", path, "").status, 503);
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        assert_eq!(r.ok("POST", path, "null").status, 400);
        let got: Value = serde_json::from_slice(&r.ok("GET", path, "").body).unwrap();
        assert_eq!(got["resolutions"][0], json!([2560, 1440]));
        for body in [
            include_str!("../../protocol/fixtures/display-modes-change.json"),
            include_str!("../../protocol/fixtures/display-modes-confirm.json"),
        ] {
            assert_eq!(r.ok("POST", path, body).status, 200);
            assert_eq!(
                h.calls.lock().unwrap().last().unwrap().1,
                serde_json::from_str::<Value>(body).unwrap()
            );
        }
    }

    #[test]
    fn keyboard_comes_from_the_helper() {
        let r = rig();
        assert_eq!(r.ok("GET", "/v1/keyboard", "").status, 503);
        let layout = include_str!("../../protocol/fixtures/keyboard-layout.json");
        assert_eq!(r.ok("PUT", "/v1/keyboard/layout", layout).status, 503);
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        let res = r.ok("GET", "/v1/keyboard", "");
        assert_eq!(res.status, 200);
        let got: KeyboardState = serde_json::from_slice(&res.body).unwrap();
        let want: KeyboardState =
            serde_json::from_str(include_str!("../../protocol/fixtures/keyboard.json")).unwrap();
        assert_eq!(got, want);
        assert_eq!(r.ok("PUT", "/v1/keyboard/layout", layout).status, 204);
        assert_eq!(
            r.ok("PUT", "/v1/keyboard/layout", r#"{"id":"nope"}"#)
                .status,
            404
        );
        let calls = h.calls.lock().unwrap();
        let last_layout = calls
            .iter()
            .find(|(op, _)| op == "keyboard.layout")
            .unwrap();
        assert_eq!(last_layout.1["id"], "fffffffff0c00422");
    }

    #[test]
    fn sign_out_and_switch_need_someone_signed_in() {
        let r = rig();
        for a in ["signout", "switchuser"] {
            let body = format!(r#"{{"action":"{a}"}}"#);
            assert_eq!(r.ok("POST", "/v1/power", &body).status, 503);
        }
        r.agent.set_helper(Some(Arc::new(FakeHelper::default())));
        for a in ["signout", "switchuser", "firmware"] {
            let body = format!(r#"{{"action":"{a}"}}"#);
            assert_eq!(r.ok("POST", "/v1/power", &body).status, 204);
        }
        let start = std::time::Instant::now();
        while r.calls.lock().unwrap().len() < 3 && start.elapsed() < Duration::from_secs(5) {
            std::thread::sleep(Duration::from_millis(10));
        }
        let mut calls = r.calls.lock().unwrap().clone();
        calls.sort();
        assert_eq!(calls, ["firmware", "session SignOut", "session Switch"]);
    }

    #[test]
    fn state_shows_what_the_helper_sent() {
        let r = rig();
        let s: State = serde_json::from_slice(&r.ok("GET", "/v1/state", "").body).unwrap();
        assert!(!s.pc.signed_in);
        assert_eq!(s.sound, None);
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h));
        let fixture: State =
            serde_json::from_str(include_str!("../../protocol/fixtures/state.json")).unwrap();
        let v0 = r.agent.version();
        r.agent.on_helper_event("sound", json!(fixture.sound));
        r.agent.on_helper_event("media", json!(fixture.media));
        r.agent.on_helper_event("display", json!(fixture.display));
        assert_eq!(r.agent.wait_change(v0, Duration::ZERO), Some(v0 + 3));
        let s = r.agent.state();
        assert!(s.pc.signed_in);
        assert_eq!(s.sound, fixture.sound);
        assert_eq!(s.media, fixture.media);
        assert_eq!(s.display, fixture.display);
        r.agent.set_helper(None);
        let s = r.agent.state();
        assert_eq!(
            (s.pc.signed_in, s.sound, s.media, s.display),
            (false, None, None, None)
        );
    }

    #[test]
    fn helper_controls_need_someone_signed_in() {
        let r = rig();
        let resp = r.ok("PUT", "/v1/sound/volume", r#"{"volume":30}"#);
        assert_eq!(resp.status, 503);
        let body: Value = serde_json::from_slice(&resp.body).unwrap();
        let fixture: Value =
            serde_json::from_str(include_str!("../../protocol/fixtures/error.json")).unwrap();
        assert_eq!(body, fixture);
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        assert_eq!(
            r.ok("PUT", "/v1/sound/volume", r#"{"volume":30}"#).status,
            204
        );
        assert_eq!(
            r.ok("PUT", "/v1/sound/volume", r#"{"volume":101}"#).status,
            400
        );
        assert_eq!(
            r.ok("PUT", "/v1/sound/mute", r#"{"muted":true}"#).status,
            204
        );
        let app = include_str!("../../protocol/fixtures/app-volume-request.json");
        assert_eq!(r.ok("PUT", "/v1/sound/app", app).status, 204);
        assert_eq!(
            r.ok("PUT", "/v1/sound/app", r#"{"id":"system","volume":101}"#)
                .status,
            400
        );
        assert_eq!(
            r.ok("PUT", "/v1/sound/app", r#"{"id":"system"}"#).status,
            400
        );
        assert_eq!(r.ok("PUT", "/v1/sound/output", r#"{"id":"x"}"#).status, 204);
        assert_eq!(
            r.ok("PUT", "/v1/sound/output", r#"{"id":"missing"}"#)
                .status,
            500
        );
        assert_eq!(
            r.ok(
                "POST",
                "/v1/media",
                include_str!("../../protocol/fixtures/media-request.json")
            )
            .status,
            204
        );
        assert_eq!(
            r.ok("POST", "/v1/media", r#"{"action":"next"}"#).status,
            204
        );
        assert_eq!(
            r.ok("POST", "/v1/media", r#"{"action":"stop"}"#).status,
            400
        );
        assert_eq!(
            r.ok("POST", "/v1/power", r#"{"action":"lock"}"#).status,
            204
        );
        let calls = h.calls.lock().unwrap();
        let ops: Vec<&str> = calls.iter().map(|(o, _)| o.as_str()).collect();
        assert_eq!(
            ops,
            [
                "sound.volume",
                "sound.mute",
                "sound.app",
                "sound.output",
                "sound.output",
                "media.command",
                "media.command",
                "lock"
            ]
        );
        assert_eq!(calls[0].1, json!({"volume": 30}));
        assert_eq!(
            calls[2].1,
            json!({"id": "c:\\program files\\google\\chrome\\application\\chrome.exe", "volume": 35, "muted": null})
        );
        assert_eq!(
            calls[5].1,
            json!({"action": "playpause", "session": "Spotify.exe"})
        );
        assert_eq!(calls[6].1, json!({"action": "next", "session": null}));
    }

    #[test]
    fn messages_speech_and_reminders() {
        let r = rig();
        let msg = include_str!("../../protocol/fixtures/message.json");
        assert_eq!(r.ok("POST", "/v1/message", msg).status, 503);
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        assert_eq!(r.ok("POST", "/v1/message", msg).status, 204);
        assert_eq!(r.ok("POST", "/v1/message", r#"{"text":"  "}"#).status, 400);
        assert_eq!(r.ok("POST", "/v1/say", msg).status, 200);
        assert_eq!(
            r.ok("POST", "/v1/say", r#"{"text":"no voice"}"#).status,
            409
        );
        {
            let notes = h.notes.lock().unwrap();
            assert_eq!(notes.last().unwrap().0, "note");
            assert_eq!(notes.last().unwrap().1["kind"], "message");
            assert_eq!(notes.last().unwrap().1["text"], "Dinner is ready");
            let calls = h.calls.lock().unwrap();
            assert_eq!(
                calls.last().unwrap(),
                &("say".to_string(), json!({"text": "no voice"}))
            );
        }
        let now = r.now.load(Ordering::SeqCst);
        let rem = |at: i64, countdown: bool| {
            json!({"text": "Food", "atUnix": at, "countdown": countdown}).to_string()
        };
        assert_eq!(
            r.ok("POST", "/v1/reminders", &rem(now - 1, false)).status,
            400
        );
        let a = r.ok("POST", "/v1/reminders", &rem(now + 600, true));
        assert_eq!(a.status, 201);
        let countdown_id = serde_json::from_slice::<Value>(&a.body).unwrap()["id"]
            .as_str()
            .unwrap()
            .to_string();
        // A countdown shows at once.
        assert_eq!(
            h.notes.lock().unwrap().last().unwrap().1["kind"],
            "countdown"
        );
        assert_eq!(
            r.ok("POST", "/v1/reminders", &rem(now + 60, false)).status,
            201
        );
        assert_eq!(r.agent.state().reminders.len(), 2);
        assert_eq!(r.agent.state().reminders[0].at_unix, now + 60);
        // Nothing due yet; the next in 60 s.
        assert_eq!(r.agent.reminders_tick(), Some(60));
        r.now.store(now + 61, Ordering::SeqCst);
        assert_eq!(r.agent.reminders_tick(), Some(539));
        assert_eq!(
            h.notes.lock().unwrap().last().unwrap().1["kind"],
            "reminder"
        );
        assert_eq!(r.agent.state().reminders.len(), 1);
        assert_eq!(
            r.ok("DELETE", &format!("/v1/reminders?id={countdown_id}"), "")
                .status,
            204
        );
        assert_eq!(h.notes.lock().unwrap().last().unwrap().0, "note.cancel");
        assert_eq!(r.ok("DELETE", "/v1/reminders?id=gone", "").status, 404);
        assert!(r.agent.state().reminders.is_empty());
        // Due while nobody is signed in: it waits for the helper.
        assert_eq!(
            r.ok("POST", "/v1/reminders", &rem(now + 120, false)).status,
            201
        );
        r.agent.set_helper(None);
        r.now.store(now + 200, Ordering::SeqCst);
        r.agent.reminders_tick();
        assert_eq!(r.agent.state().reminders.len(), 1);
        r.agent.set_helper(Some(h.clone()));
        r.agent.reminders_tick();
        assert!(r.agent.state().reminders.is_empty());
        let fixture = include_str!("../../protocol/fixtures/reminder.json");
        assert_eq!(r.ok("POST", "/v1/reminders", fixture).status, 201);
        assert_eq!(r.agent.state().reminders[0].text, "Take the food out");
    }

    #[test]
    fn mic_seek_and_night_limit() {
        let r = rig();
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        let mic = include_str!("../../protocol/fixtures/mic-request.json");
        assert_eq!(r.ok("PUT", "/v1/sound/mic", mic).status, 204);
        assert_eq!(r.ok("PUT", "/v1/sound/mic", "{}").status, 400);
        assert_eq!(
            r.ok(
                "PUT",
                "/v1/sound/mic/input",
                r#"{"id":"{0.0.1.00000000}.{e5}"}"#
            )
            .status,
            204
        );
        let seek = include_str!("../../protocol/fixtures/media-seek.json");
        assert_eq!(r.ok("POST", "/v1/media", seek).status, 204);
        assert_eq!(
            r.ok("POST", "/v1/media", r#"{"action":"seek"}"#).status,
            400
        );
        {
            let calls = h.calls.lock().unwrap();
            let ops: Vec<&str> = calls.iter().map(|(o, _)| o.as_str()).collect();
            assert_eq!(ops, ["sound.mic", "sound.mic.input", "media.command"]);
            assert_eq!(calls[0].1, json!({"volume": 55, "muted": true}));
            assert_eq!(calls[2].1, serde_json::from_str::<Value>(seek).unwrap());
        }
        // 01:00 in Kyiv: the night limit is on.
        r.now.store(1_797_724_800 - KYIV + 3600, Ordering::SeqCst);
        let fixture: State =
            serde_json::from_str(include_str!("../../protocol/fixtures/state.json")).unwrap();
        r.agent.on_helper_event("sound", json!(fixture.sound));
        let limit = include_str!("../../protocol/fixtures/night-limit.json");
        assert_eq!(
            r.ok(
                "PUT",
                "/v1/sound/night-limit",
                r#"{"from":60,"to":60,"max":20}"#
            )
            .status,
            400
        );
        assert_eq!(r.ok("PUT", "/v1/sound/night-limit", limit).status, 204);
        let state: State = serde_json::from_slice(&r.ok("GET", "/v1/state", "").body).unwrap();
        assert_eq!(
            state.night_limit,
            Some(NightLimit {
                from: 1380,
                to: 420,
                max: 20
            })
        );
        let turned = || {
            for _ in 0..50 {
                let c = h
                    .calls
                    .lock()
                    .unwrap()
                    .iter()
                    .filter(|(o, a)| o == "sound.volume" && a["volume"] == 20)
                    .count();
                if c > 0 {
                    return c;
                }
                std::thread::sleep(Duration::from_millis(20));
            }
            0
        };
        assert_eq!(turned(), 1);
        // A volume turned up again in the night comes back down.
        r.agent.on_helper_event("sound", json!(fixture.sound));
        std::thread::sleep(Duration::from_millis(100));
        assert_eq!(
            h.calls
                .lock()
                .unwrap()
                .iter()
                .filter(|(o, a)| o == "sound.volume" && a["volume"] == 20)
                .count(),
            2
        );
        // In the day it is left alone.
        r.now
            .store(1_797_724_800 - KYIV + 12 * 3600, Ordering::SeqCst);
        r.agent.on_helper_event("sound", json!(fixture.sound));
        std::thread::sleep(Duration::from_millis(100));
        assert_eq!(
            h.calls
                .lock()
                .unwrap()
                .iter()
                .filter(|(o, _)| o == "sound.volume")
                .count(),
            2
        );
        assert_eq!(r.ok("DELETE", "/v1/sound/night-limit", "").status, 204);
    }

    #[test]
    fn media_sleep_fades_then_pauses() {
        let r = rig();
        r.agent.power_delay_ms.store(0, Ordering::SeqCst);
        assert_eq!(
            r.ok(
                "PUT",
                "/v1/media/sleep",
                include_str!("../../protocol/fixtures/media-sleep.json")
            )
            .status,
            503
        );
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        let fixture: State =
            serde_json::from_str(include_str!("../../protocol/fixtures/state.json")).unwrap();
        r.agent.on_helper_event("sound", json!(fixture.sound));
        r.agent.on_helper_event("media", json!(fixture.media));
        assert_eq!(
            r.ok("PUT", "/v1/media/sleep", r#"{"minutes":0}"#).status,
            400
        );
        let now = r.now.load(Ordering::SeqCst);
        assert_eq!(
            r.ok(
                "PUT",
                "/v1/media/sleep",
                include_str!("../../protocol/fixtures/media-sleep.json")
            )
            .status,
            204
        );
        let due = now + 30 * 60;
        assert_eq!(r.agent.state().media_sleep, Some(due));
        type Calls = [(String, Value)];
        let wait_for = |pred: &dyn Fn(&Calls) -> bool| {
            for _ in 0..100 {
                if pred(&h.calls.lock().unwrap()) {
                    return true;
                }
                r.agent.timer_cv.notify_all();
                std::thread::sleep(Duration::from_millis(20));
            }
            false
        };
        // Half way through the fade: 42 is down to 21.
        r.now.store(due - 15, Ordering::SeqCst);
        assert!(wait_for(&|c| c
            .iter()
            .any(|(o, a)| o == "sound.volume" && a["volume"] == 21)));
        r.now.store(due, Ordering::SeqCst);
        assert!(wait_for(&|c| c
            .iter()
            .any(|(o, a)| o == "media.command" && a["action"] == "pause")));
        // Only the playing session is paused, and the volume goes back to where it was.
        assert!(wait_for(&|c| c
            .last()
            .is_some_and(|(o, a)| o == "sound.volume" && a["volume"] == 42)));
        let paused: Vec<Value> = h
            .calls
            .lock()
            .unwrap()
            .iter()
            .filter(|(o, _)| o == "media.command")
            .map(|(_, a)| a.clone())
            .collect();
        assert_eq!(
            paused,
            [json!({"action": "pause", "session": "Spotify.exe"})]
        );
        for _ in 0..50 {
            if r.agent.state().media_sleep.is_none() {
                break;
            }
            std::thread::sleep(Duration::from_millis(20));
        }
        assert_eq!(r.agent.state().media_sleep, None);
    }

    #[test]
    fn scheduled_light_respects_manual_override_and_midnight() {
        let r = rig();
        let path = "/v1/display/night-schedule";
        let body = include_str!("../../protocol/fixtures/night-schedule.json");
        assert_eq!(r.ok("PUT", path, body).status, 503);
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        let fixture: State =
            serde_json::from_str(include_str!("../../protocol/fixtures/state.json")).unwrap();
        let mut d = fixture.display.unwrap();
        d.night_light = Some(false);
        r.agent.on_helper_event("display", json!(d));
        let at = |hour: i64| {
            r.now
                .store(20000 * 86400 + hour * 3600 - KYIV, Ordering::SeqCst)
        };
        at(22);
        assert_eq!(r.ok("PUT", path, r#"{"from":0,"to":0}"#).status, 400);
        assert_eq!(r.ok("PUT", path, body).status, 204);
        assert_eq!(r.agent.state().night_schedule, fixture.night_schedule);
        at(23);
        r.agent.power_tick();
        at(24);
        r.agent.power_tick();
        assert_eq!(h.calls.lock().unwrap().len(), 1);
        d.night_light = Some(true);
        r.agent.on_helper_event("display", json!(d));
        at(31);
        r.agent.power_tick();
        assert_eq!(
            h.calls.lock().unwrap()[1],
            ("display.nightlight".into(), json!({"on":false}))
        );
        assert_eq!(r.ok("DELETE", path, "").status, 204);
        assert_eq!(r.agent.state().night_schedule, None);
    }

    #[test]
    fn windows_lists_require_pairing_session_and_confirmation() {
        for (name, change) in [
            (
                "startup",
                include_str!("../../protocol/fixtures/startup-action.json"),
            ),
            (
                "services",
                include_str!("../../protocol/fixtures/service-action.json"),
            ),
            (
                "tasks",
                include_str!("../../protocol/fixtures/task-action.json"),
            ),
        ] {
            let r = rig();
            let path = format!("/v1/{name}");
            assert_eq!(r.send("POST", &path, None, change).status, 401);
            assert_eq!(r.ok("GET", &path, "").status, 503);
            let h = Arc::new(FakeHelper::default());
            r.agent.set_helper(Some(h.clone()));
            let list = r.ok("GET", &path, "");
            assert_eq!(list.status, 200);
            let data: Value = serde_json::from_slice(&list.body).unwrap();
            let choice: Value = serde_json::from_str(change).unwrap();
            assert!(
                data["items"]
                    .as_array()
                    .unwrap()
                    .iter()
                    .any(|item| item["id"] == choice["id"] && item["action"] == choice["action"])
            );
            assert_eq!(
                r.ok("POST", &path, &change.replace("true", "false")).status,
                400
            );
            assert_eq!(
                r.ok("POST", &path, &change.replace("action", "name"))
                    .status,
                400
            );
            assert_eq!(r.ok("POST", &path, change).status, 204);
            let calls = h.calls.lock().unwrap();
            let (op, body) = calls.last().unwrap();
            assert_eq!(op, name);
            assert_eq!(*body, json!({"id":choice["id"],"action":choice["action"]}));
        }
    }

    #[test]
    fn repairs_only_accept_confirmed_matching_targets() {
        let r = rig();
        let path = "/v1/repairs";
        let dns = include_str!("../../protocol/fixtures/repairs-dns.json");
        let install = include_str!("../../protocol/fixtures/repairs-install.json");
        assert_eq!(r.send("POST", path, None, dns).status, 401);
        assert_eq!(r.ok("POST", path, dns).status, 503);
        let helper = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(helper.clone()));
        assert_eq!(r.ok("GET", path, "").status, 200);
        for input in [dns, install] {
            let response = r.ok("POST", path, input);
            assert_eq!(response.status, 200);
            let data: Value = serde_json::from_slice(&response.body).unwrap();
            assert_eq!(
                data["active"],
                serde_json::from_str::<Value>(input).unwrap()["action"]
            );
            assert_eq!(
                r.ok("POST", path, &input.replace("true", "false")).status,
                400
            );
        }
        for invalid in [
            dns.replace("dns", "cycle"),
            dns.replace("dns", "shell"),
            dns.replace("dns", "install"),
            install.replace("install", "audio"),
            install.replace("7b432900cedd0044", "C:\\Windows"),
            r#"{"action":"scan","confirmed":true,"drive":"D:"}"#.into(),
            r#"{"action":"audio","confirmed":true,"service":"Arbitrary"}"#.into(),
        ] {
            assert_eq!(r.ok("POST", path, &invalid).status, 400);
        }
        assert!(
            helper
                .calls
                .lock()
                .unwrap()
                .iter()
                .all(|c| c.0 == "repairs.check")
        );
    }

    #[test]
    fn devices_need_authentication_and_confirmed_changes() {
        let r = rig();
        let path = "/v1/devices";
        let change = include_str!("../../protocol/fixtures/devices-action.json");
        assert_eq!(r.send("POST", path, None, change).status, 401);
        assert_eq!(r.ok("GET", path, "").status, 503);
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        let list = r.ok("GET", path, "");
        assert_eq!(list.status, 200);
        let data: Value = serde_json::from_slice(&list.body).unwrap();
        assert_eq!(data["audio"][0]["action"], "connect");
        assert_eq!(
            r.ok("POST", path, &change.replace("true", "false")).status,
            400
        );
        assert_eq!(
            r.ok("POST", path, &change.replace("connect", "start"))
                .status,
            400
        );
        assert_eq!(
            r.ok(
                "POST",
                path,
                &change.replace("2fdd1daf0979bc31", "arbitrary")
            )
            .status,
            400
        );
        assert_eq!(
            r.ok(
                "POST",
                path,
                &change.replace("2fdd1daf0979bc31", "0000000000000000")
            )
            .status,
            409
        );
        for (section, index) in [("audio", 0), ("audio", 1), ("printers", 1), ("ups", 1)] {
            let item = &data[section][index];
            let body = json!({"id":item["id"],"action":item["action"],"confirmed":true});
            assert_eq!(r.ok("POST", path, &body.to_string()).status, 204);
            assert_eq!(
                h.calls.lock().unwrap().last().unwrap().1,
                json!({"id":item["id"],"action":item["action"]})
            );
        }
    }

    #[test]
    fn studio_actions_require_a_session_and_confirmation() {
        for (app, change) in [
            (
                "discord",
                include_str!("../../protocol/fixtures/studio-discord-action.json"),
            ),
            (
                "obs",
                include_str!("../../protocol/fixtures/studio-obs-action.json"),
            ),
            (
                "qbt",
                include_str!("../../protocol/fixtures/studio-qbt-action.json"),
            ),
        ] {
            let r = rig();
            let path = format!("/v1/studio/{app}");
            assert_eq!(r.send("POST", &path, None, change).status, 401);
            assert_eq!(r.ok("GET", &path, "").status, 503);
            let h = Arc::new(FakeHelper::default());
            r.agent.set_helper(Some(h.clone()));
            let list = r.ok("GET", &path, "");
            assert_eq!(list.status, 200);
            let data: Value = serde_json::from_slice(&list.body).unwrap();
            let choice: Value = serde_json::from_str(change).unwrap();
            assert!(
                data["items"]
                    .as_array()
                    .unwrap()
                    .iter()
                    .any(|item| item["id"] == choice["id"] && item["action"] == choice["action"])
            );
            assert_eq!(
                r.ok("POST", &path, &change.replace("true", "false")).status,
                400
            );
            assert_eq!(
                r.ok("POST", &path, &change.replace("action", "command"))
                    .status,
                400
            );
            let other = if app == "qbt" { "obs" } else { "qbt" };
            assert_eq!(
                r.ok("POST", &format!("/v1/studio/{other}"), change).status,
                400
            );
            assert_eq!(r.ok("POST", &path, change).status, 204);
            let calls = h.calls.lock().unwrap();
            let (op, body) = calls.last().unwrap();
            assert_eq!(op, app);
            assert_eq!(*body, json!({"id":choice["id"],"action":choice["action"]}));
        }
    }

    #[test]
    fn physical_monitors_need_pairing_and_a_helper() {
        let r = rig();
        let path = "/v1/monitors";
        let change = include_str!("../../protocol/fixtures/monitor-ddc-set.json");
        assert_eq!(r.send("PUT", path, None, change).status, 401);
        assert_eq!(r.ok("GET", path, "").status, 503);
        assert_eq!(r.ok("PUT", path, change).status, 503);
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        let list = r.ok("GET", path, "");
        assert_eq!(list.status, 200);
        let data: Value = serde_json::from_slice(&list.body).unwrap();
        assert_eq!(data["monitors"][0]["input"], 15);
        assert_eq!(
            r.ok("PUT", path, &change.replace("input", "raw")).status,
            400
        );
        assert_eq!(
            r.ok("PUT", path, &change.replace("ef3421ac3af45331", "gone"))
                .status,
            409
        );
        assert_eq!(r.ok("PUT", path, change).status, 204);
        assert_eq!(
            h.calls.lock().unwrap().last().unwrap().1,
            serde_json::from_str::<Value>(change).unwrap()
        );
    }

    #[test]
    fn wallpaper_accepts_paired_jpeg_bytes_only() {
        let r = rig();
        let encoded = include_str!("../../protocol/fixtures/wallpaper.b64").trim();
        let mut req = Request {
            method: "PUT".into(),
            path: "/v1/display/wallpaper".into(),
            query: String::new(),
            headers: vec![("Content-Type".into(), "image/jpeg".into())],
            body: unbase64(encoded).unwrap(),
        };
        let status = |req: &Request| match r.agent.handle(req) {
            Reply::Http(res) => res.status,
            _ => panic!("expected HTTP reply"),
        };
        assert_eq!(status(&req), 401);
        req.headers
            .push(("Authorization".into(), format!("Bearer {}", r.token)));
        assert_eq!(status(&req), 503);
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        assert_eq!(status(&req), 204);
        req.body = b"https://example.invalid/photo.jpg".to_vec();
        assert_eq!(status(&req), 400);
        req.body = br"C:\wall.jpg".to_vec();
        assert_eq!(status(&req), 400);
        assert_eq!(
            h.calls
                .lock()
                .unwrap()
                .iter()
                .filter(|(op, _)| op == "display.wallpaper")
                .map(|(_, arg)| arg.clone())
                .collect::<Vec<_>>(),
            vec![json!({"jpeg":encoded})]
        );
    }

    #[test]
    fn display_controls() {
        let r = rig();
        let switch_off = include_str!("../../protocol/fixtures/switch-request.json");
        let refresh = include_str!("../../protocol/fixtures/refresh-request.json");
        assert_eq!(r.ok("PUT", "/v1/display/screen", switch_off).status, 503);
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        // The helper has not reported a monitor yet.
        assert_eq!(r.ok("PUT", "/v1/display/refresh", refresh).status, 503);
        let fixture: State =
            serde_json::from_str(include_str!("../../protocol/fixtures/state.json")).unwrap();
        let mut d = fixture.display.unwrap();
        r.agent.on_helper_event("display", json!(d));
        assert_eq!(r.ok("PUT", "/v1/display/screen", switch_off).status, 204);
        assert_eq!(r.ok("PUT", "/v1/display/hdr", r#"{"on":true}"#).status, 204);
        assert_eq!(r.ok("PUT", "/v1/display/refresh", refresh).status, 204);
        assert_eq!(
            r.ok("PUT", "/v1/display/refresh", r#"{"hz":144}"#).status,
            409
        );
        assert_eq!(
            r.ok("PUT", "/v1/display/refresh", r#"{"hz":-1}"#).status,
            400
        );
        assert_eq!(
            r.ok("PUT", "/v1/display/nightlight", r#"{"on":false}"#)
                .status,
            204
        );
        assert_eq!(r.ok("GET", "/v1/display/hdr", "").status, 405);
        // No HDR on the monitor, night light in an unknown format: refused, not passed on.
        d.hdr = None;
        d.night_light = None;
        r.agent.on_helper_event("display", json!(d));
        let resp = r.ok("PUT", "/v1/display/nightlight", r#"{"on":true}"#);
        assert_eq!(resp.status, 409);
        assert!(String::from_utf8_lossy(&resp.body).contains("night_light_unknown"));
        assert_eq!(r.ok("PUT", "/v1/display/hdr", r#"{"on":true}"#).status, 409);
        let calls = h.calls.lock().unwrap();
        assert_eq!(
            calls
                .iter()
                .map(|(o, a)| (o.as_str(), a.clone()))
                .collect::<Vec<_>>(),
            [
                ("display.screen", json!({"on": false})),
                ("display.hdr", json!({"on": true})),
                ("display.refresh", json!({"hz": 120})),
                ("display.nightlight", json!({"on": false})),
            ]
        );
    }

    #[test]
    fn input_stream_needs_the_upgrade_and_someone_signed_in() {
        let r = rig();
        let send = |upgrade: Option<&str>| {
            let mut headers = vec![("Authorization".into(), format!("Bearer {}", r.token))];
            if let Some(u) = upgrade {
                headers.push(("Upgrade".into(), u.into()));
                headers.push(("Pc-Input-Acks".into(), "1".into()));
            }
            let req = Request {
                method: "GET".into(),
                path: "/v1/input".into(),
                query: String::new(),
                headers,
                body: vec![],
            };
            match r.agent.handle(&req) {
                Reply::Http(resp) => resp.status,
                Reply::Input { acks: true } => 101,
                Reply::Input { acks: false } => 100,
                Reply::Events | Reply::Audio { .. } => 0,
            }
        };
        assert_eq!(send(None), 426);
        assert_eq!(send(Some("pc-input")), 503);
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        assert_eq!(send(Some("PC-Input")), 101);
        use crate::input::{Ack, Button, Input};
        let click = [Input::Click {
            button: Button::Left,
        }];
        assert_eq!(r.agent.forward_input(&click), Some(Ack::Taken));
        assert_eq!(
            h.calls.lock().unwrap().last().unwrap(),
            &(
                "input".to_string(),
                json!([{"t": "click", "button": "left"}])
            )
        );
        // Pings are answered without the helper.
        let asked = h.calls.lock().unwrap().len();
        assert_eq!(r.agent.forward_input(&[Input::Ping]), Some(Ack::Taken));
        assert_eq!(h.calls.lock().unwrap().len(), asked);
        // Windows refused (the helper says so), or the helper did not answer.
        *h.input_taken.lock().unwrap() = Some(false);
        assert_eq!(r.agent.forward_input(&click), Some(Ack::Refused));
        *h.input_taken.lock().unwrap() = None;
        assert_eq!(r.agent.forward_input(&click), Some(Ack::Refused));
        r.agent.set_helper(None);
        assert_eq!(r.agent.forward_input(&[]), None);
    }

    #[test]
    fn recent_controls_do_not_include_bodies() {
        let r = rig();
        for _ in 0..103 {
            r.ok("POST", "/v1/message", r#"{"text":"hidden text"}"#);
        }
        let res = r.ok("GET", "/v1/audit", "");
        assert_eq!(res.status, 200);
        let data: Value = serde_json::from_slice(&res.body).unwrap();
        assert_eq!(data["requests"].as_array().unwrap().len(), 100);
        assert_eq!(data["requests"][0]["path"], "/v1/message");
        assert!(!data.to_string().contains("hidden text"));
    }

    #[test]
    fn storage_changes_require_confirmation() {
        let r = rig();
        r.agent.set_helper(Some(Arc::new(FakeHelper::default())));
        for (path, body) in [
            (
                "/v1/cleanup",
                include_str!("../../protocol/fixtures/cleanup-action.json"),
            ),
            (
                "/v1/backup",
                include_str!("../../protocol/fixtures/backup-action.json"),
            ),
        ] {
            assert_eq!(
                r.ok("POST", path, &body.replace("true", "false")).status,
                400
            );
            assert_eq!(r.ok("POST", path, body).status, 204);
        }
    }

    #[test]
    fn launch_buttons_are_kept_and_started() {
        let dir = std::env::temp_dir().join(format!("pc-launch-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let r = rig_in(Some(dir.clone()));
        assert_eq!(r.ok("GET", "/v1/launch/choices", "").status, 503);
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        let c = r.ok("GET", "/v1/launch/choices", "");
        assert_eq!(c.status, 200);
        let c: crate::launch::Choices = serde_json::from_slice(&c.body).unwrap();
        assert_eq!(c.games[1].target, "570");
        let url = include_str!("../../protocol/fixtures/launch-open.json");
        let folder = include_str!("../../protocol/fixtures/launch-place.json");
        for (data, status) in [
            (url, 204),
            (folder, 204),
            (&url.replace("https:", "file:"), 400),
            (&folder.replace("Downloads", "../"), 400),
            (&folder.replace("Downloads", "Game Mode"), 204),
        ] {
            assert_eq!(r.ok("POST", "/v1/launch/open", data).status, status);
        }
        assert!(r.agent.state().launch.is_empty());

        let new = include_str!("../../protocol/fixtures/launch-new.json");
        let a = r.ok("POST", "/v1/launch", new);
        assert_eq!(a.status, 201);
        let item: crate::launch::Item = serde_json::from_slice(&a.body).unwrap();
        assert_eq!(item.name, "Batman\u{2122}: Arkham Knight");
        assert_eq!(item.id.len(), 12);
        assert_eq!(r.agent.state().launch, vec![item.clone()]);
        let bad = r#"{"kind":"link","name":"x","target":"file:///C:/"}"#;
        assert_eq!(r.ok("POST", "/v1/launch", bad).status, 400);

        let run = json!({"id": item.id}).to_string();
        assert_eq!(r.ok("POST", "/v1/launch/run", &run).status, 204);
        assert_eq!(
            h.calls.lock().unwrap().last().unwrap(),
            &(
                "launch.run".into(),
                json!({"kind": "steam", "target": "208650"})
            )
        );
        let gone = include_str!("../../protocol/fixtures/launch-id.json");
        assert_eq!(r.ok("POST", "/v1/launch/run", gone).status, 404);

        // Kept on the PC: a new start reads the same list.
        let again = rig_in(Some(dir.clone()));
        assert_eq!(again.agent.state().launch, vec![item.clone()]);
        assert_eq!(r.ok("POST", "/v1/launch/remove", &run).status, 204);
        assert_eq!(r.ok("POST", "/v1/launch/remove", &run).status, 404);
        assert!(rig_in(Some(dir.clone())).agent.state().launch.is_empty());
        for i in 0..crate::launch::MAX_ITEMS {
            let n = json!({"kind": "steam", "name": format!("G{i}"), "target": "570"}).to_string();
            assert_eq!(r.ok("POST", "/v1/launch", &n).status, 201);
        }
        assert_eq!(r.ok("POST", "/v1/launch", new).status, 409);
        assert_eq!(r.ok("GET", "/v1/launch", "").status, 405);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn monitoring_runs_only_while_a_phone_listens() {
        let r = rig();
        let agent = r.agent.clone().with_monitor_every(Duration::from_millis(5));
        assert_eq!(agent.state().monitor, None);
        let w = agent.watch();
        let w2 = agent.watch();
        wait_for(|| agent.state().monitor.is_some());
        let fixture: Monitor =
            serde_json::from_str(include_str!("../../protocol/fixtures/monitor.json")).unwrap();
        assert_eq!(
            agent.state().monitor.unwrap().memory_total,
            fixture.memory_total
        );
        drop(w);
        std::thread::sleep(Duration::from_millis(30));
        assert!(agent.state().monitor.is_some());
        drop(w2);
        wait_for(|| agent.state().monitor.is_none() && !agent.lock().sampling);
        let info = r.ok("GET", "/v1/info", "");
        assert_eq!(info.status, 200);
        let info: Info = serde_json::from_slice(&info.body).unwrap();
        assert_eq!(info.gpu, "NVIDIA GeForce RTX 3070 Ti");
    }

    #[test]
    fn the_tray_sees_the_relay_the_phone_reported() {
        let r = rig();
        let seen = include_str!("../../protocol/fixtures/relay-seen.json");
        assert_eq!(r.ok("PUT", "/v1/relay", seen).status, 204);
        let s = r.agent.on_helper_request("status", &json!({})).unwrap();
        assert_eq!(s["relay"]["name"], "Mi A3");
        assert_eq!(s["phones"], json!(["Pixel"]));
        assert_eq!(s["port"], 47600);
        assert_eq!(r.ok("DELETE", "/v1/relay", "").status, 204);
        let s = r.agent.on_helper_request("status", &json!({})).unwrap();
        assert!(s["relay"].is_null());
    }

    #[test]
    fn artwork() {
        let r = rig();
        assert_eq!(
            r.ok("GET", "/v1/media/art?session=Spotify.exe", "").status,
            503
        );
        r.agent.set_helper(Some(Arc::new(FakeHelper::default())));
        let a = r.ok("GET", "/v1/media/art?session=Spotify.exe", "");
        assert_eq!(
            (a.status, a.content_type, a.body.as_slice()),
            (200, "image/png", &b"\x89PNG"[..])
        );
        assert_eq!(r.ok("GET", "/v1/media/art?session=chrome", "").status, 404);
        assert_eq!(r.ok("GET", "/v1/media/art", "").status, 400);
    }

    #[test]
    fn power_actions_run_after_the_answer() {
        let r = rig();
        for a in ["sleep", "restart", "shutdown"] {
            assert_eq!(
                r.ok("POST", "/v1/power", &format!(r#"{{"action":"{a}"}}"#))
                    .status,
                204
            );
        }
        wait_for(|| r.powered.lock().unwrap().len() == 3);
        let mut got = r.powered.lock().unwrap().clone();
        got.sort_by_key(|a| *a as u8);
        assert_eq!(
            got,
            [
                TimerAction::Sleep,
                TimerAction::Shutdown,
                TimerAction::Restart
            ]
        );
        assert_eq!(
            r.ok("POST", "/v1/power", r#"{"action":"hibernate"}"#)
                .status,
            400
        );
    }

    #[test]
    fn timer_api() {
        let r = rig();
        let now = r.now.load(Ordering::SeqCst);
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        assert_eq!(
            r.ok(
                "PUT",
                "/v1/timer",
                &format!(r#"{{"action":"sleep","dueUnix":{}}}"#, now - 1)
            )
            .status,
            400
        );
        assert_eq!(
            r.ok(
                "PUT",
                "/v1/timer",
                &format!(r#"{{"action":"sleep","dueUnix":{}}}"#, now + 600)
            )
            .status,
            204
        );
        assert_eq!(
            r.agent.state().timer,
            Some(Timer {
                action: TimerAction::Sleep,
                due_unix: now + 600
            })
        );
        assert_eq!(
            r.ok("POST", "/v1/timer/extend", r#"{"minutes":15}"#).status,
            204
        );
        assert_eq!(r.agent.state().timer.unwrap().due_unix, now + 1500);
        assert_eq!(r.ok("DELETE", "/v1/timer", "").status, 204);
        assert_eq!(r.agent.state().timer, None);
        assert_eq!(
            r.ok("POST", "/v1/timer/extend", r#"{"minutes":15}"#).status,
            409
        );
        assert!(
            h.notes
                .lock()
                .unwrap()
                .iter()
                .all(|(op, _)| op == "timer.clear")
        );
    }

    #[test]
    fn timer_thread_warns_and_fires() {
        let r = rig();
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        let now = r.now.load(Ordering::SeqCst);
        let agent = r.agent.clone();
        let t = std::thread::spawn(move || agent.run_timers());
        r.ok(
            "PUT",
            "/v1/timer",
            &format!(r#"{{"action":"shutdown","dueUnix":{}}}"#, now + 30),
        );
        wait_for(|| {
            h.notes
                .lock()
                .unwrap()
                .iter()
                .any(|(op, _)| op == "timer.warn")
        });
        r.now.store(now + 30, Ordering::SeqCst);
        r.agent.timer_cv.notify_all();
        wait_for(|| r.powered.lock().unwrap().as_slice() == [TimerAction::Shutdown]);
        assert_eq!(r.agent.state().timer, None);
        r.agent.stop();
        t.join().unwrap();
    }

    #[test]
    fn helper_cancels_and_extends_from_the_pc_window() {
        let r = rig();
        let now = r.now.load(Ordering::SeqCst);
        r.ok(
            "PUT",
            "/v1/timer",
            &format!(r#"{{"action":"restart","dueUnix":{}}}"#, now + 30),
        );
        r.agent
            .on_helper_request("timer.extend", &json!({}))
            .unwrap();
        assert_eq!(r.agent.state().timer.unwrap().due_unix, now + 30 + 900);
        r.agent
            .on_helper_request("timer.cancel", &json!({}))
            .unwrap();
        assert_eq!(r.agent.state().timer, None);
        assert!(
            r.agent
                .on_helper_request("timer.extend", &json!({}))
                .is_err()
        );
    }

    #[test]
    fn phones_are_listed_and_removed() {
        let r = rig();
        let list = r.agent.on_helper_request("phones", &json!({})).unwrap();
        let id = list[0]["id"].as_str().unwrap().to_string();
        assert_eq!(list[0]["name"], "Pixel");
        r.agent
            .on_helper_request("phones.remove", &json!({"id": id}))
            .unwrap();
        assert_eq!(r.ok("GET", "/v1/state", "").status, 401);
        assert!(
            r.agent
                .on_helper_request("phones.remove", &json!({"id": id}))
                .is_err()
        );
    }

    #[test]
    fn phone_unpairs_itself() {
        let r = rig();
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        assert_eq!(r.ok("DELETE", "/v1/pair", "").status, 204);
        assert!(
            h.notes
                .lock()
                .unwrap()
                .iter()
                .any(|(op, _)| op == "games.stop")
        );
        assert_eq!(r.ok("GET", "/v1/state", "").status, 401);
    }

    #[test]
    fn phones_and_timer_survive_a_restart() {
        let dir = std::env::temp_dir().join(format!("pc-agent-test-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let r = rig_in(Some(dir.clone()));
        let now = r.now.load(Ordering::SeqCst);
        r.ok(
            "PUT",
            "/v1/timer",
            &format!(r#"{{"action":"sleep","dueUnix":{}}}"#, now + 600),
        );
        let again = Agent::new(
            Box::new(FakeSystem {
                now: r.now.clone(),
                powered: r.powered.clone(),
                calls: r.calls.clone(),
            }),
            Some(dir.clone()),
            "ab".repeat(32),
        );
        let req = Request {
            method: "GET".into(),
            path: "/v1/state".into(),
            query: String::new(),
            headers: vec![("Authorization".into(), format!("Bearer {}", r.token))],
            body: vec![],
        };
        let Reply::Http(resp) = again.handle(&req) else {
            panic!()
        };
        assert_eq!(resp.status, 200);
        assert_eq!(again.state().timer.unwrap().due_unix, now + 600);
        let phones = std::fs::read_to_string(dir.join("phones.json")).unwrap();
        assert!(!phones.contains(&r.token));
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn stores_the_password_and_signs_in_through_the_tile() {
        let r = rig();
        let state =
            || -> State { serde_json::from_slice(&r.ok("GET", "/v1/state", "").body).unwrap() };
        assert_eq!(state().logon, LogonState::default());
        let go = include_str!("../../protocol/fixtures/logon-go.json");
        assert_eq!(
            r.ok("POST", "/v1/logon/go", go).status,
            409,
            "no password yet"
        );
        assert_eq!(
            r.ok("PUT", "/v1/logon", r#"{"password":"nope"}"#).status,
            403
        );
        assert_eq!(
            r.ok("PUT", "/v1/logon", r#"{"password":"no account"}"#)
                .status,
            409
        );
        assert_eq!(r.ok("PUT", "/v1/logon", r#"{"password":""}"#).status, 400);
        let stored = include_str!("../../protocol/fixtures/logon-password.json");
        assert_eq!(r.ok("PUT", "/v1/logon", stored).status, 204);
        assert_eq!(state().logon.account.as_deref(), Some("dkurocl"));
        assert_eq!(r.send("PUT", "/v1/logon", None, stored).status, 401);

        let no_screen = r.ok("POST", "/v1/logon/go", go);
        assert_eq!(
            (no_screen.status, error_code(&no_screen)),
            (409, "no_screen".into())
        );

        // A tile on the lock screen takes the go and Windows answers; then a wrong password.
        let (id, rx) = r.agent.logon_shown(LogonScreen::Locked);
        assert_eq!(state().logon.screen, Some(LogonScreen::Locked));
        let a = r.agent.clone();
        let tile = std::thread::spawn(move || {
            rx.recv().unwrap();
            a.logon_answer(id, 0);
            rx.recv().unwrap();
            a.logon_answer(id, pc_logon::wire::STATUS_LOGON_FAILURE);
        });
        assert_eq!(
            r.ok("POST", "/v1/logon/go", r#"{"lock":false}"#).status,
            204
        );
        let wrong = r.ok("POST", "/v1/logon/go", "{}");
        assert_eq!(
            (wrong.status, error_code(&wrong)),
            (403, "wrong_password".into())
        );
        tile.join().unwrap();
        r.agent.logon_gone(id);
        assert_eq!(state().logon.screen, None);

        assert_eq!(r.ok("DELETE", "/v1/logon", "").status, 204);
        assert_eq!(state().logon.account, None);
    }

    fn error_code(r: &Response) -> String {
        serde_json::from_slice::<Value>(&r.body).unwrap()["error"]
            .as_str()
            .unwrap()
            .to_string()
    }

    #[test]
    fn a_sign_in_with_lock_locks_the_new_session() {
        let r = rig();
        let stored = include_str!("../../protocol/fixtures/logon-password.json");
        assert_eq!(r.ok("PUT", "/v1/logon", stored).status, 204);
        let (id, rx) = r.agent.logon_shown(LogonScreen::SignIn);
        let a = r.agent.clone();
        let tile = std::thread::spawn(move || {
            rx.recv().unwrap();
            a.logon_answer(id, 0);
        });
        let go = include_str!("../../protocol/fixtures/logon-go.json");
        assert_eq!(r.ok("POST", "/v1/logon/go", go).status, 204);
        tile.join().unwrap();
        let h = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h.clone()));
        let locked = || h.calls.lock().unwrap().iter().any(|(op, _)| op == "lock");
        let start = std::time::Instant::now();
        while !locked() && start.elapsed() < Duration::from_secs(5) {
            std::thread::sleep(Duration::from_millis(50));
        }
        assert!(locked());
        // The next session is left alone.
        r.agent.set_helper(None);
        let h2 = Arc::new(FakeHelper::default());
        r.agent.set_helper(Some(h2.clone()));
        std::thread::sleep(Duration::from_millis(1800));
        assert!(h2.calls.lock().unwrap().is_empty());
    }

    #[test]
    fn signs_in_by_itself_after_the_phones_restart_when_asked() {
        let dir = std::env::temp_dir().join(format!("pc-logon-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let r = rig_in(Some(dir.clone()));
        assert_eq!(r.ok("PUT", "/v1/logon/auto", r#"{"on":true}"#).status, 204);
        assert!(r.agent.state().logon.after_restart);
        assert_eq!(
            r.ok("POST", "/v1/power", r#"{"action":"restart"}"#).status,
            204
        );
        wait_for(|| r.powered.lock().unwrap().contains(&TimerAction::Restart));
        assert!(dir.join(crate::logon::RESTART_MARK).exists());
        r.agent.stop();

        // The agent that starts after the restart.
        let r = rig_in(Some(dir.clone()));
        assert!(!dir.join(crate::logon::RESTART_MARK).exists());
        let stored = include_str!("../../protocol/fixtures/logon-password.json");
        assert_eq!(r.ok("PUT", "/v1/logon", stored).status, 204);
        let (_, rx) = r.agent.logon_shown(LogonScreen::SignIn);
        assert!(rx.try_recv().is_ok(), "went by itself");
        r.agent.stop();

        // A start nobody asked for signs in by nothing.
        let r = rig_in(Some(dir.clone()));
        assert_eq!(r.ok("PUT", "/v1/logon", stored).status, 204);
        let (_, rx) = r.agent.logon_shown(LogonScreen::SignIn);
        assert!(rx.try_recv().is_err());
        r.agent.stop();
        std::fs::remove_dir_all(dir).unwrap();
    }
}
