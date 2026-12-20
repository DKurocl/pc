//! Messages, reminders and countdowns on the PC's screen, and the voice that reads text aloud (M13b): the rules,
//! apart from Windows, so they can be tested.

use crate::proto::Reminder;

/// The longest text the phone may send to show or say.
pub const MAX_TEXT: usize = 300;
/// The most reminders and countdowns kept at once.
pub const MAX_REMINDERS: usize = 20;
/// The furthest ahead a reminder may be set (seconds).
pub const MAX_AHEAD: i64 = 7 * 86_400;
/// A reminder missed by more than this while nobody was signed in is dropped (seconds).
pub const STALE: i64 = 12 * 3600;

/// Whether a reminder from the phone makes sense at `now`.
pub fn check(text: &str, at_unix: i64, now: i64, kept: usize) -> Result<(), &'static str> {
    if text.trim().is_empty() || text.chars().count() > MAX_TEXT {
        return Err("The text is 1 to 300 characters");
    }
    if at_unix <= now || at_unix > now + MAX_AHEAD {
        return Err("The time is in the next 7 days");
    }
    if kept >= MAX_REMINDERS {
        return Err("There are already 20 reminders; remove one first");
    }
    Ok(())
}

/// Splits `list` at `now` into those due (to show, oldest first) and those still waiting; due ones missed by
/// more than [`STALE`] are dropped rather than shown.
pub fn due(list: Vec<Reminder>, now: i64) -> (Vec<Reminder>, Vec<Reminder>) {
    let (mut due, left): (Vec<_>, Vec<_>) = list.into_iter().partition(|r| r.at_unix <= now);
    due.retain(|r| now - r.at_unix <= STALE);
    due.sort_by_key(|r| r.at_unix);
    (due, left)
}

/// Seconds until the next reminder, or `None`.
pub fn next_wait(list: &[Reminder], now: i64) -> Option<i64> {
    list.iter().map(|r| (r.at_unix - now).max(0)).min()
}

/// The language a text wants a voice for: Ukrainian for its own letters, Russian or Ukrainian for other Cyrillic,
/// English otherwise (the first two letters of a BCP 47 tag).
pub fn wanted(text: &str) -> &'static [&'static str] {
    if text.chars().any(|c| "іїєґІЇЄҐ".contains(c)) {
        &["uk"]
    } else if text.chars().any(|c| ('\u{0400}'..='\u{04ff}').contains(&c)) {
        &["uk", "ru"]
    } else {
        &["en"]
    }
}

/// Which of the PC's voices (`(name, language tag)`) reads `text`, or why none can.
pub fn pick(voices: &[(String, String)], text: &str) -> Result<usize, String> {
    let want = wanted(text);
    for w in want {
        if let Some(i) = voices
            .iter()
            .position(|(_, lang)| lang.to_lowercase().starts_with(w))
        {
            return Ok(i);
        }
    }
    if want == ["en"] && !voices.is_empty() {
        return Ok(0);
    }
    let name = if want == ["uk"] {
        "Ukrainian"
    } else {
        "Ukrainian or Russian"
    };
    Err(format!(
        "The PC has no {name} voice. Add one in Windows Settings, Time and language, Speech."
    ))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn r(id: &str, at: i64) -> Reminder {
        Reminder {
            id: id.into(),
            text: id.into(),
            at_unix: at,
            countdown: false,
        }
    }

    #[test]
    fn reminders_come_due_in_order() {
        assert!(check("Food", 1060, 1000, 0).is_ok());
        assert!(check(" ", 1060, 1000, 0).is_err());
        assert!(check("Food", 1000, 1000, 0).is_err());
        assert!(check("Food", 1000 + MAX_AHEAD + 1, 1000, 0).is_err());
        assert!(check("Food", 1060, 1000, MAX_REMINDERS).is_err());
        assert!(check(&"x".repeat(301), 1060, 1000, 0).is_err());
        let (due_now, left) = due(
            vec![
                r("b", 900),
                r("a", 800),
                r("c", 2000),
                r("old", 1000 - STALE - 1),
            ],
            1000,
        );
        assert_eq!(
            due_now.iter().map(|r| r.id.as_str()).collect::<Vec<_>>(),
            ["a", "b"]
        );
        assert_eq!(left.len(), 1);
        assert_eq!(next_wait(&left, 1000), Some(1000));
        assert_eq!(next_wait(&[], 1000), None);
    }

    #[test]
    fn a_voice_for_the_language() {
        let en = vec![
            ("Microsoft David".to_string(), "en-US".to_string()),
            ("Microsoft Zira".to_string(), "en-US".to_string()),
        ];
        assert_eq!(pick(&en, "Dinner is ready"), Ok(0));
        assert!(
            pick(&en, "Їжа готова")
                .unwrap_err()
                .contains("no Ukrainian voice")
        );
        assert!(
            pick(&en, "Ужин готов")
                .unwrap_err()
                .contains("Ukrainian or Russian")
        );
        let mut all = en.clone();
        all.push(("Microsoft Ostap".to_string(), "uk-UA".to_string()));
        all.push(("Microsoft Pavel".to_string(), "ru-RU".to_string()));
        assert_eq!(pick(&all, "Їжа готова"), Ok(2));
        assert_eq!(pick(&all, "Ужин готов"), Ok(2));
        assert_eq!(
            pick(
                &all[..2]
                    .iter()
                    .cloned()
                    .chain([all[3].clone()])
                    .collect::<Vec<_>>(),
                "Ужин готов"
            ),
            Ok(2)
        );
        assert!(pick(&[], "Hello").is_err());
    }
}
