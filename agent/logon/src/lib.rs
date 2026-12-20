//! PC Agent's sign-in tile (SPEC.md 1.13). LogonUI loads this DLL as a credential provider. It shows nothing until
//! the PC Agent service, asked by the paired phone, says "go" over a local pipe; then it offers one tile that signs
//! in (or unlocks) at once with the password the owner stored, which only SYSTEM can read.
//!
//! The agent links the same crate for [`wire`]: the stored password's format and the pipe's lines.

pub mod wire;

#[cfg(windows)]
#[path = "../../src/win/dpapi.rs"]
pub mod dpapi;

#[cfg(windows)]
mod provider;
