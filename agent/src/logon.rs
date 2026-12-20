//! Signing in and unlocking from the phone (SPEC.md 1.13): which sign-in tiles are showing, the go and its answer,
//! and what to do after a restart the phone started. Windows' side is in `win/logon.rs` and the `pc-logon` DLL.

use crate::proto::LogonScreen;
use std::collections::HashMap;
use std::sync::mpsc::{Receiver, Sender, channel};
use std::time::{Duration, Instant};

/// How long after a phone-started restart the agent signs in by itself when the sign-in screen shows.
pub const AUTO_WINDOW: Duration = Duration::from_secs(10 * 60);
/// How long after a sign-in with lock the agent waits for the user's session to lock it.
pub const LOCK_WINDOW: Duration = Duration::from_secs(3 * 60);
/// How long a go waits for Windows' answer.
pub const ANSWER_WAIT: Duration = Duration::from_secs(20);
/// Left in the data folder just before a restart the phone started.
pub const RESTART_MARK: &str = "restart-by-phone";
pub const SETTINGS: &str = "logon.json";

/// Why a password was not stored.
#[derive(Debug, PartialEq)]
pub enum VaultError {
    WrongPassword,
    NoAccount,
    Failed(String),
}

#[derive(serde::Serialize, serde::Deserialize, Default, Clone, Copy, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Settings {
    pub after_restart: bool,
}

struct Shown {
    screen: LogonScreen,
    go: Sender<()>,
}

#[derive(Default)]
pub struct Logons {
    next: u64,
    shown: Vec<(u64, Shown)>,
    answers: HashMap<u64, i32>,
    pub account: Option<String>,
    pub settings: Settings,
    /// Until when the agent signs in by itself (set after a phone-started restart).
    pub auto_until: Option<Instant>,
    /// Until when the next user session is locked as soon as its helper connects.
    pub lock_until: Option<Instant>,
}

impl Logons {
    pub fn new(account: Option<String>, settings: Settings, restarted_by_phone: bool) -> Logons {
        Logons {
            account,
            settings,
            auto_until: (restarted_by_phone && settings.after_restart)
                .then(|| Instant::now() + AUTO_WINDOW),
            ..Logons::default()
        }
    }

    /// A tile connected; returns its id and where its go arrives.
    pub fn show(&mut self, screen: LogonScreen) -> (u64, Receiver<()>) {
        self.next += 1;
        let (tx, rx) = channel();
        self.shown.push((self.next, Shown { screen, go: tx }));
        (self.next, rx)
    }

    pub fn gone(&mut self, id: u64) {
        self.shown.retain(|(i, _)| *i != id);
        self.answers.remove(&id);
    }

    /// The screen the newest tile sits on.
    pub fn screen(&self) -> Option<LogonScreen> {
        self.shown.last().map(|(_, s)| s.screen)
    }

    /// Tells the newest tile to sign in; returns its id, to wait for the answer.
    pub fn go(&mut self, lock: bool) -> Option<u64> {
        let (id, shown) = self.shown.last()?;
        self.answers.remove(id);
        shown.go.send(()).ok()?;
        if lock {
            self.lock_until = Some(Instant::now() + LOCK_WINDOW);
        }
        Some(*id)
    }

    /// A sign-in tile appeared: sign in by itself if a phone-started restart asked for it.
    pub fn auto_go(&mut self) -> Option<u64> {
        let due = self.auto_until.take_if(|t| Instant::now() < *t).is_some();
        if !due || self.account.is_none() || self.screen() != Some(LogonScreen::SignIn) {
            return None;
        }
        self.go(true)
    }

    pub fn answer(&mut self, id: u64, status: i32) {
        if self.shown.iter().any(|(i, _)| *i == id) {
            self.answers.insert(id, status);
        }
    }

    pub fn answered(&self, id: u64) -> Option<i32> {
        self.answers.get(&id).copied()
    }

    /// The helper of a new session connected: whether to lock it now.
    pub fn lock_due(&mut self) -> bool {
        self.lock_until.take_if(|t| Instant::now() < *t).is_some()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn go_reaches_the_newest_tile_and_waits_for_its_answer() {
        let mut l = Logons::new(Some("dkurocl".into()), Settings::default(), false);
        assert_eq!(l.go(false), None);
        let (a, ra) = l.show(LogonScreen::SignIn);
        let (b, rb) = l.show(LogonScreen::Locked);
        assert_eq!(l.screen(), Some(LogonScreen::Locked));
        assert_eq!(l.go(false), Some(b));
        assert!(rb.try_recv().is_ok() && ra.try_recv().is_err());
        assert_eq!(l.answered(b), None);
        l.answer(b, 0);
        assert_eq!(l.answered(b), Some(0));
        assert!(!l.lock_due());
        l.gone(b);
        l.answer(b, 0);
        assert_eq!(l.answered(b), None);
        assert_eq!(l.screen(), Some(LogonScreen::SignIn));
        assert_eq!(l.go(true), Some(a));
        assert!(l.lock_due());
        assert!(!l.lock_due(), "locks once");
        l.gone(a);
        assert_eq!(l.screen(), None);
    }

    #[test]
    fn signs_in_by_itself_only_after_a_phone_restart_with_the_setting_on() {
        let on = Settings {
            after_restart: true,
        };
        let mut l = Logons::new(Some("dkurocl".into()), on, true);
        let (id, rx) = l.show(LogonScreen::SignIn);
        assert_eq!(l.auto_go(), Some(id));
        assert!(rx.try_recv().is_ok());
        assert!(l.lock_due());
        assert_eq!(l.auto_go(), None, "once");

        let mut off = Logons::new(Some("dkurocl".into()), Settings::default(), true);
        off.show(LogonScreen::SignIn);
        assert_eq!(off.auto_go(), None);
        let mut no_restart = Logons::new(Some("dkurocl".into()), on, false);
        no_restart.show(LogonScreen::SignIn);
        assert_eq!(no_restart.auto_go(), None);
        let mut no_password = Logons::new(None, on, true);
        no_password.show(LogonScreen::SignIn);
        assert_eq!(no_password.auto_go(), None);
        let mut locked = Logons::new(Some("dkurocl".into()), on, true);
        locked.show(LogonScreen::Locked);
        assert_eq!(locked.auto_go(), None);
    }
}
