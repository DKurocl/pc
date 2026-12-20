//! The weekly power schedule and "when the PC goes quiet" (docs/IDEAS.md 1-3). Both end in the ordinary timer, set a
//! few minutes ahead, so the PC's warning, the phone's warning with Cancel, and Cancel itself work as for any timer.

use crate::proto::{PowerRule, Quiet, TimerAction};

/// A schedule's next time is turned into a timer this long before it.
pub const ARM_LEAD: i64 = 10 * 60;
/// A quiet PC is put to sleep (or off) this long after it went quiet: the timer's minute of warning.
pub const QUIET_TIMER: i64 = 90;
/// How long downloads and work must stay calm.
pub const CALM_FOR: i64 = 3 * 60;
/// Minutes without input the phone can ask for.
pub const IDLE_MINUTES: std::ops::RangeInclusive<u32> = 10..=240;
/// How often a watched PC is looked at.
pub const QUIET_EVERY_MS: u64 = 10_000;
/// Busy and calm, in bytes a second received and percent of processor.
pub const NET_BUSY: u64 = 1024 * 1024;
pub const NET_CALM: u64 = 256 * 1024;
pub const CPU_BUSY: u8 = 40;
pub const CPU_CALM: u8 = 15;
pub const MAX_RULES: usize = 14;

/// ISO weekday (Monday 1) of a day number counted from 1970-01-01, a Thursday.
fn weekday(day: i64) -> u8 {
    ((day + 3).rem_euclid(7) + 1) as u8
}

/// The next time a rule fires after `now`, with Windows' current UTC offset (seconds east); `None` with no rules.
pub fn next(rules: &[PowerRule], now: i64, offset: i64) -> Option<(i64, TimerAction)> {
    let local = now + offset;
    let today = local.div_euclid(86_400);
    let mut best: Option<(i64, TimerAction)> = None;
    for r in rules {
        for d in 0..=7 {
            let day = today + d;
            if !r.days.contains(&weekday(day)) {
                continue;
            }
            let at = day * 86_400 + i64::from(r.hour) * 3600 + i64::from(r.minute) * 60 - offset;
            if at > now {
                if best.is_none_or(|(b, _)| at < b) {
                    best = Some((at, r.action));
                }
                break;
            }
        }
    }
    best
}

pub fn check(rules: &[PowerRule]) -> Result<(), &'static str> {
    if rules.len() > MAX_RULES {
        return Err("Up to 14 times");
    }
    for r in rules {
        if r.hour > 23 || r.minute > 59 {
            return Err("Not a time of day");
        }
        if r.days.is_empty() || r.days.iter().any(|d| !(1..=7).contains(d)) {
            return Err("Pick days from Monday 1 to Sunday 7");
        }
    }
    Ok(())
}

pub fn check_quiet(q: &Quiet) -> Result<(), &'static str> {
    if !q.downloads && !q.work && q.idle_minutes.is_none() {
        return Err("Pick what to wait for");
    }
    if q.idle_minutes.is_some_and(|m| !IDLE_MINUTES.contains(&m)) {
        return Err("Wait 10 minutes to 4 hours without input");
    }
    Ok(())
}

/// One look at the PC while it is watched for going quiet.
#[derive(Clone, Copy, Debug)]
pub struct Reading {
    /// Bytes a second received.
    pub net_down: u64,
    pub cpu: u8,
    /// Seconds since the signed-in user last touched the mouse or keyboard; `None` when nobody is signed in.
    pub idle: Option<u64>,
}

/// A watch for going quiet and what it has seen so far.
#[derive(Clone, Debug, PartialEq)]
pub struct Watch {
    pub want: Quiet,
    /// Downloads or work were seen busy at least once, so "finished" means something.
    pub busy: bool,
    pub calm_since: Option<i64>,
}

impl Watch {
    pub fn new(want: Quiet) -> Watch {
        Watch {
            want,
            busy: false,
            calm_since: None,
        }
    }

    /// Takes one reading; true when the PC has gone quiet the way the owner asked.
    pub fn step(&mut self, r: Reading, now: i64) -> bool {
        let w = &self.want;
        if (w.downloads && r.net_down >= NET_BUSY) || (w.work && r.cpu >= CPU_BUSY) {
            self.busy = true;
        }
        let finishing = w.downloads || w.work;
        let calm = (!w.downloads || r.net_down < NET_CALM) && (!w.work || r.cpu < CPU_CALM);
        // A video left playing does not count: falling asleep in front of one is the case this is for.
        let idle = w
            .idle_minutes
            .is_none_or(|m| r.idle.is_none_or(|s| s >= u64::from(m) * 60));
        if !(calm && idle && (!finishing || self.busy)) {
            self.calm_since = None;
            return false;
        }
        if !finishing {
            return true;
        }
        let since = *self.calm_since.get_or_insert(now);
        now - since >= CALM_FOR
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rule(days: &[u8], hour: u8, minute: u8, action: TimerAction) -> PowerRule {
        PowerRule {
            days: days.to_vec(),
            hour,
            minute,
            action,
        }
    }

    /// Friday 2026-12-18 20:00 in Kyiv (UTC+2).
    const FRI_20: i64 = 1_797_616_800;
    const KYIV: i64 = 7200;

    #[test]
    fn next_time_follows_days_and_the_offset() {
        assert_eq!(weekday(0), 4);
        let weekdays = rule(&[1, 2, 3, 4, 5], 23, 30, TimerAction::Sleep);
        assert_eq!(
            next(std::slice::from_ref(&weekdays), FRI_20, KYIV),
            Some((FRI_20 + 3 * 3600 + 1800, TimerAction::Sleep))
        );
        // After Friday 23:30 the next weekday is Monday.
        let after = FRI_20 + 4 * 3600;
        assert_eq!(
            next(std::slice::from_ref(&weekdays), after, KYIV),
            Some((FRI_20 + 3 * 86_400 + 3 * 3600 + 1800, TimerAction::Sleep))
        );
        let sunday = rule(&[7], 2, 0, TimerAction::Shutdown);
        assert_eq!(
            next(&[weekdays, sunday], after, KYIV),
            Some((FRI_20 + 2 * 86_400 - 18 * 3600, TimerAction::Shutdown))
        );
        assert_eq!(next(&[], FRI_20, KYIV), None);
    }

    #[test]
    fn rules_are_checked() {
        assert!(check(&[rule(&[1], 23, 59, TimerAction::Sleep)]).is_ok());
        assert!(check(&[rule(&[], 1, 0, TimerAction::Sleep)]).is_err());
        assert!(check(&[rule(&[8], 1, 0, TimerAction::Sleep)]).is_err());
        assert!(check(&[rule(&[1], 24, 0, TimerAction::Sleep)]).is_err());
        assert!(check(&vec![rule(&[1], 1, 0, TimerAction::Sleep); 15]).is_err());
    }

    fn read(net_down: u64, cpu: u8, idle: Option<u64>) -> Reading {
        Reading {
            net_down,
            cpu,
            idle,
        }
    }

    fn quiet(downloads: bool, work: bool, idle_minutes: Option<u32>) -> Quiet {
        Quiet {
            action: TimerAction::Sleep,
            downloads,
            work,
            idle_minutes,
        }
    }

    #[test]
    fn downloads_finish_only_after_they_were_busy_and_stayed_calm() {
        let mut w = Watch::new(quiet(true, false, None));
        assert!(!w.step(read(0, 0, None), 0));
        assert!(!w.step(read(0, 0, None), CALM_FOR + 10));
        assert!(!w.step(read(5 * NET_BUSY, 0, None), 1000));
        assert!(!w.step(read(10, 90, None), 1010));
        assert!(!w.step(read(NET_CALM, 0, None), 1100));
        assert!(!w.step(read(10, 0, None), 1110));
        assert!(w.step(read(10, 0, None), 1110 + CALM_FOR));
    }

    #[test]
    fn nobody_using_it_waits_for_the_minutes_without_input() {
        let mut w = Watch::new(quiet(false, false, Some(30)));
        assert!(!w.step(read(0, 0, Some(60)), 0));
        assert!(!w.step(read(0, 90, Some(30 * 60 - 1)), 10));
        assert!(w.step(read(0, 90, Some(30 * 60)), 20));
        assert!(w.step(read(0, 0, None), 30));
    }

    #[test]
    fn a_watch_needs_something_to_wait_for() {
        assert!(check_quiet(&quiet(false, false, None)).is_err());
        assert!(check_quiet(&quiet(false, false, Some(5))).is_err());
        assert!(check_quiet(&quiet(false, false, Some(30))).is_ok());
        assert!(check_quiet(&quiet(true, false, None)).is_ok());
    }

    #[test]
    fn work_and_idle_together_need_both() {
        let mut w = Watch::new(quiet(false, true, Some(20)));
        assert!(!w.step(read(0, 80, Some(0)), 0));
        assert!(!w.step(read(0, 5, Some(0)), 10));
        assert!(!w.step(read(0, 5, Some(20 * 60)), 20));
        assert!(w.step(read(0, 5, Some(20 * 60)), 20 + CALM_FOR));
    }
}
