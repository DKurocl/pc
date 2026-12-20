//! The night volume limit and the media sleep timer (M13a): the rules, apart from Windows, so they can be tested.

use crate::proto::NightLimit;

/// The media sleep timer turns the volume down over its last this many seconds before it pauses.
pub const FADE: i64 = 30;
/// The longest media sleep timer, in minutes.
pub const MAX_SLEEP_MINUTES: u32 = 240;

/// Whether `limit` is in force at `now` (Unix seconds) with the PC's `offset` from UTC in seconds.
pub fn active(limit: &NightLimit, now: i64, offset: i64) -> bool {
    within(limit.from, limit.to, now, offset)
}

/// Local daily interval shared by night light and the volume limit.
pub fn within(from: u16, to: u16, now: i64, offset: i64) -> bool {
    let minute = ((now + offset).rem_euclid(86_400) / 60) as u16;
    if from <= to {
        (from..to).contains(&minute)
    } else {
        minute >= from || minute < to
    }
}

/// The volume to set when `volume` is above the limit in force, or `None`.
pub fn clamp(limit: Option<&NightLimit>, volume: u8, now: i64, offset: i64) -> Option<u8> {
    let l = limit?;
    (active(l, now, offset) && volume > l.max).then_some(l.max)
}

/// Whether a limit from the phone makes sense.
pub fn valid(limit: &NightLimit) -> bool {
    limit.from < 1440 && limit.to < 1440 && limit.from != limit.to && limit.max <= 100
}

/// The volume `left` seconds before the media pauses, fading from `start` to nothing over [`FADE`].
pub fn faded(start: u8, left: i64) -> u8 {
    if left >= FADE {
        return start;
    }
    (start as i64 * left.max(0) / FADE) as u8
}

#[cfg(test)]
mod tests {
    use super::*;

    const NIGHT: NightLimit = NightLimit {
        from: 23 * 60,
        to: 7 * 60,
        max: 20,
    };

    #[test]
    fn a_night_window_crosses_midnight() {
        // 2026-12-20 00:00 UTC is 1_797_724_800; the PC is at UTC+2.
        let midnight_utc = 1_797_724_800;
        let at = |h: i64, m: i64| midnight_utc + h * 3600 + m * 60 - 7200;
        assert!(active(&NIGHT, at(23, 0), 7200));
        assert!(active(&NIGHT, at(3, 30), 7200));
        assert!(!active(&NIGHT, at(7, 0), 7200));
        assert!(!active(&NIGHT, at(22, 59), 7200));
        let day = NightLimit {
            from: 13 * 60,
            to: 14 * 60,
            max: 10,
        };
        assert!(active(&day, at(13, 30), 7200));
        assert!(!active(&day, at(14, 0), 7200));
        assert_eq!(clamp(Some(&NIGHT), 42, at(1, 0), 7200), Some(20));
        assert_eq!(clamp(Some(&NIGHT), 15, at(1, 0), 7200), None);
        assert_eq!(clamp(Some(&NIGHT), 42, at(12, 0), 7200), None);
        assert_eq!(clamp(None, 42, at(1, 0), 7200), None);
    }

    #[test]
    fn limits_and_fades() {
        assert!(valid(&NIGHT));
        assert!(!valid(&NightLimit {
            from: 60,
            to: 60,
            max: 10
        }));
        assert!(!valid(&NightLimit {
            from: 1440,
            to: 60,
            max: 10
        }));
        assert!(!valid(&NightLimit {
            from: 0,
            to: 60,
            max: 101
        }));
        assert_eq!(faded(60, 100), 60);
        assert_eq!(faded(60, 30), 60);
        assert_eq!(faded(60, 15), 30);
        assert_eq!(faded(60, 0), 0);
        assert_eq!(faded(60, -5), 0);
    }
}
