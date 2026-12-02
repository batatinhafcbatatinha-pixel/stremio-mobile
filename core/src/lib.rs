//! Stremio Fork mobile core (Android now; iOS can reuse it through a C ABI).
//!
//! - [`server`]: serves the Web UI and forwards the streaming server through
//!   the same origin.
//! - [`bridge`]: the Windows shell's player protocol, on top of mpv.

pub mod bridge;
pub mod server;

#[cfg(target_os = "android")]
mod jni_api;
