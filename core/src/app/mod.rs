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
pub mod franchise;
pub mod languages_heard;
pub mod model;
pub mod runtime;
pub mod seeders;
pub mod view;

/// Keys whose values never reach the log: a login carries the e-mail and the
/// password, and the answer to it the session's key.
const SECRET_KEYS: [&str; 6] = ["password", "email", "authKey", "auth_key", "token", "key_secret"];

fn redact(value: &mut serde_json::Value) {
    match value {
        serde_json::Value::Object(map) => {
            for (k, v) in map.iter_mut() {
                if SECRET_KEYS.contains(&k.as_str()) && !v.is_null() {
                    *v = serde_json::Value::String("<redacted>".into());
                } else {
                    redact(v);
                }
            }
        }
        serde_json::Value::Array(items) => items.iter_mut().for_each(redact),
        _ => {}
    }
}

/// A JSON message for the log: secrets masked, at most `max` characters
/// (cut on a character, not a byte: an accented title at the cut panicked).
pub fn loggable(mut value: serde_json::Value, max: usize) -> String {
    redact(&mut value);
    let text = value.to_string();
    match text.char_indices().nth(max) {
        Some((cut, _)) => format!("{}…", &text[..cut]),
        None => text,
    }
}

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

#[cfg(test)]
mod tests {
    use super::loggable;

    #[test]
    fn hides_credentials_and_cuts_on_a_character() {
        let login = serde_json::json!({"action": {"args": {"email": "a@b.c", "password": "hunter2", "type": "Login"}}});
        let text = loggable(login, 200);
        assert!(!text.contains("hunter2") && !text.contains("a@b.c"), "{text}");
        assert!(text.contains("Login"));
        let long = serde_json::json!({"name": "é".repeat(300)});
        assert_eq!(loggable(long, 10).chars().count(), 11);
    }
}
