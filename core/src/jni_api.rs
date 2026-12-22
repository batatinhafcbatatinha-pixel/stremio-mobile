//! JNI entry points for `io.github.batatinha.stremio.Native`.

use std::path::PathBuf;
use std::sync::OnceLock;

use jni::objects::{JClass, JFloatArray, JString};
use jni::sys::{jboolean, jbooleanArray, jint, jstring};
use jni::{EnvUnowned, Outcome};

use crate::{anchor, bridge, node, server, voice};

type JNIEnv<'a> = EnvUnowned<'a>;

/// The Web UI address, once the server runs: also the streaming server URL
/// the Web UI uses (the proxy).
static WEBUI_URL: OnceLock<String> = OnceLock::new();

/// Runs `f` with the JNI env; an error or a panic gives `fallback` (never unwinds into the JVM).
fn with<'a, T>(env: &mut JNIEnv<'a>, fallback: T, f: impl FnOnce(&mut jni::Env<'a>) -> jni::errors::Result<T>) -> T {
    match env.with_env(f).into_outcome() {
        Outcome::Ok(v) => v,
        _ => fallback,
    }
}

fn get(env: &mut JNIEnv, s: &JString) -> String {
    with(env, String::new(), |e| s.try_to_string(e))
}

fn out(env: &mut JNIEnv, s: &str) -> jstring {
    with(env, std::ptr::null_mut(), |e| Ok(JString::new(e, s)?.into_raw()))
}

/// Starts the Web UI server on `web_dir`; returns the address to open ("" on failure).
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_Native_startServer(
    mut env: JNIEnv,
    _: JClass,
    web_dir: JString,
    tv: jboolean,
) -> jstring {
    let dir = get(&mut env, &web_dir);
    server::set_tv(tv);
    let url = match WEBUI_URL.get() {
        Some(url) => url.clone(),
        None => match server::start(PathBuf::from(dir)) {
            Ok(url) => WEBUI_URL.get_or_init(|| url).clone(),
            Err(_) => return out(&mut env, ""),
        },
    };
    out(&mut env, &server::webui_entry(&url))
}

/// Sets the PC's streaming server (`http://192.168.0.10:11470`); false if the address is invalid.
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_Native_setStreamingServer(
    mut env: JNIEnv,
    _: JClass,
    url: JString,
) -> jboolean {
    let url = get(&mut env, &url);
    server::set_backend(&url)
}

/// Starts the streaming server on the phone (`node script`, see node.rs);
/// "" when it runs, else the reason.
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_Native_startStreamingServer(
    mut env: JNIEnv,
    _: JClass,
    script: JString,
    home: JString,
    log: JString,
) -> jstring {
    let script = get(&mut env, &script);
    let home = get(&mut env, &home);
    let log = get(&mut env, &log);
    let result = node::start(&script, &home, &log).err().unwrap_or_default();
    out(&mut env, &result)
}

/// Speech (voice.rs) in bins of 20 ms of mono samples at `rate`; null on failure.
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_Native_speech(
    mut env: JNIEnv,
    _: JClass,
    samples: JFloatArray,
    rate: jint,
) -> jbooleanArray {
    with(&mut env, std::ptr::null_mut(), |e| {
        let mut sound = vec![0f32; samples.len(e)?];
        samples.get_region(e, 0, &mut sound)?;
        let speech: Vec<jboolean> = voice::speech(&sound, rate.max(1) as usize).into_iter().map(Into::into).collect();
        let array = e.new_boolean_array(speech.len())?;
        array.set_region(e, 0, &speech)?;
        Ok(array.into_raw())
    })
}

/// Speech windows as a subtitle in place gives them (anchor.rs), from JSON
/// `{ subtitles: [[start, end, start, end...]], windows, duration }` in ms;
/// windows, given and returned, are `[{ start, bins, runs: [[from, to]] }]`
/// (Subgen's format). "" when no subtitle is sure of its place.
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_Native_anchor(mut env: JNIEnv, _: JClass, input: JString) -> jstring {
    let input = get(&mut env, &input);
    let found = std::panic::catch_unwind(|| anchor::find_json(&input)).ok().flatten().unwrap_or_default();
    out(&mut env, &found)
}

/// A message from the Web UI -> JSON array of actions (see bridge.rs).
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_Native_onWebMessage(
    mut env: JNIEnv,
    _: JClass,
    message: JString,
) -> jstring {
    let message = get(&mut env, &message);
    let proxy = WEBUI_URL.get().cloned().unwrap_or_default();
    let actions = bridge::on_web_message(&message, &proxy);
    out(&mut env, &actions)
}

/// An mpv property change -> message for the Web UI ("" for none).
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_Native_onMpvProperty(
    mut env: JNIEnv,
    _: JClass,
    name: JString,
    kind: JString,
    value: JString,
) -> jstring {
    let name = get(&mut env, &name);
    let kind = get(&mut env, &kind);
    let value = get(&mut env, &value);
    let message = bridge::on_mpv_property(&name, &kind, &value);
    out(&mut env, &message)
}

/// An mpv event -> JSON array of messages for the Web UI.
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_Native_onMpvEvent(
    mut env: JNIEnv,
    _: JClass,
    event: jint,
) -> jstring {
    let messages = bridge::on_mpv_event(event as i64);
    out(&mut env, &messages)
}
