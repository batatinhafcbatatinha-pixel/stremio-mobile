//! JNI entry points for `io.github.batatinha.stremio.core.Core` (the native app).
//!
//! Every call takes and returns JSON strings; events come back through the
//! static `Core.onEvent(String)`, from a core thread.

use std::path::PathBuf;
use std::sync::OnceLock;

use jni::objects::{Global, JClass, JString, JValue};
use jni::sys::{jint, jstring};
use jni::{jni_sig, jni_str, EnvUnowned, JavaVM, Outcome};

use crate::app::{log, runtime};

type JNIEnv<'a> = EnvUnowned<'a>;

static VM: OnceLock<JavaVM> = OnceLock::new();
static CORE_CLASS: OnceLock<Global<JClass<'static>>> = OnceLock::new();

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

fn send_event(json: String) {
    let (Some(vm), Some(class)) = (VM.get(), CORE_CLASS.get()) else {
        return;
    };
    let result: jni::errors::Result<()> = vm.attach_current_thread(|env| {
        let text = JString::new(env, &json)?;
        env.call_static_method(class, jni_str!("onEvent"), jni_sig!("(Ljava/lang/String;)V"), &[JValue::Object(&text)])?;
        Ok(())
    });
    if let Err(e) = result {
        log(&format!("onEvent failed: {e}"));
    }
}

/// Starts the core with its storage in `data_dir`; "" when it runs, else the reason.
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_core_Core_init(
    mut env: JNIEnv,
    class: JClass,
    data_dir: JString,
) -> jstring {
    let dir = get(&mut env, &data_dir);
    with(&mut env, (), |e| {
        if VM.get().is_none() {
            let _ = VM.set(e.get_java_vm()?);
        }
        if CORE_CLASS.get().is_none() {
            let _ = CORE_CLASS.set(e.new_global_ref(&class)?);
        }
        Ok(())
    });
    runtime::set_listener(send_event);
    let result = std::panic::catch_unwind(|| runtime::init(PathBuf::from(dir)))
        .unwrap_or_else(|_| Err("core panicked at start".to_owned()));
    out(&mut env, &result.err().unwrap_or_default())
}

/// `{"field": ..., "action": ...}` -> the core; "" or the reason.
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_core_Core_dispatch(
    mut env: JNIEnv,
    _: JClass,
    json: JString,
) -> jstring {
    let json = get(&mut env, &json);
    let result = std::panic::catch_unwind(|| runtime::dispatch(&json))
        .unwrap_or_else(|_| Err("core panicked".to_owned()));
    out(&mut env, &result.err().unwrap_or_default())
}

/// The view of one model as JSON ("null" when there is none).
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_core_Core_state(
    mut env: JNIEnv,
    _: JClass,
    field: JString,
) -> jstring {
    let field = get(&mut env, &field);
    let json = std::panic::catch_unwind(|| runtime::state(&field))
        .unwrap_or_else(|_| Err("core panicked".to_owned()))
        .unwrap_or_else(|e| {
            log(&format!("state({field}): {e}"));
            "null".to_owned()
        });
    out(&mut env, &json)
}

/// Loads the player with the details page's stream; "" or the reason.
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_core_Core_play(
    mut env: JNIEnv,
    _: JClass,
    group: jint,
    index: jint,
) -> jstring {
    let result = std::panic::catch_unwind(|| runtime::play(group.max(0) as usize, index.max(0) as usize))
        .unwrap_or_else(|_| Err("core panicked".to_owned()));
    out(&mut env, &result.err().unwrap_or_default())
}

/// The other films of a film's franchise, a JSON list of previews (blocking: the network).
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_core_Core_franchise(
    mut env: JNIEnv,
    _: JClass,
    imdb: JString,
    language: JString,
) -> jstring {
    let (imdb, portuguese) = (get(&mut env, &imdb), get(&mut env, &language).starts_with("pt"));
    let films = std::panic::catch_unwind(|| crate::app::env::TOKIO.block_on(crate::app::franchise::of(&imdb, portuguese))).unwrap_or_default();
    out(&mut env, &serde_json::to_string(&films).unwrap_or_default())
}

/// `texts`: a JSON list with what the addon wrote of each source -> the flags
/// of the languages each is heard in. Blocks on the network unless `imdb` is empty.
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_core_Core_audioFlags(
    mut env: JNIEnv,
    _: JClass,
    imdb: JString,
    texts: JString,
) -> jstring {
    let imdb = get(&mut env, &imdb);
    let texts: Vec<String> = serde_json::from_str(&get(&mut env, &texts)).unwrap_or_default();
    let flags = std::panic::catch_unwind(|| crate::app::env::TOKIO.block_on(crate::app::languages_heard::flags_of(&imdb, &texts))).unwrap_or_default();
    out(&mut env, &serde_json::to_string(&flags).unwrap_or_default())
}

/// `hashes`: a JSON list -> `{"hash": seeders now}` (blocking: up to two seconds).
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_core_Core_seeders(
    mut env: JNIEnv,
    _: JClass,
    hashes: JString,
) -> jstring {
    let hashes: Vec<String> = serde_json::from_str(&get(&mut env, &hashes)).unwrap_or_default();
    let counted = std::panic::catch_unwind(|| crate::app::env::TOKIO.block_on(crate::app::seeders::now(&hashes))).unwrap_or_default();
    out(&mut env, &serde_json::to_string(&counted).unwrap_or_default())
}

/// Plays the next episode with the stream the core picked for it; "" or the reason.
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_core_Core_playNext(mut env: JNIEnv, _: JClass) -> jstring {
    let result = std::panic::catch_unwind(runtime::play_next).unwrap_or_else(|_| Err("core panicked".to_owned()));
    out(&mut env, &result.err().unwrap_or_default())
}

/// `transport_urls`: a JSON list with the addons turned off on this phone.
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_core_Core_disableAddons(
    mut env: JNIEnv,
    _: JClass,
    transport_urls: JString,
) {
    let json = get(&mut env, &transport_urls);
    let urls: Vec<String> = serde_json::from_str(&json).unwrap_or_default();
    crate::app::env::set_disabled_addons(&urls);
}

/// A JSON list with the manifest addresses of the addons that are not working.
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_core_Core_failing(mut env: JNIEnv, _: JClass) -> jstring {
    let urls = serde_json::to_string(&crate::app::env::failing_addons()).unwrap_or_default();
    out(&mut env, &urls)
}

/// Removes an addon from the account; "" or the reason.
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_core_Core_uninstallAddon(
    mut env: JNIEnv,
    _: JClass,
    transport_url: JString,
) -> jstring {
    let url = get(&mut env, &transport_url);
    let result = std::panic::catch_unwind(|| runtime::remove_addon(&url))
        .unwrap_or_else(|_| Err("core panicked".to_owned()));
    out(&mut env, &result.err().unwrap_or_default())
}

/// Installs an addon the lists have loaded; "" or the reason.
#[no_mangle]
pub extern "system" fn Java_io_github_batatinha_stremio_core_Core_installAddon(
    mut env: JNIEnv,
    _: JClass,
    transport_url: JString,
) -> jstring {
    let url = get(&mut env, &transport_url);
    let result = std::panic::catch_unwind(|| runtime::install_addon(&url))
        .unwrap_or_else(|_| Err("core panicked".to_owned()));
    out(&mut env, &result.err().unwrap_or_default())
}
