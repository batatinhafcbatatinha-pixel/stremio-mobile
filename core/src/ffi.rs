//! C entry points for the iOS app (ios/): the same calls the Android app
//! makes through JNI (jni_api.rs). Strings in are UTF-8 C strings; strings
//! out are owned by the caller and go back through `sf_free_string`.

use std::ffi::{c_char, CStr, CString};
use std::path::PathBuf;
use std::sync::OnceLock;

use crate::{bridge, server};

static WEBUI_URL: OnceLock<String> = OnceLock::new();

fn text(value: *const c_char) -> String {
    if value.is_null() {
        return String::new();
    }
    // SAFETY: the caller passes a NUL-terminated string.
    unsafe { CStr::from_ptr(value) }.to_string_lossy().into_owned()
}

fn out(value: &str) -> *mut c_char {
    CString::new(value.replace('\0', "")).unwrap_or_default().into_raw()
}

/// Serves the Web UI in `web_dir`; returns the address to open ("" on failure).
#[no_mangle]
pub extern "C" fn sf_start_server(web_dir: *const c_char, tv: bool) -> *mut c_char {
    server::set_tv(tv);
    let url = match WEBUI_URL.get() {
        Some(url) => url.clone(),
        None => match server::start(PathBuf::from(text(web_dir))) {
            Ok(url) => WEBUI_URL.get_or_init(|| url).clone(),
            Err(_) => return out(""),
        },
    };
    out(&server::webui_entry(&url))
}

/// The streaming server (`http://192.168.0.10:11470`); false if invalid.
#[no_mangle]
pub extern "C" fn sf_set_streaming_server(url: *const c_char) -> bool {
    server::set_backend(&text(url))
}

/// A message from the Web UI -> JSON array of actions (see bridge.rs).
#[no_mangle]
pub extern "C" fn sf_on_web_message(message: *const c_char) -> *mut c_char {
    let proxy = WEBUI_URL.get().cloned().unwrap_or_default();
    out(&bridge::on_web_message(&text(message), &proxy))
}

/// An mpv property change -> message for the Web UI ("" for none).
#[no_mangle]
pub extern "C" fn sf_on_mpv_property(name: *const c_char, kind: *const c_char, value: *const c_char) -> *mut c_char {
    out(&bridge::on_mpv_property(&text(name), &text(kind), &text(value)))
}

/// An mpv event -> JSON array of messages for the Web UI.
#[no_mangle]
pub extern "C" fn sf_on_mpv_event(event: i64) -> *mut c_char {
    out(&bridge::on_mpv_event(event))
}

/// The app can show picture-in-picture (announced to the Web UI).
#[no_mangle]
pub extern "C" fn sf_set_picture_in_picture(supported: bool) {
    bridge::set_picture_in_picture(supported);
}

/// The message telling the Web UI picture-in-picture started or ended.
#[no_mangle]
pub extern "C" fn sf_pip_changed(on: bool) -> *mut c_char {
    out(&bridge::pip_changed(on))
}

/// Where the system's player plays the video mpv has open at `path`
/// (picture-in-picture); "" when it cannot.
#[no_mangle]
pub extern "C" fn sf_system_player_url(path: *const c_char) -> *mut c_char {
    let proxy = WEBUI_URL.get().cloned().unwrap_or_default();
    let id = format!(
        "pip{}",
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|time| time.as_millis())
            .unwrap_or_default()
    );
    out(&server::system_player_url(&text(path), &proxy, &id).unwrap_or_default())
}

#[no_mangle]
pub extern "C" fn sf_free_string(value: *mut c_char) {
    if !value.is_null() {
        // SAFETY: a string made by `out`, freed once.
        drop(unsafe { CString::from_raw(value) });
    }
}
