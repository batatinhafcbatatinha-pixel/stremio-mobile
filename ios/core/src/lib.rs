//! The iPhone app without its interface. The Swift side (ios/StremioFork)
//! draws the screens and plays the film; everything else is asked here, by
//! name, in JSON, and answered in JSON (`{"ok": …}` or `{"error": "…"}`):
//! the core the Android app uses, torrents played on the phone, scenes for the
//! seek bar, subtitles put in time by the voices, intros and X-Ray.

mod companion;
mod faces;
mod intro;
mod languages;
mod mpv;
mod scenes;
mod segments;
mod settings;
mod store;
mod subtitles;
mod torrents;
mod xray;

use serde_json::{json, Value};
use std::ffi::{c_char, CStr, CString};
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::OnceLock;
use stremio_mobile::app;

pub(crate) fn runtime() -> &'static tokio::runtime::Runtime {
    &app::env::TOKIO
}

static LISTENER: OnceLock<extern "C" fn(*const c_char)> = OnceLock::new();

/// Tells the interface something it did not wait for, on any thread.
fn emit(name: &str, args: Value) {
    if let Some(listener) = LISTENER.get() {
        let text = CString::new(json!({ "name": name, "args": args }).to_string().replace('\0', "")).unwrap_or_default();
        listener(text.as_ptr());
    }
}

/// The film being played: work for another one stops by itself.
static PLAYING: AtomicU64 = AtomicU64::new(0);

fn playing(film: u64) -> bool {
    PLAYING.load(Ordering::SeqCst) == film
}

fn text(args: &Value, name: &str) -> String {
    args[name].as_str().unwrap_or_default().to_owned()
}

fn strings(value: &Value) -> Vec<String> {
    value.as_array().into_iter().flatten().filter_map(|s| s.as_str().map(str::to_owned)).collect()
}

/// The same media, read by the app itself and not by its player: the torrent
/// server then does not take it for the playing position.
fn own(media: &str) -> String {
    if media.contains("://127.0.0.1") {
        format!("{media}{}own=1", if media.contains('?') { '&' } else { '?' })
    } else {
        media.to_owned()
    }
}

type Answer = Result<Value, String>;

fn done(result: Result<(), String>) -> Answer {
    result.map(|()| Value::Null)
}

fn answer(name: &str, args: &Value) -> Answer {
    match name {
        "start" => start(args),
        "revive" => done(runtime().block_on(torrents::revive()).map_err(|e| format!("{e:#}"))),
        "dispatch" => done(app::runtime::dispatch(&args.to_string())),
        "state" => {
            let state = app::runtime::state(&text(args, "field"))?;
            serde_json::from_str(&state).map_err(|e| e.to_string())
        }
        "play" => done(app::runtime::play(number(args, "group") as usize, number(args, "index") as usize)),
        "play_next" => done(app::runtime::play_next()),
        "install_addon" => done(app::runtime::install_addon(&text(args, "url"))),
        "remove_addon" => done(app::runtime::remove_addon(&text(args, "url"))),
        "disable_addons" => {
            app::env::set_disabled_addons(&strings(&args["urls"]));
            Ok(Value::Null)
        }
        "seeders" => {
            let counted = app::env::TOKIO.block_on(app::seeders::now(&strings(&args["hashes"])));
            Ok(json!(counted))
        }
        "audio_flags" => {
            let (id, texts) = (text(args, "id"), strings(&args["texts"]));
            Ok(json!(app::env::TOKIO.block_on(app::languages_heard::flags_of(&id, &texts))))
        }
        "franchise" => {
            let (id, portuguese) = (text(args, "id"), text(args, "language").starts_with("pt"));
            Ok(Value::Array(app::env::TOKIO.block_on(app::franchise::of(&id, portuguese))))
        }
        "failing_addons" => Ok(json!(app::env::failing_addons())),
        "companion" => {
            companion::set_url(&text(args, "url"));
            Ok(Value::Null)
        }
        "language" => {
            let code = text(args, "code");
            Ok(json!({ "key": languages::key(&code), "name": languages::name(&code) }))
        }
        "playing" => {
            PLAYING.store(number(args, "film"), Ordering::SeqCst);
            scenes::close();
            Ok(Value::Null)
        }
        "position" => {
            intro::playing_at(args["seconds"].as_f64().unwrap_or(0.0), args["roomy"].as_bool().unwrap_or(false));
            Ok(Value::Null)
        }
        "scene" => scene(args),
        "scene_wanted" => {
            scenes::want(number(args, "id"));
            Ok(Value::Null)
        }
        "subtitles" => {
            find_subtitles(args);
            Ok(Value::Null)
        }
        "intro" => {
            find_intro(args);
            Ok(Value::Null)
        }
        "segments" => {
            find_segments(args);
            Ok(Value::Null)
        }
        "mark" => {
            let (episode, kind) = (text(args, "episode"), text(args, "kind"));
            let (start, end) = (args["start"].as_f64().unwrap_or(0.0), args["end"].as_f64().unwrap_or(0.0));
            segments::save_mark(&episode, &kind, (end > start).then_some((start, end)));
            if kind == "intro" && end > start {
                intro::mark(&episode, start, end);
            }
            Ok(Value::Null)
        }
        "cast" => cast(args),
        "faces" => who(args),
        other => Err(format!("unknown call: {other}")),
    }
}

fn number(args: &Value, name: &str) -> u64 {
    args[name].as_u64().unwrap_or(0)
}

fn start(args: &Value) -> Answer {
    let data = PathBuf::from(text(args, "data"));
    let cache = PathBuf::from(text(args, "cache"));
    settings::set_dirs(data.clone(), cache.clone());
    app::runtime::set_listener(|event| {
        if let Ok(Value::Object(event)) = serde_json::from_str::<Value>(&event) {
            emit(event["name"].as_str().unwrap_or_default(), event.get("args").cloned().unwrap_or(Value::Null));
        }
    });
    // Before the core, which asks the server for its settings at once.
    if let Err(e) = runtime().block_on(torrents::start(cache.join("torrents"))) {
        settings::log(format!("[torrent] not started: {e:#}"));
    }
    done(app::runtime::init(data.join("core")))
}

/// {media, at (s), exact, id} -> {path, time}: the picture as a file, which the
/// interface deletes; null when a newer one was asked for.
fn scene(args: &Value) -> Answer {
    let id = number(args, "id");
    let found = scenes::picture(&own(&text(args, "media")), args["at"].as_f64().unwrap_or(0.0), args["exact"].as_bool().unwrap_or(false), id);
    let Some((picture, time)) = found else { return Ok(Value::Null) };
    let dir = settings::cache_dir().join("scenes");
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    let path = dir.join(format!("{id}.jpg"));
    picture.save(&path).map_err(|e| e.to_string())?;
    Ok(json!({ "path": path.to_string_lossy(), "time": time }))
}

// ---- Subtitles ----

struct Film {
    id: u64,
    checker: subtitles::Checker,
}

static SUBTITLES: tokio::sync::Mutex<Option<Film>> = tokio::sync::Mutex::const_new(None);

/// {film, media, duration, position (ms), audio, prefer, candidates: [{id,
/// lang, url, origin}]}: those that fit the voices come as "Subtitles" events,
/// the preferred language first. Asked again as more addons answer.
fn find_subtitles(args: &Value) {
    let film = number(args, "film");
    let media = own(&text(args, "media"));
    let (duration, position) = (number(args, "duration") as i64, number(args, "position") as i64);
    let audio = args["audio"].as_i64();
    let prefer = languages::key(&text(args, "prefer"));
    let candidates: Vec<subtitles::Candidate> = args["candidates"]
        .as_array()
        .into_iter()
        .flatten()
        .map(|c| subtitles::Candidate { id: text(c, "id"), lang: text(c, "lang"), url: text(c, "url"), origin: text(c, "origin") })
        .filter(|c| !c.url.is_empty())
        .collect();
    runtime().spawn(async move {
        let mut current = SUBTITLES.lock().await;
        if !playing(film) || candidates.is_empty() {
            return;
        }
        let dir = settings::cache_dir().join("subtitles").join(film.to_string());
        if current.as_ref().is_none_or(|f| f.id != film) {
            *current = None;
            let _ = std::fs::remove_dir_all(settings::cache_dir().join("subtitles"));
            let begun = std::time::Instant::now();
            let texts = subtitles::anchor_texts(&candidates).await;
            let sound = dir.join("sound");
            let heard = tokio::task::spawn_blocking(move || {
                let stale = move || !playing(film);
                subtitles::listen(&media, duration, position, &texts, audio, &sound, &stale)
                    .or_else(|| (!stale()).then(|| subtitles::local_speech(&media, duration, audio, &sound, &stale)).flatten())
            })
            .await
            .ok()
            .flatten();
            let Some(windows) = heard.filter(|_| playing(film)) else {
                emit("Subtitles", json!({ "film": film, "list": [], "done": true }));
                return;
            };
            settings::log(format!("[subtitles] voices in {} stretches, {:.1} s", windows.len(), begun.elapsed().as_secs_f32()));
            *current = Some(Film { id: film, checker: subtitles::Checker::new(subtitles::Alignment::new(duration, windows), dir) });
        }
        let Some(ready) = current.as_mut() else { return };
        let (first, _): (Vec<_>, Vec<_>) = candidates.iter().cloned().partition(|c| languages::key(&c.lang) == prefer);
        for (batch, last) in [(first, false), (candidates, true)] {
            if batch.is_empty() {
                continue;
            }
            let fits = ready.checker.check(&batch).await;
            if !playing(film) {
                return;
            }
            let list: Vec<Value> = fits
                .iter()
                .map(|s| json!({ "lang": s.lang, "language": languages::name(&s.lang), "origin": s.origin, "path": s.path.to_string_lossy(), "score": s.score }))
                .collect();
            emit("Subtitles", json!({ "film": film, "list": list, "done": last }));
        }
    });
}

// ---- Intros ----

fn segment(s: &segments::Segment) -> Value {
    json!({ "kind": s.kind, "start": s.start, "end": s.end })
}

/// {film, episode, media, duration (ms), audio}: "Intro" events, from the sound.
fn find_intro(args: &Value) {
    let film = number(args, "film");
    let (episode, media) = (text(args, "episode"), own(&text(args, "media")));
    let (duration, audio) = (args["duration"].as_f64().unwrap_or(0.0), args["audio"].as_i64());
    let dir = settings::cache_dir().join("intro");
    std::thread::spawn(move || {
        intro::listen(&episode, &media, duration, audio, &dir, &move || !playing(film), |found| {
            emit("Intro", json!({ "film": film, "segment": segment(&found) }));
        });
    });
}

/// {film, episode, duration (ms), media}: "Segments" events, own marks first.
fn find_segments(args: &Value) {
    let film = number(args, "film");
    let (episode, media) = (text(args, "episode"), text(args, "media"));
    let duration = args["duration"].as_f64().unwrap_or(0.0);
    // The service on a PC cannot read this phone's own address.
    let media = (!media.contains("://127.0.0.1")).then_some(media);
    runtime().spawn(async move {
        let mine = segments::local_marks(&episode);
        segments::remote(episode, duration, media, |known, _| {
            let all = segments::merge(&[&mine, &known]);
            emit("Segments", json!({ "film": film, "list": all.iter().map(segment).collect::<Vec<_>>() }));
        })
        .await;
    });
}

// ---- X-Ray ----

/// {type, imdb, video, name, billing, dubbed, voices}: the cast; `voices` for
/// an animation, whose Brazilian dub is looked for too. The faces are learnt
/// meanwhile, ahead of the first pause.
fn cast(args: &Value) -> Answer {
    let (kind, imdb, video) = (text(args, "type"), text(args, "imdb"), text(args, "video"));
    let dubbed = args["dubbed"].as_bool().unwrap_or(false);
    let voices = args["voices"].as_bool().unwrap_or(false);
    let list = runtime().block_on(async {
        let list = xray::cast(&kind, &imdb, Some(&video), &strings(&args["billing"]), dubbed).await;
        if !(voices && dubbed) {
            return list;
        }
        let roles = xray::dubbing(&imdb, &text(args, "name"), &kind).await;
        xray::with_dubbing(list, &roles)
    });
    if !voices {
        let people = list.clone();
        runtime().spawn(async move { faces::learn(&people).await });
    }
    serde_json::to_value(list).map_err(|e| e.to_string())
}

/// {media, at (s), id, cast}: indexes into the cast of who is in the scene.
fn who(args: &Value) -> Answer {
    let cast: Vec<xray::Member> = serde_json::from_value(args["cast"].clone()).map_err(|e| e.to_string())?;
    let found = scenes::picture(&own(&text(args, "media")), args["at"].as_f64().unwrap_or(0.0), true, number(args, "id"));
    let Some((picture, _)) = found else { return Ok(Value::Null) };
    Ok(json!(runtime().block_on(faces::on_screen(picture.into(), &cast))))
}

// ---- C ----

/// Where events go: `on_event` gets a JSON text that lives only during the call.
#[no_mangle]
pub extern "C" fn sf_listen(on_event: extern "C" fn(*const c_char)) {
    let _ = LISTENER.set(on_event);
}

/// Answers `name` with `args` (JSON). Blocks: never on the main thread, unless
/// it is quick. The result goes back through `sf_free`.
#[no_mangle]
pub extern "C" fn sf_call(name: *const c_char, args: *const c_char) -> *mut c_char {
    let read = |value: *const c_char| match value.is_null() {
        true => String::new(),
        // SAFETY: the caller passes a NUL-terminated string.
        false => unsafe { CStr::from_ptr(value) }.to_string_lossy().into_owned(),
    };
    let (name, args) = (read(name), read(args));
    let result = std::panic::catch_unwind(|| {
        let args = serde_json::from_str(&args).unwrap_or(Value::Null);
        answer(&name, &args)
    })
    .unwrap_or_else(|_| Err(format!("{name}: internal error")));
    let result = match result {
        Ok(value) => json!({ "ok": value }),
        Err(reason) => json!({ "error": reason }),
    };
    CString::new(result.to_string().replace('\0', "")).unwrap_or_default().into_raw()
}

#[no_mangle]
pub extern "C" fn sf_free(value: *mut c_char) {
    if !value.is_null() {
        // SAFETY: a string made by `sf_call`, freed once.
        drop(unsafe { CString::from_raw(value) });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn call(name: &str, args: Value) -> Value {
        let (name, args) = (CString::new(name).unwrap(), CString::new(args.to_string()).unwrap());
        let result = sf_call(name.as_ptr(), args.as_ptr());
        let value = serde_json::from_str(unsafe { CStr::from_ptr(result) }.to_str().unwrap()).unwrap();
        sf_free(result);
        value
    }

    #[test]
    fn starts_and_answers() {
        let dir = std::env::temp_dir().join("stremio-ios-test");
        let _ = std::fs::remove_dir_all(&dir);
        let started = call("start", json!({ "data": dir.join("data"), "cache": dir.join("cache") }));
        assert_eq!(started, json!({ "ok": null }));
        assert_eq!(call("state", json!({ "field": "ctx" }))["ok"]["user"], Value::Null);
        assert_eq!(call("revive", Value::Null), json!({ "ok": null }));
        assert!(call("dispatch", json!({ "field": null, "action": { "action": "Nothing" } }))["error"].is_string());
        assert!(call("nothing", Value::Null)["error"].is_string());
        // The core finds the phone's own server where it looks first.
        let up = runtime().block_on(companion::get_json("http://127.0.0.1:11470/settings", 5)).unwrap();
        assert_eq!(up["baseUrl"], "http://127.0.0.1:11470");
    }

    #[test]
    fn own_reader() {
        assert_eq!(own("http://127.0.0.1:11470/a/1"), "http://127.0.0.1:11470/a/1?own=1");
        assert_eq!(own("http://127.0.0.1:11470/a/1?tr=x"), "http://127.0.0.1:11470/a/1?tr=x&own=1");
        assert_eq!(own("https://host/film.mkv"), "https://host/film.mkv");
    }
}
