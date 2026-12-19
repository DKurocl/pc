//! Paired phones and the one-time pairing secret (SPEC.md section 3).

use crate::proto::{hex, unhex};
use aws_lc_rs::digest::{SHA256, digest};
use aws_lc_rs::rand::{SecureRandom, SystemRandom};
use serde::{Deserialize, Serialize};
use std::collections::VecDeque;

pub const SECRET_LIFETIME: i64 = 5 * 60;
pub const MAX_FAILURES_PER_MINUTE: usize = 5;
pub const MAX_PHONES: usize = 8;

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct Phone {
    pub id: String,
    pub name: String,
    /// SHA-256 of the token, hex. The token itself is never kept.
    pub token_hash: String,
    pub paired_unix: i64,
}

#[derive(Debug, PartialEq, Eq)]
pub enum PairError {
    NotOpen,
    Expired,
    Wrong,
    TooMany,
    Full,
}

#[derive(Default)]
pub struct Pairing {
    secret: Option<([u8; 16], i64)>,
    failures: VecDeque<i64>,
}

pub fn random<const N: usize>() -> [u8; N] {
    let mut b = [0u8; N];
    SystemRandom::new()
        .fill(&mut b)
        .expect("the system random source failed");
    b
}

fn sha256_hex(b: &[u8]) -> String {
    hex(digest(&SHA256, b).as_ref())
}

fn same(a: &[u8], b: &[u8]) -> bool {
    a.len() == b.len() && a.iter().zip(b).fold(0u8, |acc, (x, y)| acc | (x ^ y)) == 0
}

impl Pairing {
    /// Opens pairing with a new secret; any earlier secret stops working. Returns the secret, hex.
    pub fn open(&mut self, now: i64) -> (String, i64) {
        let s = random::<16>();
        let expires = now + SECRET_LIFETIME;
        self.secret = Some((s, expires));
        (hex(&s), expires)
    }

    pub fn close(&mut self) {
        self.secret = None;
    }

    #[cfg(test)]
    pub fn is_open(&self, now: i64) -> bool {
        self.secret.is_some_and(|(_, e)| now < e)
    }

    /// Checks a secret from a phone; on success pairing closes (one use) and a new phone is added.
    /// Returns the phone and its token (hex), which goes to the phone once.
    pub fn pair(
        &mut self,
        phones: &mut Vec<Phone>,
        secret: &str,
        name: &str,
        now: i64,
    ) -> Result<(Phone, String), PairError> {
        while self.failures.front().is_some_and(|&t| now - t >= 60) {
            self.failures.pop_front();
        }
        if self.failures.len() >= MAX_FAILURES_PER_MINUTE {
            return Err(PairError::TooMany);
        }
        let Some((s, expires)) = self.secret else {
            return Err(PairError::NotOpen);
        };
        if now >= expires {
            self.secret = None;
            return Err(PairError::Expired);
        }
        if !unhex(secret).is_some_and(|b| same(&b, &s)) {
            self.failures.push_back(now);
            return Err(PairError::Wrong);
        }
        if phones.len() >= MAX_PHONES {
            return Err(PairError::Full);
        }
        self.secret = None;
        let token = random::<32>();
        let token_hash = sha256_hex(&token);
        let phone = Phone {
            id: token_hash[..16].to_string(),
            name: clean_name(name),
            token_hash,
            paired_unix: now,
        };
        phones.push(phone.clone());
        Ok((phone, hex(&token)))
    }
}

/// The phone with this token, if any.
pub fn find<'a>(phones: &'a [Phone], token: &str) -> Option<&'a Phone> {
    let raw = unhex(token)?;
    if raw.len() != 32 {
        return None;
    }
    let h = digest(&SHA256, &raw);
    let mut found = None;
    for p in phones {
        if unhex(&p.token_hash).is_some_and(|stored| same(&stored, h.as_ref())) {
            found = Some(p);
        }
    }
    found
}

fn clean_name(name: &str) -> String {
    let n: String = name.chars().filter(|c| !c.is_control()).take(60).collect();
    let n = n.trim();
    if n.is_empty() {
        "Phone".into()
    } else {
        n.into()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pairs_once_with_the_right_secret() {
        let mut p = Pairing::default();
        let mut phones = Vec::new();
        assert_eq!(
            p.pair(&mut phones, "00", "x", 0).unwrap_err(),
            PairError::NotOpen
        );
        let (secret, expires) = p.open(1000);
        assert_eq!(expires, 1000 + SECRET_LIFETIME);
        assert!(p.is_open(1000));
        let (phone, token) = p
            .pair(&mut phones, &secret, "Pixel 10 Pro XL", 1001)
            .unwrap();
        assert_eq!(phone.name, "Pixel 10 Pro XL");
        assert_eq!(token.len(), 64);
        assert_eq!(find(&phones, &token), Some(&phone));
        assert!(!phones[0].token_hash.contains(&token));
        // One use.
        assert_eq!(
            p.pair(&mut phones, &secret, "again", 1002).unwrap_err(),
            PairError::NotOpen
        );
        assert_eq!(phones.len(), 1);
    }

    #[test]
    fn expired_and_replaced_secrets() {
        let mut p = Pairing::default();
        let mut phones = Vec::new();
        let (old, _) = p.open(0);
        let (new, _) = p.open(10);
        assert_eq!(
            p.pair(&mut phones, &old, "x", 11).unwrap_err(),
            PairError::Wrong
        );
        assert_eq!(
            p.pair(&mut phones, &new, "x", 10 + SECRET_LIFETIME)
                .unwrap_err(),
            PairError::Expired
        );
        assert!(!p.is_open(10 + SECRET_LIFETIME));
        assert!(phones.is_empty());
    }

    #[test]
    fn wrong_secrets_are_limited() {
        let mut p = Pairing::default();
        let mut phones = Vec::new();
        let (secret, _) = p.open(0);
        for i in 0..MAX_FAILURES_PER_MINUTE as i64 {
            assert_eq!(
                p.pair(&mut phones, "zz", "x", i).unwrap_err(),
                PairError::Wrong
            );
        }
        // Even the right secret waits until a minute has passed since the first failure.
        assert_eq!(
            p.pair(&mut phones, &secret, "x", 30).unwrap_err(),
            PairError::TooMany
        );
        assert!(p.pair(&mut phones, &secret, "x", 60).is_ok());
    }

    #[test]
    fn tokens_that_do_not_match() {
        let mut p = Pairing::default();
        let mut phones = Vec::new();
        let (secret, _) = p.open(0);
        let (_, token) = p.pair(&mut phones, &secret, "x", 1).unwrap();
        assert!(find(&phones, "").is_none());
        assert!(find(&phones, "not hex").is_none());
        assert!(find(&phones, &"00".repeat(32)).is_none());
        assert!(find(&phones, &token[..62]).is_none());
        phones.clear();
        assert!(find(&phones, &token).is_none());
    }

    #[test]
    fn names_are_cleaned_and_phones_capped() {
        let mut p = Pairing::default();
        let mut phones = Vec::new();
        let (s, _) = p.open(0);
        let (phone, _) = p.pair(&mut phones, &s, "  \u{7}\n ", 1).unwrap();
        assert_eq!(phone.name, "Phone");
        while phones.len() < MAX_PHONES {
            let (s, _) = p.open(2);
            p.pair(&mut phones, &s, &"x".repeat(100), 3).unwrap();
        }
        assert_eq!(phones[1].name.len(), 60);
        let (s, _) = p.open(4);
        assert_eq!(
            p.pair(&mut phones, &s, "x", 5).unwrap_err(),
            PairError::Full
        );
    }
}
