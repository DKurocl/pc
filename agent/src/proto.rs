//! The API between the phone and the agent (SPEC.md section 3), and between the service and the tray helper.
//! The JSON shapes are fixed by the files in `protocol/fixtures`, which the phone's tests read too.

use serde::{Deserialize, Serialize};

/// Only the named DDC/CI controls, checked again against the physical display in the helper.
#[derive(Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum MonitorControl {
    Brightness,
    Contrast,
    Input,
    Sleep,
}

#[derive(Serialize, Deserialize)]
pub struct MonitorRequest {
    pub id: String,
    pub control: MonitorControl,
    pub value: u16,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct WindowsItemAction {
    pub id: String,
    pub action: String,
    pub confirmed: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum RepairAction {
    Explorer,
    Audio,
    Dns,
    Restore,
    Scan,
    Trim,
    Cycle,
    Enable,
    CheckUpdates,
    Install,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct RepairRequest {
    pub action: RepairAction,
    pub confirmed: bool,
    #[serde(default)]
    pub id: String,
}

impl RepairRequest {
    pub fn valid(&self) -> bool {
        self.confirmed
            && match self.action {
                RepairAction::Install | RepairAction::Cycle | RepairAction::Enable => {
                    self.id.len() == 16 && self.id.bytes().all(|b| b.is_ascii_hexdigit())
                }
                _ => self.id.is_empty(),
            }
    }
}

pub const PORT: u16 = 47600;
pub const SERVICE_TYPE: &str = "_pcagent._tcp";
pub const QR_SCHEME: &str = "pcagent";
pub const QR_VERSION: u32 = 1;

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct State {
    pub pc: PcInfo,
    pub wake: WakeInfo,
    pub addresses: Addresses,
    pub timer: Option<Timer>,
    pub sound: Option<Sound>,
    pub media: Option<Media>,
    pub display: Option<Display>,
    /// The Launch buttons (SPEC.md 1.8), kept by the service.
    #[serde(default)]
    pub launch: Vec<crate::launch::Item>,
    #[serde(default)]
    pub monitor: Option<Monitor>,
    /// Signing in from the phone (SPEC.md 1.13).
    #[serde(default)]
    pub logon: LogonState,
    /// Keep awake and the power plan (M11a).
    #[serde(default)]
    pub power: PowerState,
    /// The night volume limit (M13a), kept by the service.
    #[serde(default)]
    pub night_limit: Option<NightLimit>,
    #[serde(default)]
    pub night_schedule: Option<NightSchedule>,
    /// When the media sleep timer pauses the media (Unix seconds).
    #[serde(default)]
    pub media_sleep: Option<i64>,
    /// Reminders and countdowns waiting to show on the PC's screen (M13b), soonest first.
    #[serde(default)]
    pub reminders: Vec<Reminder>,
}

/// A reminder or countdown on the PC's screen (M13b). A countdown shows at once and counts down to `at_unix`; a
/// reminder shows at `at_unix`.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Reminder {
    pub id: String,
    pub text: String,
    pub at_unix: i64,
    pub countdown: bool,
}

/// POST /v1/reminders (M13b).
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct ReminderRequest {
    pub text: String,
    pub at_unix: i64,
    #[serde(default)]
    pub countdown: bool,
}

/// POST /v1/message and POST /v1/say (M13b).
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct TextRequest {
    pub text: String,
}

/// What the tray helper shows in its note window (M13b).
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Note {
    pub id: String,
    pub kind: NoteKind,
    pub text: String,
    /// A countdown's end (Unix seconds).
    pub until: Option<i64>,
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub enum NoteKind {
    Message,
    Reminder,
    Countdown,
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct NightSchedule {
    pub from: u16,
    pub to: u16,
}

/// PUT /v1/sound/night-limit (M13a): from `from` to `to` (minutes after local midnight; the window may cross
/// midnight) the volume is kept at or below `max`.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct NightLimit {
    pub from: u16,
    pub to: u16,
    pub max: u8,
}

/// PUT /v1/media/sleep (M13a).
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct MediaSleepRequest {
    pub minutes: u32,
}

/// The default microphone (M13a), read by the tray helper.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct Mic {
    pub inputs: Vec<Output>,
    /// 0 to 100.
    pub volume: u8,
    pub muted: bool,
}

/// PUT /v1/sound/mic (M13a).
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct MicRequest {
    pub volume: Option<u8>,
    pub muted: Option<bool>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct PowerState {
    /// Kept awake from the phone until then (Unix seconds); `None` when Windows sleeps as it is set to.
    pub awake_until: Option<i64>,
    /// Windows' power plans, as Windows names them.
    pub plans: Vec<PowerPlan>,
    /// The active plan's id.
    pub plan: Option<String>,
    /// The weekly schedule (M11b), kept by the service.
    #[serde(default)]
    pub schedule: Vec<PowerRule>,
    /// Watching for the PC to go quiet, when the phone asked.
    #[serde(default)]
    pub quiet: Option<Quiet>,
}

/// GET /v1/foreground (M12b): the app in front, for its panel of shortcuts.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Foreground {
    /// The program's file name in lower case, "chrome.exe".
    pub exe: String,
    /// The name Windows shows for it, "Google Chrome".
    pub name: String,
    pub title: String,
}

/// POST /v1/input/once (M12b): a few inputs without the input stream, for a scene's keys and text.
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct InputOnce {
    pub inputs: Vec<crate::input::Input>,
}

/// GET /v1/keyboard (M12a): the lock keys and the keyboard layouts of the signed-in user, from the app in front.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct KeyboardState {
    pub caps: bool,
    pub num: bool,
    /// The layout of the app in front, as an id from `layouts`.
    pub layout: Option<String>,
    pub layouts: Vec<KeyboardLayout>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct KeyboardLayout {
    /// Windows' layout handle, in hex.
    pub id: String,
    /// "Ukrainian (Ukraine)".
    pub name: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct LayoutRequest {
    pub id: String,
}

/// GET /v1/power/history (M11c): the last week's power events, newest first, what keeps the PC awake now, and the
/// devices that may wake it.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PowerHistory {
    pub events: Vec<PowerEvent>,
    pub requests: Vec<AwakeHolder>,
    pub wake_devices: Vec<WakeDevice>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PowerEvent {
    pub at: i64,
    pub kind: PowerEventKind,
    /// What PC Agent did that caused it.
    pub by: Option<By>,
    /// For a wake: what Windows says woke it.
    pub source: Option<String>,
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum PowerEventKind {
    Boot,
    Shutdown,
    /// Windows went down without shutting down (power lost, a hang, a crash).
    Crash,
    Sleep,
    Wake,
}

/// Who asked PC Agent to sleep, shut down or restart.
#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum By {
    /// A button or a scene on the phone.
    Phone,
    /// The timer set from the phone.
    Timer,
    Schedule,
    Quiet,
}

/// One line of `powercfg /requests`: something holding the PC or its screen awake.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct AwakeHolder {
    /// display, system, awaymode or execution.
    pub kind: String,
    pub who: String,
    pub reason: Option<String>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct WakeDevice {
    pub name: String,
    pub armed: bool,
    /// The network adapter Wake from the phone uses: it cannot be turned off from the phone.
    pub network: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct WakeDeviceRequest {
    pub name: String,
    pub armed: bool,
}

/// Sleep, shut down or restart at a time on some days (ISO weekdays, Monday 1).
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct PowerRule {
    pub days: Vec<u8>,
    pub hour: u8,
    pub minute: u8,
    pub action: TimerAction,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ScheduleRequest {
    pub rules: Vec<PowerRule>,
}

/// What "quiet" means and what then: downloads finished, work finished, nobody touched the PC for some minutes
/// (each chosen one must hold).
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct Quiet {
    pub action: TimerAction,
    pub downloads: bool,
    pub work: bool,
    /// Minutes without mouse or keyboard; `None` when that does not matter.
    pub idle_minutes: Option<u32>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
pub struct PowerPlan {
    pub id: String,
    pub name: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct AwakeRequest {
    pub minutes: u32,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct PlanRequest {
    pub id: String,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct LogonState {
    /// The Windows account whose password is stored, if one is.
    pub account: Option<String>,
    /// The screen PC Agent's sign-in tile sits on now, if the PC shows one.
    pub screen: Option<LogonScreen>,
    /// Sign in by itself after a restart the phone started, then lock at once.
    pub after_restart: bool,
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub enum LogonScreen {
    SignIn,
    Locked,
}

#[derive(Deserialize, Debug)]
pub struct PasswordRequest {
    pub password: String,
}

#[derive(Deserialize, Debug)]
pub struct GoRequest {
    /// Lock right after signing in, so the session runs behind the lock screen.
    #[serde(default)]
    pub lock: bool,
}

/// Monitoring (SPEC.md 1.10): read only while a phone listens on the events stream.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct Monitor {
    /// Percent.
    pub cpu_load: u8,
    /// Bytes.
    pub memory_used: u64,
    pub memory_total: u64,
    pub gpu: Option<Gpu>,
    pub disks: Vec<Disk>,
    /// Bytes a second.
    pub net_down: u64,
    pub net_up: u64,
    /// Seconds since Windows started.
    pub uptime: u64,
    pub batteries: Vec<Battery>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub mains: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub update_restart: Option<bool>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct Gpu {
    pub name: String,
    /// Percent.
    pub load: u8,
    /// Degrees Celsius.
    pub temp: u8,
    /// Bytes.
    pub vram_used: u64,
    pub vram_total: u64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub fan: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub milliwatts: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub throttled: Option<bool>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct Disk {
    /// The drive, such as `C:`.
    pub name: String,
    pub label: String,
    /// Bytes.
    pub used: u64,
    pub total: u64,
}

/// A device's charge, as Windows' Bluetooth settings show it.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct Battery {
    pub name: String,
    /// Percent.
    pub level: u8,
}

/// The PC info page (SPEC.md 1.10).
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct Info {
    pub cpu: String,
    pub gpu: String,
    pub board: String,
    /// Bytes.
    pub memory: u64,
    pub windows: String,
    pub agent: String,
}

/// What the phone last heard from its relay (SPEC.md 1.9), shown in the tray's status.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct RelaySeen {
    pub name: String,
    pub seen_unix: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct PcInfo {
    pub name: String,
    pub version: String,
    /// Someone is signed in on the PC and the tray helper runs in their session.
    pub signed_in: bool,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct WakeInfo {
    pub ready: bool,
    /// What is not set up, in words for the phone ("Wake on Magic Packet is off").
    pub missing: Vec<String>,
    /// Ethernet MAC, 12 lower-case hex digits.
    pub mac: String,
    pub broadcast: String,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct Addresses {
    pub home: Option<String>,
    pub tailscale: Option<String>,
    pub port: u16,
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum TimerAction {
    Sleep,
    Shutdown,
    Restart,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct Timer {
    pub action: TimerAction,
    /// Seconds since 1970-01-01 UTC.
    pub due_unix: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct Sound {
    pub outputs: Vec<Output>,
    /// 0 to 100.
    pub volume: u8,
    pub muted: bool,
    /// The volume mixer's apps (SPEC.md 1.7), by name.
    #[serde(default)]
    pub apps: Vec<AppVolume>,
    /// The default microphone, when there is one (M13a).
    #[serde(default)]
    pub mic: Option<Mic>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct AppVolume {
    /// The app's program path in lower case, or `system` for Windows' own sounds.
    pub id: String,
    pub name: String,
    /// 0 to 100, relative to the output's volume.
    pub volume: u8,
    pub muted: bool,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct IdRequest {
    pub id: String,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct AppVolumeRequest {
    pub id: String,
    pub volume: Option<u8>,
    pub muted: Option<bool>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct Output {
    pub id: String,
    pub name: String,
    pub is_default: bool,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct Media {
    pub sessions: Vec<MediaSession>,
    pub current: Option<String>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct MediaSession {
    pub id: String,
    pub app: String,
    pub title: String,
    pub artist: String,
    pub playing: bool,
    pub can_play_pause: bool,
    pub can_next: bool,
    pub can_previous: bool,
    /// Changes whenever the artwork changes; `None` when the session has none.
    pub art: Option<String>,
    /// Where it was at `updated_ms` (Unix milliseconds), and how long it is, when the app tells (M13a).
    #[serde(default)]
    pub position_ms: Option<u64>,
    #[serde(default)]
    pub duration_ms: Option<u64>,
    #[serde(default)]
    pub updated_ms: Option<i64>,
    #[serde(default)]
    pub can_seek: bool,
}

/// The monitor (SPEC.md 1.5), read by the tray helper.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct Display {
    /// The monitor's own name ("Odyssey G5").
    pub monitor: String,
    pub screen_on: bool,
    /// `None` when the monitor cannot show HDR.
    pub hdr: Option<bool>,
    pub width: u32,
    pub height: u32,
    /// Hz now.
    pub refresh: u32,
    /// The rates the monitor offers at the current resolution, lowest first.
    pub rates: Vec<u32>,
    /// `None` when Windows keeps night light in a format the agent does not know: the switch is hidden.
    pub night_light: Option<bool>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct SwitchRequest {
    pub on: bool,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct RefreshRequest {
    pub hz: u32,
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum PowerAction {
    Sleep,
    Restart,
    Shutdown,
    Lock,
    /// Ends the signed-in user's session (open apps close).
    Signout,
    /// Leaves the session running and shows Windows' sign-in screen.
    Switchuser,
    /// Restarts into the UEFI settings.
    Firmware,
}

/// What [`crate::agent::System::session`] does to the signed-in user's session.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SessionAction {
    SignOut,
    Switch,
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum MediaAction {
    Playpause,
    Next,
    Previous,
    /// To `position_ms` (M13a).
    Seek,
    /// Only pauses; the media sleep timer uses it.
    Pause,
    /// Only plays; an alarm scene uses it (M13b).
    Play,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PairRequest {
    pub secret: String,
    pub name: String,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PairResponse {
    pub token: String,
    pub phone_id: String,
    pub state: State,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct PowerRequest {
    pub action: PowerAction,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ExtendRequest {
    pub minutes: u32,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct OutputRequest {
    pub id: String,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct VolumeRequest {
    pub volume: u8,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct MuteRequest {
    pub muted: bool,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct MediaRequest {
    pub action: MediaAction,
    /// The session to control; the current one when absent.
    pub session: Option<String>,
    /// For a seek.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub position_ms: Option<u64>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ErrorBody {
    /// A stable code the phone switches on.
    pub error: String,
    /// Words for the owner.
    pub message: String,
}

/// What the pairing QR code holds (SPEC.md section 3).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct QrPayload {
    pub name: String,
    pub home: Option<String>,
    pub port: u16,
    pub tailscale: Option<String>,
    pub mac: String,
    pub broadcast: String,
    pub fingerprint: String,
    pub secret: String,
}

impl QrPayload {
    pub fn to_uri(&self) -> String {
        let mut s = format!("{QR_SCHEME}:{QR_VERSION}?n={}", pct(&self.name));
        if let Some(h) = &self.home {
            s += &format!("&h={}", pct(h));
        }
        s += &format!("&p={}", self.port);
        if let Some(t) = &self.tailscale {
            s += &format!("&t={}", pct(t));
        }
        s += &format!(
            "&m={}&b={}&f={}&s={}",
            pct(&self.mac),
            pct(&self.broadcast),
            pct(&self.fingerprint),
            pct(&self.secret)
        );
        s
    }

    /// The phone parses the code; the agent uses this in its tests.
    #[cfg_attr(not(test), allow(dead_code))]
    pub fn parse(uri: &str) -> Option<QrPayload> {
        let rest = uri.strip_prefix(QR_SCHEME)?.strip_prefix(':')?;
        let (version, query) = rest.split_once('?')?;
        if version != QR_VERSION.to_string() {
            return None;
        }
        let mut q = QrPayload {
            name: String::new(),
            home: None,
            port: 0,
            tailscale: None,
            mac: String::new(),
            broadcast: String::new(),
            fingerprint: String::new(),
            secret: String::new(),
        };
        for pair in query.split('&') {
            let (k, v) = pair.split_once('=')?;
            let v = unpct(v)?;
            match k {
                "n" => q.name = v,
                "h" => q.home = Some(v),
                "p" => q.port = v.parse().ok()?,
                "t" => q.tailscale = Some(v),
                "m" => q.mac = v,
                "b" => q.broadcast = v,
                "f" => q.fingerprint = v,
                "s" => q.secret = v,
                _ => {}
            }
        }
        let ok = !q.name.is_empty()
            && q.port != 0
            && is_hex(&q.fingerprint, 64)
            && is_hex(&q.secret, 32)
            && (q.mac.is_empty() || is_hex(&q.mac, 12));
        ok.then_some(q)
    }
}

#[cfg_attr(not(test), allow(dead_code))]
fn is_hex(s: &str, len: usize) -> bool {
    s.len() == len && s.bytes().all(|b| b.is_ascii_hexdigit())
}

/// Percent-encodes everything but RFC 3986 unreserved characters.
pub fn pct(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for b in s.bytes() {
        if b.is_ascii_alphanumeric() || b"-._~".contains(&b) {
            out.push(b as char);
        } else {
            out += &format!("%{b:02X}");
        }
    }
    out
}

pub fn unpct(s: &str) -> Option<String> {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' {
            let h = s.get(i + 1..i + 3)?;
            out.push(u8::from_str_radix(h, 16).ok()?);
            i += 3;
        } else {
            out.push(b[i]);
            i += 1;
        }
    }
    String::from_utf8(out).ok()
}

pub fn hex(bytes: &[u8]) -> String {
    const D: &[u8; 16] = b"0123456789abcdef";
    let mut s = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        s.push(D[(b >> 4) as usize] as char);
        s.push(D[(b & 15) as usize] as char);
    }
    s
}

pub fn unhex(s: &str) -> Option<Vec<u8>> {
    if !s.len().is_multiple_of(2) {
        return None;
    }
    (0..s.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(s.get(i..i + 2)?, 16).ok())
        .collect()
}

pub fn base64(bytes: &[u8]) -> String {
    const A: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut s = String::with_capacity(bytes.len().div_ceil(3) * 4);
    for c in bytes.chunks(3) {
        let n = (c[0] as u32) << 16
            | (*c.get(1).unwrap_or(&0) as u32) << 8
            | *c.get(2).unwrap_or(&0) as u32;
        s.push(A[(n >> 18) as usize & 63] as char);
        s.push(A[(n >> 12) as usize & 63] as char);
        s.push(if c.len() > 1 {
            A[(n >> 6) as usize & 63] as char
        } else {
            '='
        });
        s.push(if c.len() > 2 {
            A[n as usize & 63] as char
        } else {
            '='
        });
    }
    s
}

pub fn unbase64(s: &str) -> Option<Vec<u8>> {
    fn val(c: u8) -> Option<u32> {
        Some(match c {
            b'A'..=b'Z' => c - b'A',
            b'a'..=b'z' => c - b'a' + 26,
            b'0'..=b'9' => c - b'0' + 52,
            b'+' => 62,
            b'/' => 63,
            _ => return None,
        } as u32)
    }
    let b = s.as_bytes();
    if !b.len().is_multiple_of(4) {
        return None;
    }
    let mut out = Vec::with_capacity(b.len() / 4 * 3);
    for c in b.chunks(4) {
        let pad = c.iter().rev().take_while(|&&x| x == b'=').count();
        if pad > 2 {
            return None;
        }
        let mut n = 0u32;
        for (i, &x) in c.iter().enumerate() {
            n = n << 6 | if i >= 4 - pad { 0 } else { val(x)? };
        }
        out.push((n >> 16) as u8);
        if pad < 2 {
            out.push((n >> 8) as u8);
        }
        if pad < 1 {
            out.push(n as u8);
        }
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample() -> QrPayload {
        QrPayload {
            name: "DESKTOP 7800X3D".into(),
            home: Some("192.168.31.166".into()),
            port: PORT,
            tailscale: Some("100.101.102.103".into()),
            mac: "60cf8476588f".into(),
            broadcast: "192.168.31.255".into(),
            fingerprint: "ab".repeat(32),
            secret: "0123456789abcdef0123456789abcdef".into(),
        }
    }

    #[test]
    fn qr_round_trip_matches_fixture() {
        let fixture = include_str!("../../protocol/fixtures/qr.txt").trim();
        assert_eq!(sample().to_uri(), fixture);
        assert_eq!(QrPayload::parse(fixture), Some(sample()));
    }

    #[test]
    fn qr_without_tailscale() {
        let mut q = sample();
        q.tailscale = None;
        assert_eq!(QrPayload::parse(&q.to_uri()), Some(q));
    }

    #[test]
    fn qr_refuses_bad_input() {
        let good = sample().to_uri();
        assert!(QrPayload::parse(&good.replace("pcagent:1", "pcagent:2")).is_none());
        assert!(QrPayload::parse(&good.replace("&s=0123", "&s=zz23")).is_none());
        assert!(QrPayload::parse("https://example.com").is_none());
        assert!(QrPayload::parse("pcagent:1?n=x&p=1&f=00").is_none());
    }

    #[test]
    fn hex_and_base64() {
        assert_eq!(hex(&[0, 15, 255]), "000fff");
        assert_eq!(unhex("000fff"), Some(vec![0, 15, 255]));
        assert_eq!(unhex("0g"), None);
        for (raw, enc) in [
            ("", ""),
            ("f", "Zg=="),
            ("fo", "Zm8="),
            ("foo", "Zm9v"),
            ("foobar", "Zm9vYmFy"),
        ] {
            assert_eq!(base64(raw.as_bytes()), enc);
            assert_eq!(unbase64(enc).unwrap(), raw.as_bytes());
        }
        assert_eq!(unbase64("Zg="), None);
    }

    #[test]
    fn state_matches_fixture() {
        let text = include_str!("../../protocol/fixtures/state.json");
        let state: State = serde_json::from_str(text).unwrap();
        assert_eq!(state.timer.as_ref().unwrap().action, TimerAction::Shutdown);
        assert_eq!(state.sound.as_ref().unwrap().outputs.len(), 3);
        let again: serde_json::Value = serde_json::to_value(&state).unwrap();
        let original: serde_json::Value = serde_json::from_str(text).unwrap();
        assert_eq!(again, original);
    }

    #[test]
    fn requests_match_fixtures() {
        let r: PowerRequest = serde_json::from_str(r#"{"action":"shutdown"}"#).unwrap();
        assert_eq!(r.action, PowerAction::Shutdown);
        let m: MediaRequest =
            serde_json::from_str(include_str!("../../protocol/fixtures/media-request.json"))
                .unwrap();
        assert_eq!(m.action, MediaAction::Playpause);
        let t: Timer =
            serde_json::from_str(include_str!("../../protocol/fixtures/timer-request.json"))
                .unwrap();
        assert_eq!(t.action, TimerAction::Sleep);
        let r: RefreshRequest =
            serde_json::from_str(include_str!("../../protocol/fixtures/refresh-request.json"))
                .unwrap();
        assert_eq!(r.hz, 120);
        let s: SwitchRequest =
            serde_json::from_str(include_str!("../../protocol/fixtures/switch-request.json"))
                .unwrap();
        assert!(!s.on);
    }

    #[test]
    fn display_matches_fixture() {
        let state: State =
            serde_json::from_str(include_str!("../../protocol/fixtures/state.json")).unwrap();
        let d = state.display.unwrap();
        assert_eq!(d.monitor, "Odyssey G5");
        assert_eq!((d.width, d.height, d.refresh), (2560, 1440, 165));
        assert_eq!(d.rates, [59, 60, 75, 100, 120, 165]);
        assert_eq!(
            (d.screen_on, d.hdr, d.night_light),
            (true, Some(false), Some(true))
        );
    }
}
