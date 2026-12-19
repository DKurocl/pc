//! The one power timer (SPEC.md 1.2). Pure logic on explicit times, so it is tested without waiting.

use crate::proto::{Timer, TimerAction};

/// How long before the action the PC shows its window.
pub const WARN_BEFORE: i64 = 60;
/// A timer found this late (the PC was off or asleep at its time) is dropped, not run.
pub const LATE_GRACE: i64 = 60;
/// The furthest ahead a timer can be set.
pub const MAX_AHEAD: i64 = 7 * 24 * 3600;
pub const EXTEND_MINUTES: u32 = 15;

#[derive(Debug, PartialEq, Eq)]
pub enum Tick {
    /// Nothing to do; wake again after this many seconds (or when the timer changes).
    Wait(i64),
    /// Show the window on the PC, once.
    Warn(Timer),
    /// Run the action now; the timer is already cleared.
    Fire(TimerAction),
    /// The timer was missed while the PC slept or was off; it is cleared.
    Dropped(Timer),
    Idle,
}

#[derive(Debug, Default)]
pub struct Timers {
    pub current: Option<Timer>,
    warned: bool,
}

impl Timers {
    pub fn restore(current: Option<Timer>) -> Timers {
        Timers {
            current,
            warned: false,
        }
    }

    pub fn set(&mut self, timer: Timer, now: i64) -> Result<(), &'static str> {
        if timer.due_unix <= now {
            return Err("The time has passed");
        }
        if timer.due_unix > now + MAX_AHEAD {
            return Err("A timer can be at most 7 days ahead");
        }
        self.current = Some(timer);
        self.warned = false;
        Ok(())
    }

    pub fn cancel(&mut self) -> bool {
        self.warned = false;
        self.current.take().is_some()
    }

    pub fn extend(&mut self, minutes: u32, now: i64) -> Result<(), &'static str> {
        if !(1..=24 * 60).contains(&minutes) {
            return Err("Extend by 1 minute to 24 hours");
        }
        let t = self.current.as_mut().ok_or("No timer is set")?;
        t.due_unix = t.due_unix.max(now) + minutes as i64 * 60;
        self.warned = false;
        Ok(())
    }

    /// Whether the PC's window is showing for the current timer.
    pub fn warned(&self) -> bool {
        self.warned
    }

    pub fn tick(&mut self, now: i64) -> Tick {
        let Some(t) = self.current.clone() else {
            return Tick::Idle;
        };
        if now >= t.due_unix + LATE_GRACE {
            self.cancel();
            return Tick::Dropped(t);
        }
        if now >= t.due_unix {
            self.cancel();
            return Tick::Fire(t.action);
        }
        if now >= t.due_unix - WARN_BEFORE {
            if !self.warned {
                self.warned = true;
                return Tick::Warn(t);
            }
            return Tick::Wait(t.due_unix - now);
        }
        Tick::Wait(t.due_unix - WARN_BEFORE - now)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn timer(due: i64) -> Timer {
        Timer {
            action: TimerAction::Shutdown,
            due_unix: due,
        }
    }

    #[test]
    fn warns_once_then_fires() {
        let mut t = Timers::default();
        assert_eq!(t.tick(0), Tick::Idle);
        t.set(timer(1000), 0).unwrap();
        assert_eq!(t.tick(0), Tick::Wait(940));
        assert_eq!(t.tick(940), Tick::Warn(timer(1000)));
        assert!(t.warned());
        assert_eq!(t.tick(941), Tick::Wait(59));
        assert_eq!(t.tick(1000), Tick::Fire(TimerAction::Shutdown));
        assert_eq!(t.current, None);
        assert_eq!(t.tick(1001), Tick::Idle);
    }

    #[test]
    fn short_timer_warns_at_once() {
        let mut t = Timers::default();
        t.set(timer(30), 0).unwrap();
        assert_eq!(t.tick(0), Tick::Warn(timer(30)));
    }

    #[test]
    fn cancel_and_extend() {
        let mut t = Timers::default();
        assert!(!t.cancel());
        assert_eq!(t.extend(15, 0), Err("No timer is set"));
        t.set(timer(100), 0).unwrap();
        assert_eq!(t.tick(50), Tick::Warn(timer(100)));
        t.extend(EXTEND_MINUTES, 50).unwrap();
        assert_eq!(t.current, Some(timer(1000)));
        assert!(!t.warned());
        assert_eq!(t.tick(50), Tick::Wait(890));
        assert_eq!(t.extend(0, 50), Err("Extend by 1 minute to 24 hours"));
        assert!(t.cancel());
        assert_eq!(t.tick(2000), Tick::Idle);
    }

    #[test]
    fn extend_a_timer_that_is_due_counts_from_now() {
        let mut t = Timers::default();
        t.set(timer(100), 0).unwrap();
        t.extend(1, 110).unwrap();
        assert_eq!(t.current, Some(timer(170)));
    }

    #[test]
    fn late_timer_after_sleep_is_dropped() {
        let mut t = Timers::default();
        t.set(timer(100), 0).unwrap();
        assert_eq!(
            t.tick(100 + LATE_GRACE - 1),
            Tick::Fire(TimerAction::Shutdown)
        );
        t.set(timer(200), 150).unwrap();
        assert_eq!(t.tick(200 + LATE_GRACE), Tick::Dropped(timer(200)));
        assert_eq!(t.current, None);
    }

    #[test]
    fn restored_after_a_service_restart() {
        let mut t = Timers::restore(Some(timer(500)));
        assert_eq!(t.tick(450), Tick::Warn(timer(500)));
        let mut late = Timers::restore(Some(timer(500)));
        assert_eq!(late.tick(10_000), Tick::Dropped(timer(500)));
    }

    #[test]
    fn refuses_past_and_far_times() {
        let mut t = Timers::default();
        assert!(t.set(timer(10), 10).is_err());
        assert!(t.set(timer(MAX_AHEAD + 11), 10).is_err());
        assert!(t.set(timer(MAX_AHEAD + 10), 10).is_ok());
    }
}
