//! Launch (SPEC.md 1.8): the owner's buttons, kept on the PC, and the readers for what can go on them: Steam's
//! library files (`libraryfolders.vdf`, `appmanifest_*.acf`, Valve's KeyValues text). No Windows code here.

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

pub const MAX_ITEMS: usize = 24;

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum Kind {
    /// A Start menu shortcut, by its path.
    App,
    /// A Steam game, by its app id.
    Steam,
    /// A web address, opened in the default browser.
    Link,
    /// A fixed local folder or Windows settings page.
    Place,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct Item {
    pub id: String,
    pub kind: Kind,
    pub name: String,
    pub target: String,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct NewItem {
    pub kind: Kind,
    pub name: String,
    pub target: String,
}

/// What the picker offers: the Start menu's programs and the installed Steam games.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq, Default)]
#[serde(rename_all = "camelCase")]
pub struct Choices {
    pub apps: Vec<Choice>,
    pub games: Vec<Choice>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct Choice {
    pub name: String,
    pub target: String,
}

/// Checks a new button: a name, and a target of the right shape for its kind.
pub fn check(n: &NewItem) -> Result<(), &'static str> {
    let name = n.name.trim();
    if name.is_empty() || name.chars().count() > 64 {
        return Err("The name is 1 to 64 characters");
    }
    let t = &n.target;
    let ok = match n.kind {
        Kind::Link => {
            t.len() <= 2048
                && (t.starts_with("https://") || t.starts_with("http://"))
                && t.len() > 8
                && !t.contains(['"', '\\'])
                && t.split_once("://")
                    .is_some_and(|(_, rest)| !rest.starts_with(['/', '?', '#']))
                && !t.chars().any(|c| c.is_whitespace() || c.is_control())
        }
        Kind::Place => matches!(
            t.as_str(),
            "Desktop" | "Documents" | "Downloads" | "Music" | "Pictures" | "Videos" | "Game Mode"
        ),
        Kind::Steam => !t.is_empty() && t.len() <= 10 && t.bytes().all(|b| b.is_ascii_digit()),
        Kind::App => {
            let l = t.to_lowercase();
            t.len() <= 1024 && (l.ends_with(".lnk") || l.ends_with(".url")) && !t.contains('\0')
        }
    };
    if ok {
        Ok(())
    } else {
        Err(match n.kind {
            Kind::Place => "Choose a listed Windows folder or Game Mode",
            Kind::Link => "A link starts with https:// or http://",
            Kind::Steam => "A Steam game is its app number",
            Kind::App => "A program is a Start menu shortcut",
        })
    }
}

// ---- Valve's KeyValues text ----

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Kv {
    Text(String),
    Group(BTreeMap<String, Kv>),
}

impl Kv {
    pub fn get(&self, key: &str) -> Option<&Kv> {
        match self {
            // Valve's keys are case-insensitive.
            Kv::Group(m) => m
                .iter()
                .find(|(k, _)| k.eq_ignore_ascii_case(key))
                .map(|(_, v)| v),
            Kv::Text(_) => None,
        }
    }
    pub fn text(&self, key: &str) -> Option<&str> {
        match self.get(key)? {
            Kv::Text(s) => Some(s),
            Kv::Group(_) => None,
        }
    }
    pub fn groups(&self) -> impl Iterator<Item = (&String, &Kv)> {
        let m = match self {
            Kv::Group(m) => Some(m),
            Kv::Text(_) => None,
        };
        m.into_iter().flat_map(|m| m.iter())
    }
}

fn tokens(s: &str) -> Option<Vec<Option<String>>> {
    // `Some(text)` for a quoted string, `None` for `{`; `}` is pushed as an empty marker below.
    let mut out = vec![];
    let mut it = s.chars().peekable();
    while let Some(c) = it.next() {
        match c {
            '"' => {
                let mut t = String::new();
                loop {
                    match it.next()? {
                        '"' => break,
                        '\\' => match it.next()? {
                            'n' => t.push('\n'),
                            't' => t.push('\t'),
                            other => t.push(other),
                        },
                        ch => t.push(ch),
                    }
                }
                out.push(Some(t));
            }
            '{' => out.push(None),
            '}' => out.push(Some("\u{0}}".into())),
            '/' if it.peek() == Some(&'/') => {
                for ch in it.by_ref() {
                    if ch == '\n' {
                        break;
                    }
                }
            }
            c if c.is_whitespace() => {}
            _ => return None,
        }
    }
    Some(out)
}

/// Parses a KeyValues document into its one top-level group (`"libraryfolders" { ... }`).
pub fn parse_kv(s: &str) -> Option<(String, Kv)> {
    let t = tokens(s.trim_start_matches('\u{feff}'))?;
    let mut i = 0;
    fn group(t: &[Option<String>], i: &mut usize, depth: usize) -> Option<Kv> {
        if depth > 64 {
            return None;
        }
        let mut m = BTreeMap::new();
        loop {
            let key = t.get(*i)?.clone()?;
            *i += 1;
            if key == "\u{0}}" {
                return Some(Kv::Group(m));
            }
            match t.get(*i)? {
                None => {
                    *i += 1;
                    let g = group(t, i, depth + 1)?;
                    m.insert(key, g);
                }
                Some(v) if v != "\u{0}}" => {
                    m.insert(key, Kv::Text(v.clone()));
                    *i += 1;
                }
                Some(_) => return None,
            }
        }
    }
    let name = t.get(i)?.clone()?;
    i += 1;
    if t.get(i)?.is_some() {
        return None;
    }
    i += 1;
    let g = group(&t, &mut i, 0)?;
    (i == t.len()).then_some((name, g))
}

/// The library folders Steam knows (`steamapps\libraryfolders.vdf`).
pub fn library_paths(vdf: &str) -> Vec<String> {
    let Some((name, root)) = parse_kv(vdf) else {
        return vec![];
    };
    if !name.eq_ignore_ascii_case("libraryfolders") {
        return vec![];
    }
    root.groups()
        .filter_map(|(_, f)| f.text("path").map(str::to_string))
        .collect()
}

/// Steamworks Common Redistributables: installed with every game, not a game.
const NOT_GAMES: &[&str] = &["228980"];

/// A game from an `appmanifest_<id>.acf`: its id and name, when it is fully installed.
pub fn game(acf: &str) -> Option<Choice> {
    let (name, app) = parse_kv(acf)?;
    if !name.eq_ignore_ascii_case("AppState") {
        return None;
    }
    let id = app.text("appid")?;
    let title = app.text("name")?;
    // StateFlags 4: fully installed.
    let flags: u32 = app.text("StateFlags")?.parse().ok()?;
    (flags & 4 != 0 && !NOT_GAMES.contains(&id) && id.bytes().all(|b| b.is_ascii_digit())).then(
        || Choice {
            name: title.to_string(),
            target: id.to_string(),
        },
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_the_recorded_library() {
        let paths = library_paths(include_str!(
            "../../protocol/fixtures/steam-libraryfolders.vdf"
        ));
        assert_eq!(paths, [r"D:\Steam", r"D:\SteamLibrary", r"E:\SteamLibrary"]);
        assert_eq!(
            game(include_str!(
                "../../protocol/fixtures/steam-appmanifest.acf"
            )),
            Some(Choice {
                name: "Batman\u{2122}: Arkham Knight".into(),
                target: "208650".into()
            })
        );
    }

    #[test]
    fn skips_what_is_not_a_game() {
        let acf = include_str!("../../protocol/fixtures/steam-appmanifest.acf");
        assert_eq!(game(&acf.replace("\"208650\"", "\"228980\"")), None);
        assert_eq!(
            game(&acf.replace("\"StateFlags\"\t\t\"4\"", "\"StateFlags\"\t\t\"1026\"")),
            None
        );
        assert_eq!(game("\"AppState\" {"), None);
        assert_eq!(library_paths("nonsense"), Vec::<String>::new());
    }

    #[test]
    fn keyvalues_details() {
        let (name, kv) = parse_kv(
            "// note\n\"A\"\n{\n \"Key\" \"x \\\"y\\\" \\\\z\"\n \"G\" { \"n\" \"1\" }\n}\n",
        )
        .unwrap();
        assert_eq!(name, "A");
        assert_eq!(kv.text("key"), Some("x \"y\" \\z"));
        assert_eq!(kv.get("g").unwrap().text("N"), Some("1"));
        assert!(parse_kv("\"A\" { \"k\" }").is_none());
        assert!(parse_kv("\"A\" { } }").is_none());
    }

    #[test]
    fn checks_new_buttons() {
        let n = |kind, name: &str, target: &str| NewItem {
            kind,
            name: name.into(),
            target: target.into(),
        };
        assert!(check(&n(Kind::Link, "YouTube", "https://www.youtube.com/")).is_ok());
        assert!(check(&n(Kind::Link, "Bad", "file:///C:/Windows")).is_err());
        assert!(check(&n(Kind::Link, "Bad", "https://a b")).is_err());
        assert!(check(&n(Kind::Steam, "Dota 2", "570")).is_ok());
        assert!(check(&n(Kind::Steam, "Bad", "570; calc")).is_err());
        assert!(
            check(&n(
                Kind::App,
                "Discord",
                r"C:\Users\owner\AppData\Roaming\Microsoft\Windows\Start Menu\Programs\Discord Inc\Discord.lnk"
            ))
            .is_ok()
        );
        assert!(check(&n(Kind::App, "Bad", r"C:\Windows\System32\cmd.exe")).is_err());
        assert!(check(&n(Kind::App, " ", "x.lnk")).is_err());
    }
}
