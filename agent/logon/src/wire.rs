//! What the service and the sign-in tile share: where and how the password is kept, and the pipe's lines.

use serde::{Deserialize, Serialize};

/// The tile's COM class, registered by `pc-agent install` under Credential Providers.
pub const CLSID: u128 = 0x40b96fc4_a0d8_4f4e_967f_aee2b7f6f26a;
pub const CLSID_TEXT: &str = "{40B96FC4-A0D8-4F4E-967F-AEE2B7F6F26A}";
/// The DLL's file name beside `pc-agent.exe`.
pub const DLL: &str = "pc_logon.dll";
/// Served by the PC Agent service; only SYSTEM can open it. The tile checks that the server is the service.
pub const PIPE: &str = r"\\.\pipe\pc-agent-logon";
/// In the agent's data folder (SYSTEM and administrators only), sealed with DPAPI for this machine.
pub const FILE: &str = "logon.sealed";
/// Service to tile: sign in now.
pub const GO: &str = "go";

/// The Windows account and its password, as stored.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Stored {
    /// The computer's name for a local account.
    pub domain: String,
    pub user: String,
    pub password: String,
}

/// Which screen the tile sits on.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Screen {
    SignIn,
    Locked,
}

/// Tile to service, one per line.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Said {
    /// Sent once, right after the tile connects.
    Showing(Screen),
    /// What Windows answered the sign-in (an NTSTATUS; 0 is success).
    Result(i32),
}

impl Said {
    pub fn line(self) -> String {
        match self {
            Said::Showing(Screen::SignIn) => "showing signin\n".into(),
            Said::Showing(Screen::Locked) => "showing locked\n".into(),
            Said::Result(s) => format!("result {s}\n"),
        }
    }

    pub fn parse(line: &str) -> Option<Said> {
        match line.trim().split_once(' ')? {
            ("showing", "signin") => Some(Said::Showing(Screen::SignIn)),
            ("showing", "locked") => Some(Said::Showing(Screen::Locked)),
            ("result", s) => s.parse().ok().map(Said::Result),
            _ => None,
        }
    }
}

/// NTSTATUS for a wrong user name or password.
pub const STATUS_LOGON_FAILURE: i32 = 0xC000_006Du32 as i32;

fn utf16(s: &str) -> Vec<u8> {
    s.encode_utf16().flat_map(u16::to_le_bytes).collect()
}

/// KERB_INTERACTIVE_UNLOCK_LOGON for 64-bit Windows, packed as LogonUI wants it: the struct, then the three strings,
/// each string's Buffer holding its offset from the start (what Microsoft's KerbInteractiveUnlockLogonPack does).
pub fn pack(stored: &Stored, unlock: bool) -> Vec<u8> {
    // KerbWorkstationUnlockLogon on the lock screen, KerbInteractiveLogon at sign-in.
    let kind: i32 = if unlock { 7 } else { 2 };
    let strings = [
        utf16(&stored.domain),
        utf16(&stored.user),
        utf16(&stored.password),
    ];
    const HEAD: usize = 64;
    let mut out = Vec::with_capacity(HEAD + strings.iter().map(Vec::len).sum::<usize>());
    out.extend_from_slice(&kind.to_le_bytes());
    out.extend_from_slice(&[0; 4]);
    let mut offset = HEAD as u64;
    for s in &strings {
        let len = s.len() as u16;
        out.extend_from_slice(&len.to_le_bytes());
        out.extend_from_slice(&len.to_le_bytes());
        out.extend_from_slice(&[0; 4]);
        out.extend_from_slice(&offset.to_le_bytes());
        offset += s.len() as u64;
    }
    // LogonId (a LUID), zero.
    out.extend_from_slice(&[0; 8]);
    for s in &strings {
        out.extend_from_slice(s);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lines_round_trip() {
        for s in [
            Said::Showing(Screen::SignIn),
            Said::Showing(Screen::Locked),
            Said::Result(0),
            Said::Result(STATUS_LOGON_FAILURE),
        ] {
            assert_eq!(Said::parse(&s.line()), Some(s));
        }
        assert_eq!(Said::parse("go"), None);
        assert_eq!(Said::parse("showing desktop"), None);
        assert_eq!(STATUS_LOGON_FAILURE, -1073741715);
    }

    #[test]
    fn packs_the_way_logonui_reads_it() {
        let s = Stored {
            domain: "DK-PC".into(),
            user: "dkurocl".into(),
            password: "pässword".into(),
        };
        let b = pack(&s, true);
        let u16_at = |o: usize| u16::from_le_bytes([b[o], b[o + 1]]);
        let u64_at = |o: usize| u64::from_le_bytes(b[o..o + 8].try_into().unwrap());
        assert_eq!(i32::from_le_bytes(b[0..4].try_into().unwrap()), 7);
        assert_eq!(
            i32::from_le_bytes(pack(&s, false)[0..4].try_into().unwrap()),
            2
        );
        let read = |field: usize| {
            let (len, at) = (u16_at(field) as usize, u64_at(field + 8) as usize);
            assert_eq!(u16_at(field + 2) as usize, len);
            let units: Vec<u16> = b[at..at + len]
                .chunks(2)
                .map(|c| u16::from_le_bytes([c[0], c[1]]))
                .collect();
            String::from_utf16(&units).unwrap()
        };
        assert_eq!(read(8), "DK-PC");
        assert_eq!(read(24), "dkurocl");
        assert_eq!(read(40), "pässword");
        assert_eq!(u64_at(8 + 8), 64);
        assert_eq!(&b[56..64], &[0; 8]);
        assert_eq!(b.len(), 64 + 2 * (5 + 7 + 8));
    }
}
