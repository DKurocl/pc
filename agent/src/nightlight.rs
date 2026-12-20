//! Night light (SPEC.md 1.5). Windows has no public interface for it: the Settings app keeps its state in the
//! user's CloudStore, `...\windows.data.bluelightreduction.bluelightreductionstate`, value `Data`, a small Bond
//! compact binary record. This module reads and writes exactly the shape found on the owner's PC
//! (`protocol/fixtures/nightlight-*.hex`) and refuses anything else, so a Windows update that changes the format
//! hides the switch instead of letting the agent write something wrong.
//!
//! ```text
//! 43 42 01 00              "CB", version 1
//! 0A 02 01 00              field 0, a struct holding one true
//! 2A 06 <varint>           field 1, a struct: 0 = when it changed, in Unix seconds
//! 2A 2B 0E <varint n>      ... 1 = n bytes, themselves a Bond record:
//!     43 42 01 00 [10 00] <fields> 00     "10 00" present = night light on
//! 00 00 00                 ends of the structs
//! ```

const HEAD: [u8; 4] = [0x43, 0x42, 0x01, 0x00];
const FIELD0: [u8; 4] = [0x0a, 0x02, 0x01, 0x00];
const STAMP: [u8; 2] = [0x2a, 0x06];
const BLOB: [u8; 3] = [0x2a, 0x2b, 0x0e];
const ON: [u8; 2] = [0x10, 0x00];
const TAIL: [u8; 3] = [0, 0, 0];

fn varint(b: &[u8]) -> Option<(u64, usize)> {
    let mut v = 0u64;
    for (i, &x) in b.iter().enumerate().take(10) {
        v |= ((x & 0x7f) as u64) << (7 * i);
        if x & 0x80 == 0 {
            return Some((v, i + 1));
        }
    }
    None
}

fn put_varint(out: &mut Vec<u8>, mut v: u64) {
    loop {
        let b = (v & 0x7f) as u8;
        v >>= 7;
        if v == 0 {
            out.push(b);
            return;
        }
        out.push(b | 0x80);
    }
}

/// The inner record's fields after the on marker: only the ones Windows was seen to write (`D0 0A` the
/// transition kind, `C6 14` the transition time), each with a varint, then the stop byte.
fn known_fields(mut b: &[u8]) -> bool {
    loop {
        match b {
            [0x00] => return true,
            [0xd0, 0x0a, rest @ ..] | [0xc6, 0x14, rest @ ..] => match varint(rest) {
                Some((_, n)) => b = &rest[n..],
                None => return false,
            },
            _ => return false,
        }
    }
}

struct Parsed<'a> {
    on: bool,
    /// The inner record's fields after the on marker, kept as they are.
    rest: &'a [u8],
}

fn parse(data: &[u8]) -> Option<Parsed<'_>> {
    let b = data
        .strip_prefix(&HEAD)?
        .strip_prefix(&FIELD0)?
        .strip_prefix(&STAMP)?;
    let (_, n) = varint(b)?;
    let b = b[n..].strip_prefix(&BLOB)?;
    let (len, n) = varint(b)?;
    let b = &b[n..];
    let len = usize::try_from(len).ok()?;
    if b.len() != len + TAIL.len() || b[len..] != TAIL {
        return None;
    }
    let inner = b[..len].strip_prefix(&HEAD)?;
    let (on, rest) = match inner.strip_prefix(&ON) {
        Some(r) => (true, r),
        None => (false, inner),
    };
    known_fields(rest).then_some(Parsed { on, rest })
}

/// On or off; `None` when the value is not in the known format.
pub fn read(data: &[u8]) -> Option<bool> {
    parse(data).map(|p| p.on)
}

/// The value to write for `on`, stamped `now`; `None` when the current value is not in the known format.
pub fn write(data: &[u8], on: bool, now: i64) -> Option<Vec<u8>> {
    let p = parse(data)?;
    let mut inner = HEAD.to_vec();
    if on {
        inner.extend_from_slice(&ON);
    }
    inner.extend_from_slice(p.rest);
    let mut out = Vec::with_capacity(data.len() + 4);
    out.extend_from_slice(&HEAD);
    out.extend_from_slice(&FIELD0);
    out.extend_from_slice(&STAMP);
    put_varint(&mut out, now.max(0) as u64);
    out.extend_from_slice(&BLOB);
    put_varint(&mut out, inner.len() as u64);
    out.extend_from_slice(&inner);
    out.extend_from_slice(&TAIL);
    Some(out)
}

#[cfg(test)]
pub fn unhex_fixture(text: &str) -> Vec<u8> {
    crate::proto::unhex(&text.split_whitespace().collect::<String>()).unwrap()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn off() -> Vec<u8> {
        unhex_fixture(include_str!("../../protocol/fixtures/nightlight-off.hex"))
    }

    #[test]
    fn reads_the_recorded_value() {
        assert_eq!(read(&off()), Some(false));
        let (stamp, _) = varint(&off()[10..]).unwrap();
        // Written by the Settings app in 2026.
        assert!((1_735_000_000..1_800_000_000).contains(&stamp));
    }

    #[test]
    fn writes_on_and_back() {
        let on = write(&off(), true, 1_766_180_400).unwrap();
        assert_eq!(read(&on), Some(true));
        // Only the stamp, the inner length and the marker differ from what Windows wrote.
        let back = write(&on, false, read_stamp(&off()) as i64).unwrap();
        assert_eq!(back, off());
        assert_eq!(write(&on, true, 1_766_180_400).unwrap(), on);
    }

    fn read_stamp(d: &[u8]) -> u64 {
        varint(&d[10..]).unwrap().0
    }

    #[test]
    fn keeps_the_transition_fields() {
        // The shape older Windows 11 builds wrote: the transition kind and time after the marker.
        let mut v = off();
        let inner_at = v.len() - 3 - 5;
        v.splice(
            inner_at + 4..inner_at + 4,
            [0xd0, 0x0a, 0x02, 0xc6, 0x14, 0x80, 0x01],
        );
        let len_at = inner_at - 1;
        v[len_at] += 7;
        assert_eq!(read(&v), Some(false));
        let on = write(&v, true, 5).unwrap();
        assert_eq!(read(&on), Some(true));
        assert!(
            on.windows(7)
                .any(|w| w == [0xd0, 0x0a, 0x02, 0xc6, 0x14, 0x80, 0x01])
        );
    }

    fn on() -> Vec<u8> {
        unhex_fixture(include_str!("../../protocol/fixtures/nightlight-on.hex"))
    }

    /// Recorded right after `on()`, when Settings turned night light off again.
    fn off_later() -> Vec<u8> {
        unhex_fixture(include_str!(
            "../../protocol/fixtures/nightlight-off-later.hex"
        ))
    }

    #[test]
    fn reads_what_settings_wrote_on_and_off() {
        assert_eq!(read(&on()), Some(true));
        assert_eq!(read(&off_later()), Some(false));
        // Turning the recorded "on" off gives Windows' own "off" but for the stamp and the transition time,
        // which Settings moved too; the agent keeps the old one.
        let off = write(&on(), false, read_stamp(&off_later()) as i64).unwrap();
        assert_eq!(off.len(), off_later().len());
        let time_at = off.len() - 13;
        assert_eq!(off[..time_at], off_later()[..time_at]);
        assert_eq!(off[off.len() - 4..], off_later()[off.len() - 4..]);
        // And back: exactly what Windows wrote.
        assert_eq!(write(&off, true, read_stamp(&on()) as i64).unwrap(), on());
    }

    #[test]
    fn refuses_other_shapes() {
        let good = off();
        let mut bad = vec![];
        let mut v = good.clone();
        v[0] = 0x44;
        bad.push(v);
        let mut v = good.clone();
        v.pop();
        bad.push(v);
        let mut v = good.clone();
        v.push(0);
        bad.push(v);
        let mut v = good.clone();
        let n = v.len();
        v[n - 4] = 0x55; // an unknown field in the inner record
        bad.push(v);
        bad.push(vec![]);
        for b in bad {
            assert_eq!(read(&b), None, "{}", crate::proto::hex(&b));
            assert_eq!(write(&b, true, 1), None);
        }
    }

    #[test]
    fn varints() {
        let mut out = vec![];
        put_varint(&mut out, 1_789_016_354);
        assert_eq!(out, [0xa2, 0xf2, 0x88, 0xd5, 0x06]);
        assert_eq!(varint(&out), Some((1_789_016_354, 5)));
        assert_eq!(varint(&[0x80, 0x80]), None);
    }
}
