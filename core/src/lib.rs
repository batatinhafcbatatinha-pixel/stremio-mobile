//! Stremio Fork mobile core (Android now; iOS can reuse it through a C ABI).
//!
//! - [`server`]: serves the Web UI and forwards the streaming server through
//!   the same origin.
//! - [`bridge`]: the Windows shell's player protocol, on top of mpv.
//! - `node` (Android): the streaming server on the phone (Node.js + server.js).

pub mod bridge;
pub mod server;

#[cfg(target_os = "android")]
pub mod node;

#[cfg(target_os = "android")]
mod jni_api;

#[cfg(feature = "app")]
pub mod app;

#[cfg(all(target_os = "android", feature = "app"))]
mod jni_app;

// The C ABI: the iOS app and the macOS desktop app (stremio-shell-ng/macos).
#[cfg(any(target_os = "ios", target_os = "macos"))]
mod ffi;
