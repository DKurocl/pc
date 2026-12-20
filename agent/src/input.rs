//! Mouse and keyboard from the phone (SPEC.md 1.6): small binary frames on one kept-open TLS stream
//! (`GET /v1/input` with `Upgrade: pc-input`), forwarded to the tray helper, which calls SendInput.
//!
//! Each frame is a type byte, then fixed big-endian fields (`protocol/fixtures/input-frames.hex`):
//!
//! ```text
//! 00                    ping, keeps the stream open while nothing moves
//! 01 dx:i16 dy:i16      move the pointer by pixels
//! 02 button:u8 down:u8  press (1) or release (0) a button: 1 left, 2 right, 3 middle
//! 03 button:u8          click
//! 04 dx:i16 dy:i16      scroll, in 1/120 of a wheel notch, positive up and right
//! 05 mods:u8 vk:u8      a key with modifiers held: 1 Ctrl, 2 Alt, 4 Shift, 8 Win
//! 06 len:u16 utf8       text, typed as Unicode whatever the PC's layout
//! 07 vk:u8 down:u8      hold (1) or let go (0) of a key: Ctrl held for a pinch to zoom; when the stream ends,
//!                       the agent lets go of every key still held
//! ```
//!
//! A phone that sends `Pc-Input-Acks: 1` gets the header back with the 101, then one byte for every batch the agent read
//! (`protocol/fixtures/input-acks.json`): 00 Windows took it, 01 Windows refused it (an app running as administrator, or
//! the sign-in, lock or UAC screen, is in front). Pings are answered too, so a phone notices a dead stream within seconds
//! instead of writing into it.

use serde::{Deserialize, Serialize};

pub const UPGRADE: &str = "pc-input";
pub const ACKS_HEADER: &str = "Pc-Input-Acks";

/// What Windows did with a batch of input.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Ack {
    Taken = 0,
    Refused = 1,
}
pub const MAX_TEXT: usize = 4096;

pub const CTRL: u8 = 1;
pub const ALT: u8 = 2;
pub const SHIFT: u8 = 4;
pub const WIN: u8 = 8;

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum Button {
    Left,
    Right,
    Middle,
}

impl Button {
    fn from_wire(b: u8) -> Option<Button> {
        match b {
            1 => Some(Button::Left),
            2 => Some(Button::Right),
            3 => Some(Button::Middle),
            _ => None,
        }
    }
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
#[serde(tag = "t", rename_all = "lowercase")]
pub enum Input {
    Ping,
    Move { dx: i16, dy: i16 },
    Button { button: Button, down: bool },
    Click { button: Button },
    Scroll { dx: i16, dy: i16 },
    Key { mods: u8, vk: u8 },
    Text { text: String },
    Hold { vk: u8, down: bool },
}

#[derive(Debug, PartialEq, Eq)]
pub struct BadFrame;

fn i16_at(b: &[u8], i: usize) -> i16 {
    i16::from_be_bytes([b[i], b[i + 1]])
}

/// The next frame in `b` and its length; `Ok(None)` while the frame is still incomplete.
pub fn decode(b: &[u8]) -> Result<Option<(Input, usize)>, BadFrame> {
    let Some(&kind) = b.first() else {
        return Ok(None);
    };
    let need = match kind {
        0 => 1,
        1 | 4 => 5,
        2 | 5 | 7 => 3,
        3 => 2,
        6 => {
            if b.len() < 3 {
                return Ok(None);
            }
            let len = u16::from_be_bytes([b[1], b[2]]) as usize;
            if len > MAX_TEXT {
                return Err(BadFrame);
            }
            3 + len
        }
        _ => return Err(BadFrame),
    };
    if b.len() < need {
        return Ok(None);
    }
    let input = match kind {
        0 => Input::Ping,
        1 => Input::Move {
            dx: i16_at(b, 1),
            dy: i16_at(b, 3),
        },
        2 => Input::Button {
            button: Button::from_wire(b[1]).ok_or(BadFrame)?,
            down: match b[2] {
                0 => false,
                1 => true,
                _ => return Err(BadFrame),
            },
        },
        3 => Input::Click {
            button: Button::from_wire(b[1]).ok_or(BadFrame)?,
        },
        4 => Input::Scroll {
            dx: i16_at(b, 1),
            dy: i16_at(b, 3),
        },
        5 => {
            if b[1] & !(CTRL | ALT | SHIFT | WIN) != 0 || b[2] == 0 {
                return Err(BadFrame);
            }
            Input::Key {
                mods: b[1],
                vk: b[2],
            }
        }
        7 => Input::Hold {
            vk: if b[1] == 0 {
                return Err(BadFrame);
            } else {
                b[1]
            },
            down: match b[2] {
                0 => false,
                1 => true,
                _ => return Err(BadFrame),
            },
        },
        _ => Input::Text {
            text: String::from_utf8(b[3..need].to_vec()).map_err(|_| BadFrame)?,
        },
    };
    Ok(Some((input, need)))
}

/// The most inputs one `POST /v1/input/once` takes.
pub const MAX_ONCE: usize = 64;

/// Whether inputs that came as JSON are ones the stream would take (the frames' own limits).
pub fn valid(inputs: &[Input]) -> bool {
    inputs.len() <= MAX_ONCE
        && inputs.iter().all(|i| match i {
            Input::Key { mods, vk } => mods & !(CTRL | ALT | SHIFT | WIN) == 0 && *vk != 0,
            Input::Hold { vk, .. } => *vk != 0,
            Input::Text { text } => text.len() <= MAX_TEXT,
            _ => true,
        })
}

/// Keeps `held` in step with the holds in `frames`, so the keys still down can be let go when the stream ends.
pub fn track_held(frames: &[Input], held: &mut Vec<u8>) {
    for f in frames {
        if let Input::Hold { vk, down } = *f {
            held.retain(|&k| k != vk);
            if down {
                held.push(vk);
            }
        }
    }
}

/// Lets go of every key in `held`.
pub fn let_go(held: &[u8]) -> Vec<Input> {
    held.iter()
        .map(|&vk| Input::Hold { vk, down: false })
        .collect()
}

/// Takes every whole frame off the front of `buf`, joining runs of moves and scrolls into one: the helper
/// applies them at once anyway, and a slow moment on the PC must not queue up stale motion.
pub fn drain(buf: &mut Vec<u8>) -> Result<Vec<Input>, BadFrame> {
    let mut out: Vec<Input> = vec![];
    let mut at = 0;
    while let Some((input, n)) = decode(&buf[at..])? {
        at += n;
        match (out.last_mut(), input) {
            (_, Input::Ping) => {}
            (Some(Input::Move { dx, dy }), Input::Move { dx: x, dy: y }) => {
                *dx = dx.saturating_add(x);
                *dy = dy.saturating_add(y);
            }
            (Some(Input::Scroll { dx, dy }), Input::Scroll { dx: x, dy: y }) => {
                *dx = dx.saturating_add(x);
                *dy = dy.saturating_add(y);
            }
            (_, i) => out.push(i),
        }
    }
    buf.drain(..at);
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn frames() -> Vec<u8> {
        crate::nightlight::unhex_fixture(include_str!("../../protocol/fixtures/input-frames.hex"))
    }

    #[test]
    fn decodes_the_fixture() {
        let want: Vec<Input> =
            serde_json::from_str(include_str!("../../protocol/fixtures/input-frames.json"))
                .unwrap();
        let b = frames();
        let mut got = vec![];
        let mut at = 0;
        while let Some((i, n)) = decode(&b[at..]).unwrap() {
            got.push(i);
            at += n;
        }
        assert_eq!(at, b.len());
        assert_eq!(got, want);
        assert_eq!(
            got[9],
            Input::Text {
                text: "Привіт ✓\n".into()
            }
        );
    }

    #[test]
    fn held_keys_are_let_go() {
        let mut held = vec![];
        let ctrl = |down| Input::Hold { vk: 0xa2, down };
        track_held(
            &[
                ctrl(true),
                Input::Ping,
                Input::Hold {
                    vk: 0x10,
                    down: true,
                },
            ],
            &mut held,
        );
        track_held(
            &[Input::Hold {
                vk: 0x10,
                down: false,
            }],
            &mut held,
        );
        assert_eq!(held, [0xa2]);
        assert_eq!(let_go(&held), [ctrl(false)]);
        assert_eq!(decode(&[7, 0, 1]), Err(BadFrame));
        assert_eq!(decode(&[7, 0xa2, 2]), Err(BadFrame));
    }

    #[test]
    fn waits_for_whole_frames_byte_by_byte() {
        let b = frames();
        let mut buf = vec![];
        let mut got = vec![];
        for &x in &b {
            buf.push(x);
            got.extend(drain(&mut buf).unwrap());
        }
        assert!(buf.is_empty());
        // The ping is dropped; nothing else here is next to its own kind, so nothing is joined.
        assert_eq!(got.len(), 11);
    }

    #[test]
    fn joins_motion() {
        let mut buf = vec![
            1, 0, 3, 0, 0, 1, 0, 4, 0xff, 0xff, 0, 4, 0, 0, 0, 120, 4, 0, 0, 0, 120,
        ];
        assert_eq!(
            drain(&mut buf).unwrap(),
            [
                Input::Move { dx: 7, dy: -1 },
                Input::Scroll { dx: 0, dy: 240 }
            ]
        );
        let mut buf = vec![1, 0x7f, 0xff, 0, 0, 1, 0x7f, 0xff, 0, 0];
        assert_eq!(
            drain(&mut buf).unwrap(),
            [Input::Move {
                dx: i16::MAX,
                dy: 0
            }]
        );
    }

    #[test]
    fn refuses_bad_frames() {
        for b in [
            &[9u8][..],
            &[2, 4, 1],
            &[2, 1, 2],
            &[3, 0],
            &[5, 16, 65],
            &[5, 0, 0],
            &[6, 0, 2, 0xc3, 0x28],
            &[6, 0xff, 0xff],
        ] {
            assert_eq!(decode(b), Err(BadFrame), "{b:?}");
        }
        assert_eq!(decode(&[1, 0, 0]), Ok(None));
        assert_eq!(decode(&[6, 0]), Ok(None));
    }
}
