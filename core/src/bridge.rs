//! The Windows shell's player protocol, for the Android app.
//!
//! The Web UI talks to the shell with JSON messages (`ShellVideo` in
//! stremio-video, `useShell` in stremio-web). Here they become actions the app
//! runs on mpv (`MPVLib`), and mpv's events become the messages the Web UI
//! expects. All the protocol knowledge stays in Rust; Kotlin only executes.

use serde_json::{json, Value};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;

pub const VERSION: &str = env!("CARGO_PKG_VERSION");

// MPVLib formats and events (libmpv's client.h numbers).
pub const FORMAT_STRING: i64 = 1;
pub const FORMAT_FLAG: i64 = 3;
pub const FORMAT_INT64: i64 = 4;
pub const FORMAT_DOUBLE: i64 = 5;
pub const EVENT_START_FILE: i64 = 6;
pub const EVENT_END_FILE: i64 = 7;
pub const EVENT_FILE_LOADED: i64 = 8;
pub const EVENT_PLAYBACK_RESTART: i64 = 21;

/// Properties mpv reports as JSON text.
const JSON_PROPS: [&str; 3] = ["track-list", "video-params", "metadata"];
/// Properties that only make sense on the desktop (window, renderer).
const DESKTOP_ONLY_PROPS: [&str; 6] = ["vo", "gpu-api", "osc", "input-default-bindings", "input-vo-keyboard", "audio-spdif"];

#[derive(Default)]
struct State {
    load_id: u64,
    loading: bool,
    loaded: bool,
    ready_sent: bool,
    /// The next end-of-file comes from our own stop or replace.
    stop_requested: bool,
}

static STATE: Mutex<State> = Mutex::new(State {
    load_id: 0,
    loading: false,
    loaded: false,
    ready_sent: false,
    stop_requested: false,
});

/// The app can show the video in a picture-in-picture window (the Linux
/// window shrinks, iOS hands the video to the system's floating player). The
/// Android app has its own native player with picture-in-picture instead.
static PICTURE_IN_PICTURE: AtomicBool = AtomicBool::new(false);

pub fn set_picture_in_picture(supported: bool) {
    PICTURE_IN_PICTURE.store(supported, Ordering::Relaxed);
}

/// For the Web UI: the window entered or left picture-in-picture.
pub fn pip_changed(on: bool) -> String {
    signal(json!(["win-pip-changed", { "pip": on }]))
}

fn signal(args: Value) -> String {
    json!({ "id": 1, "object": "transport", "type": 1, "args": args }).to_string()
}

fn send(message: String) -> Value {
    json!({ "op": "send", "message": message })
}

fn video_ready(load_id: u64, ready: bool) -> Value {
    send(signal(json!(["mpv-event-video-ready", { "loadId": load_id, "ready": ready }])))
}

fn handshake(streaming_server_url: &str) -> String {
    let property = |name: &str, value: &str| json!(["", name, "", value]);
    json!({
        "id": 0,
        "object": "transport",
        "type": 3,
        "data": { "transport": {
            "properties": [
                [],
                property("shellVersion", VERSION),
                property("gpuVideoProcessing", "false"),
                property("anime4k", "false"),
                property("cacheDirectoryPicker", "false"),
                property("streamingServerUrl", streaming_server_url),
                property("nativeInterfaceScale", "false"),
                property("nativeAssSubtitles", "true"),
                property(
                    "pictureInPicture",
                    if PICTURE_IN_PICTURE.load(Ordering::Relaxed) { "true" } else { "false" },
                ),
            ],
            "signals": [],
            "methods": [["onEvent", ""]],
        }},
    })
    .to_string()
}

/// mpv format to observe a property with (the same types as the Windows shell).
pub fn observe_format(name: &str) -> i64 {
    match name {
        "pause" | "paused-for-cache" | "seeking" | "eof-reached" | "keepaspect" | "sub-bold" => FORMAT_FLAG,
        "aid" | "vid" | "sid" => FORMAT_INT64,
        "time-pos" | "mute" | "volume" | "duration" | "sub-delay" | "sub-scale" | "cache-buffering-state"
        | "demuxer-cache-time" | "sub-pos" | "speed" | "panscan" => FORMAT_DOUBLE,
        _ => FORMAT_STRING,
    }
}

/// A property value as mpv's option parser reads it.
fn mpv_value(value: &Value) -> Option<String> {
    match value {
        Value::Bool(flag) => Some(if *flag { "yes" } else { "no" }.to_string()),
        Value::Number(number) => Some(number.to_string()),
        Value::String(text) => Some(text.clone()),
        _ => None,
    }
}

/// One message from the Web UI -> JSON array of actions for the app.
/// `streaming_server_url` is the address the Web UI should use (the proxy).
pub fn on_web_message(message: &str, streaming_server_url: &str) -> String {
    let actions = web_message_actions(message, streaming_server_url);
    Value::Array(actions).to_string()
}

fn web_message_actions(message: &str, streaming_server_url: &str) -> Vec<Value> {
    let Ok(request) = serde_json::from_str::<Value>(message) else {
        return vec![];
    };
    let args = request.get("args").and_then(Value::as_array);
    let method = args.and_then(|args| args.first()).and_then(Value::as_str);
    let params = args.and_then(|args| args.get(1)).cloned().unwrap_or(Value::Null);

    match method {
        None if request.get("id").and_then(Value::as_u64) == Some(0) => {
            vec![send(handshake(streaming_server_url))]
        }
        Some("mpv-observe-prop") => match params.as_str() {
            Some(name) => vec![json!({ "op": "observe", "name": name, "format": observe_format(name) })],
            None => vec![],
        },
        Some("mpv-set-prop") => {
            let (Some(name), Some(value)) = (params.get(0).and_then(Value::as_str), params.get(1)) else {
                return vec![];
            };
            if DESKTOP_ONLY_PROPS.contains(&name) {
                return vec![];
            }
            let Some(mut value) = mpv_value(value) else {
                return vec![];
            };
            // Hardware decoding with mpv's own renderer on Android.
            if name == "hwdec" && value != "no" {
                value = "mediacodec-copy".to_string();
            }
            vec![json!({ "op": "set", "name": name, "value": value })]
        }
        Some("mpv-command") => {
            let Some(command) = params.as_array() else {
                return vec![];
            };
            let command: Vec<String> = command.iter().filter_map(mpv_value).collect();
            command_actions(command)
        }
        Some("open-external") => params
            .as_str()
            .or_else(|| params.get("url").and_then(Value::as_str))
            .filter(|url| url.starts_with("http://") || url.starts_with("https://"))
            .map(|url| vec![json!({ "op": "open", "url": url })])
            .unwrap_or_default(),
        Some("win-set-visibility") => params
            .get("fullscreen")
            .and_then(Value::as_bool)
            .map(|on| vec![json!({ "op": "fullscreen", "on": on })])
            .unwrap_or_default(),
        Some("win-set-pip") => params
            .get("pip")
            .and_then(Value::as_bool)
            .map(|on| vec![json!({ "op": "pip", "on": on })])
            .unwrap_or_default(),
        Some("quit") => vec![json!({ "op": "quit" })],
        _ => vec![],
    }
}

fn command_actions(command: Vec<String>) -> Vec<Value> {
    let Some(name) = command.first() else {
        return vec![];
    };
    let mut actions = vec![];
    let mut state = STATE.lock().unwrap();
    match name.as_str() {
        "loadfile" => {
            if state.loading || state.loaded {
                state.stop_requested = true;
            }
            state.load_id += 1;
            state.loading = true;
            state.loaded = false;
            state.ready_sent = false;
            actions.push(video_ready(state.load_id, false));
        }
        "stop" => {
            if state.loading || state.loaded {
                state.stop_requested = true;
            }
            state.loading = false;
            state.loaded = false;
            state.ready_sent = false;
        }
        "sub-add" | "sub-remove" | "seek" | "cycle" | "set" | "add" => {}
        // Frame by frame: mpv steps one decoded frame, exact for any frame rate.
        "frame-step" | "frame-back-step" if command.len() == 1 => {}
        _ => return vec![],
    }
    actions.push(json!({ "op": "command", "args": command }));
    actions
}

/// A property change from mpv -> message for the Web UI (empty: nothing).
/// `kind` is "bool", "long", "double" or "string"; `value` its text.
pub fn on_mpv_property(name: &str, kind: &str, value: &str) -> String {
    let data = match kind {
        "bool" => Value::Bool(value == "true"),
        "long" => value.parse::<i64>().map(Value::from).unwrap_or(Value::Null),
        "double" => value
            .parse::<f64>()
            .ok()
            .and_then(serde_json::Number::from_f64)
            .map(Value::Number)
            .unwrap_or(Value::Null),
        "string" if JSON_PROPS.contains(&name) => serde_json::from_str(value).unwrap_or(Value::Null),
        "string" => Value::String(value.to_string()),
        _ => return String::new(),
    };
    if data.is_null() {
        return String::new();
    }
    signal(json!(["mpv-prop-change", { "name": name, "data": data }]))
}

/// An mpv event -> JSON array of messages for the Web UI.
pub fn on_mpv_event(event: i64) -> String {
    let mut messages = vec![];
    let mut state = STATE.lock().unwrap();
    match event {
        EVENT_FILE_LOADED => {
            state.loaded = true;
            state.loading = false;
        }
        EVENT_PLAYBACK_RESTART if state.loaded && !state.ready_sent => {
            state.ready_sent = true;
            messages.push(signal(json!(["mpv-event-video-ready", { "loadId": state.load_id, "ready": true }])));
        }
        EVENT_END_FILE => {
            if state.stop_requested {
                // Our own stop or the next file replacing this one.
                state.stop_requested = false;
                if !state.loading {
                    messages.push(signal(json!(["mpv-event-ended", { "reason": "stop" }])));
                }
            } else if state.loading && !state.loaded {
                state.loading = false;
                messages.push(signal(json!(["mpv-event-ended", {
                    "reason": "error",
                    "error": { "message": "The stream could not be opened", "critical": true },
                }])));
            } else if state.loaded {
                state.loaded = false;
                messages.push(signal(json!(["mpv-event-ended", { "reason": "eof" }])));
            }
        }
        _ => {}
    }
    Value::Array(messages.into_iter().map(Value::String).collect()).to_string()
}

#[cfg(test)]
pub(crate) fn reset() {
    *STATE.lock().unwrap() = State::default();
}

#[cfg(test)]
mod tests {
    use super::*;

    // The protocol keeps one global state, like the single player.
    static SERIAL: Mutex<()> = Mutex::new(());

    fn actions(message: &str) -> Vec<Value> {
        serde_json::from_str(&on_web_message(message, "http://127.0.0.1:11480/")).unwrap()
    }

    fn sent(action: &Value) -> Value {
        serde_json::from_str(action["message"].as_str().unwrap()).unwrap()
    }

    fn events(event: i64) -> Vec<Value> {
        let list: Vec<String> = serde_json::from_str(&on_mpv_event(event)).unwrap();
        list.iter().map(|m| serde_json::from_str(m).unwrap()).collect()
    }

    #[test]
    fn handshake_advertises_the_proxy_and_no_desktop_features() {
        let _serial = SERIAL.lock().unwrap();
        let reply = actions(r#"{"id":0,"type":3}"#);
        let handshake = sent(&reply[0]);
        assert_eq!(handshake["type"], 3);
        let properties = handshake["data"]["transport"]["properties"].as_array().unwrap();
        let find = |name: &str| properties.iter().find(|p| p[1] == name).map(|p| p[3].clone());
        assert_eq!(find("streamingServerUrl"), Some(json!("http://127.0.0.1:11480/")));
        assert_eq!(find("nativeAssSubtitles"), Some(json!("true")));
        assert_eq!(find("anime4k"), Some(json!("false")));
        assert_eq!(find("mpvConfig"), None);
        assert_eq!(find("pictureInPicture"), Some(json!("false")));
    }

    #[test]
    fn picture_in_picture() {
        let _serial = SERIAL.lock().unwrap();
        set_picture_in_picture(true);
        let reply = actions(r#"{"id":0,"type":3}"#);
        let properties = sent(&reply[0])["data"]["transport"]["properties"].clone();
        let advertised = properties.as_array().unwrap().iter().any(|p| p[1] == "pictureInPicture" && p[3] == "true");
        set_picture_in_picture(false);
        assert!(advertised);

        let on = actions(r#"{"id":0,"type":6,"args":["win-set-pip",{"pip":true}]}"#);
        assert_eq!(on, vec![json!({"op":"pip","on":true})]);
        let off = actions(r#"{"id":0,"type":6,"args":["win-set-pip",{"pip":false}]}"#);
        assert_eq!(off, vec![json!({"op":"pip","on":false})]);
        assert!(actions(r#"{"id":0,"type":6,"args":["win-set-pip",{}]}"#).is_empty());

        let changed: Value = serde_json::from_str(&pip_changed(true)).unwrap();
        assert_eq!(changed["args"], json!(["win-pip-changed", {"pip": true}]));
    }

    #[test]
    fn mini_player_margins_reach_mpv() {
        let _serial = SERIAL.lock().unwrap();
        let margin = actions(r#"{"id":0,"type":6,"args":["mpv-set-prop",["video-margin-ratio-left",0.72]]}"#);
        assert_eq!(margin[0], json!({"op":"set","name":"video-margin-ratio-left","value":"0.72"}));
        let subs = actions(r#"{"id":0,"type":6,"args":["mpv-set-prop",["sub-use-margins",false]]}"#);
        assert_eq!(subs[0], json!({"op":"set","name":"sub-use-margins","value":"no"}));
    }

    #[test]
    fn observe_and_set_props() {
        let _serial = SERIAL.lock().unwrap();
        let observe = actions(r#"{"id":0,"type":6,"args":["mpv-observe-prop","time-pos"]}"#);
        assert_eq!(observe[0], json!({"op":"observe","name":"time-pos","format":FORMAT_DOUBLE}));
        assert_eq!(observe_format("pause"), FORMAT_FLAG);
        assert_eq!(observe_format("track-list"), FORMAT_STRING);

        let pause = actions(r#"{"id":0,"type":6,"args":["mpv-set-prop",["pause",true]]}"#);
        assert_eq!(pause[0], json!({"op":"set","name":"pause","value":"yes"}));
        let seek = actions(r#"{"id":0,"type":6,"args":["mpv-set-prop",["time-pos",12.5]]}"#);
        assert_eq!(seek[0]["value"], "12.5");
        let hwdec = actions(r#"{"id":0,"type":6,"args":["mpv-set-prop",["hwdec","auto-copy"]]}"#);
        assert_eq!(hwdec[0]["value"], "mediacodec-copy");
        assert!(actions(r#"{"id":0,"type":6,"args":["mpv-set-prop",["vo","gpu-next"]]}"#).is_empty());
    }

    #[test]
    fn only_known_commands_reach_mpv() {
        let _serial = SERIAL.lock().unwrap();
        reset();
        assert!(actions(r#"{"id":0,"type":6,"args":["mpv-command",["run","sh"]]}"#).is_empty());
        assert!(actions(r#"{"id":0,"type":6,"args":["mpv-command",["frame-step","x"]]}"#).is_empty());
        let step = actions(r#"{"id":0,"type":6,"args":["mpv-command",["frame-back-step"]]}"#);
        assert_eq!(step, vec![json!({"op":"command","args":["frame-back-step"]})]);
        assert!(actions(r#"{"id":0,"type":6,"args":["open-external","file:///sdcard/x"]}"#).is_empty());
        let open = actions(r#"{"id":0,"type":6,"args":["open-external","https://www.imdb.com/title/tt1"]}"#);
        assert_eq!(open[0]["op"], "open");
    }

    #[test]
    fn playback_lifecycle() {
        let _serial = SERIAL.lock().unwrap();
        reset();
        let load = actions(r#"{"id":0,"type":6,"args":["mpv-command",["loadfile","http://127.0.0.1:11480/x/0","replace","start=+0"]]}"#);
        assert_eq!(sent(&load[0])["args"], json!(["mpv-event-video-ready", {"loadId": 1, "ready": false}]));
        assert_eq!(load[1], json!({"op":"command","args":["loadfile","http://127.0.0.1:11480/x/0","replace","start=+0"]}));

        assert!(events(EVENT_FILE_LOADED).is_empty());
        let ready = events(EVENT_PLAYBACK_RESTART);
        assert_eq!(ready[0]["args"], json!(["mpv-event-video-ready", {"loadId": 1, "ready": true}]));
        assert!(events(EVENT_PLAYBACK_RESTART).is_empty(), "ready only once per file");

        let ended = events(EVENT_END_FILE);
        assert_eq!(ended[0]["args"], json!(["mpv-event-ended", {"reason": "eof"}]));
    }

    #[test]
    fn a_stream_that_never_opens_is_an_error() {
        let _serial = SERIAL.lock().unwrap();
        reset();
        actions(r#"{"id":0,"type":6,"args":["mpv-command",["loadfile","http://bad"]]}"#);
        let ended = events(EVENT_END_FILE);
        assert_eq!(ended[0]["args"][1]["reason"], "error");
        assert_eq!(ended[0]["args"][1]["error"]["critical"], true);
    }

    #[test]
    fn replacing_a_file_is_not_an_ending() {
        let _serial = SERIAL.lock().unwrap();
        reset();
        actions(r#"{"id":0,"type":6,"args":["mpv-command",["loadfile","http://a"]]}"#);
        events(EVENT_FILE_LOADED);
        actions(r#"{"id":0,"type":6,"args":["mpv-command",["loadfile","http://b"]]}"#);
        assert!(events(EVENT_END_FILE).is_empty(), "the old file ends because of the new one");
        events(EVENT_FILE_LOADED);
        actions(r#"{"id":0,"type":6,"args":["mpv-command",["stop"]]}"#);
        assert_eq!(events(EVENT_END_FILE)[0]["args"][1]["reason"], "stop");
    }

    #[test]
    fn property_messages() {
        let _serial = SERIAL.lock().unwrap();
        let pause: Value = serde_json::from_str(&on_mpv_property("pause", "bool", "true")).unwrap();
        assert_eq!(pause["args"], json!(["mpv-prop-change", {"name": "pause", "data": true}]));
        let tracks: Value = serde_json::from_str(&on_mpv_property("track-list", "string", r#"[{"id":1}]"#)).unwrap();
        assert_eq!(tracks["args"][1]["data"], json!([{"id": 1}]));
        let version: Value = serde_json::from_str(&on_mpv_property("mpv-version", "string", "mpv 0.40")).unwrap();
        assert_eq!(version["args"][1]["data"], "mpv 0.40");
        assert_eq!(on_mpv_property("aid", "none", ""), "");
    }
}
