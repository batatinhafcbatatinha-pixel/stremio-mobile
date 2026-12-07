//! The native app's core: stremio-core with an Android `Env`, its models,
//! and lean JSON views for the screens.
//!
//! Kotlin talks to it through four calls (see jni_api.rs):
//! - `init(data_dir)` once,
//! - `dispatch(json)` with `{"field": "board" | null, "action": <core Action>}`
//!   (the same action JSON stremio-web sends),
//! - `state(field)` -> the view of one model as JSON (view.rs),
//! - events pushed back: `{"name":"NewState","args":["board",...]}` or core events.

pub mod env;
pub mod model;
pub mod runtime;
pub mod view;

/// Writes to logcat (tag "StremioCore"), or stderr off Android.
pub fn log(message: &str) {
    #[cfg(target_os = "android")]
    {
        use std::ffi::CString;
        extern "C" {
            fn __android_log_write(prio: i32, tag: *const std::ffi::c_char, text: *const std::ffi::c_char) -> i32;
        }
        let tag = CString::new("StremioCore").unwrap();
        let text = CString::new(message.replace('\0', " ")).unwrap_or_default();
        // 4 = ANDROID_LOG_INFO
        unsafe { __android_log_write(4, tag.as_ptr(), text.as_ptr()) };
    }
    #[cfg(not(target_os = "android"))]
    eprintln!("[core] {message}");
}
