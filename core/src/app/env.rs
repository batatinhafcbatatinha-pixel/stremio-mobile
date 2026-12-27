//! `Env` for stremio-core on the phone: HTTP with reqwest, storage as JSON
//! files in the app's data folder, futures on a tokio runtime.

use std::collections::BTreeSet;
use std::future::Future;
use std::path::PathBuf;
use std::sync::{LazyLock, OnceLock, RwLock};
use std::time::{Duration, Instant};

use chrono::{DateTime, Utc};
use futures::future::BoxFuture;
use futures::{FutureExt, TryFutureExt};
use http::{Method, Request};
use serde::{Deserialize, Serialize};
use stremio_core::models::ctx::Ctx;
use stremio_core::models::streaming_server::StreamingServer;
use stremio_core::runtime::{Env, EnvError, EnvFutureExt, TryEnvFuture};
use stremio_core::types::remote_config::ClientInfo;
use tokio::sync::mpsc;

pub const APP_VERSION: &str = env!("CARGO_PKG_VERSION");

static STORAGE_DIR: OnceLock<PathBuf> = OnceLock::new();

pub static TOKIO: LazyLock<tokio::runtime::Runtime> = LazyLock::new(|| {
    tokio::runtime::Builder::new_multi_thread()
        .worker_threads(4)
        .thread_name("core")
        .enable_all()
        .build()
        .expect("tokio runtime")
});

pub(super) static HTTP: LazyLock<reqwest::Client> = LazyLock::new(|| {
    reqwest::Client::builder()
        .user_agent(concat!("StremioFork/", env!("CARGO_PKG_VERSION")))
        .connect_timeout(std::time::Duration::from_secs(15))
        .timeout(std::time::Duration::from_secs(30))
        .build()
        .expect("http client")
});

/// Futures that must run one after another (storage writes): one queue, one task.
static SEQUENTIAL: LazyLock<mpsc::UnboundedSender<BoxFuture<'static, ()>>> = LazyLock::new(|| {
    let (tx, mut rx) = mpsc::unbounded_channel::<BoxFuture<'static, ()>>();
    TOKIO.spawn(async move {
        while let Some(future) = rx.recv().await {
            future.await;
        }
    });
    tx
});

/// Addons the person turned off: they stay in the account, but nothing is
/// asked of them. Each is its address up to the slash before manifest.json.
static DISABLED_ADDONS: RwLock<Vec<String>> = RwLock::new(Vec::new());

/// `transport_urls`: the manifest addresses of the addons turned off.
pub fn set_disabled_addons(transport_urls: &[String]) {
    let bases = transport_urls
        .iter()
        .filter_map(|url| url.strip_suffix("manifest.json"))
        .filter(|base| base.ends_with('/'))
        .map(str::to_owned)
        .collect();
    if let Ok(mut disabled) = DISABLED_ADDONS.write() {
        *disabled = bases;
    }
}

/// Whether `url` is asked of an addon turned off (its manifest still loads).
fn is_disabled(url: &str) -> bool {
    !url.ends_with("/manifest.json")
        && DISABLED_ADDONS.read().is_ok_and(|bases| bases.iter().any(|base| url.starts_with(base.as_str())))
}

/// Whether the addon at `base` (its manifest's address) is turned off: what it
/// answered before that is hidden too.
pub fn is_addon_disabled(base: &str) -> bool {
    let base = base.trim_end_matches("manifest.json");
    DISABLED_ADDONS.read().is_ok_and(|bases| bases.iter().any(|disabled| disabled == base))
}

/// Addons that did not answer the last time the app asked them for something
/// (addresses as in DISABLED_ADDONS). Nothing is asked just to find out; kept
/// in the storage, so the addons screen shows it the next time it opens.
static FAILING_ADDONS: LazyLock<RwLock<BTreeSet<String>>> =
    LazyLock::new(|| RwLock::new(read_storage(FAILING_KEY).ok().flatten().unwrap_or_default()));
const FAILING_KEY: &str = "addons_failing";

/// When anything last answered: an addon that gives no answer is to blame only
/// if something else did lately, otherwise it is the connection that is down.
static ANSWERED_AT: RwLock<Option<Instant>> = RwLock::new(None);
const ONLINE: Duration = Duration::from_secs(5 * 60);

/// The manifest addresses of the addons that are not working.
pub fn failing_addons() -> Vec<String> {
    FAILING_ADDONS.read().map(|bases| bases.iter().map(|base| format!("{base}manifest.json")).collect()).unwrap_or_default()
}

/// The addon a request is for, as in DISABLED_ADDONS.
fn addon_base(url: &str) -> Option<&str> {
    let path = url.split('?').next()?;
    let resource = ["/addon_catalog/", "/catalog/", "/meta/", "/stream/", "/subtitles/"].iter().filter_map(|r| path.rfind(r)).max()?;
    path.ends_with(".json").then(|| &path[..=resource])
}

/// Whether an addon that answered this works; None when it does not tell (404
/// is how some say they have nothing for a title). A web page is not an addon.
fn works(status: u16, content_type: &str) -> Option<bool> {
    match status {
        _ if content_type.contains("html") => Some(false),
        404 => None,
        _ => Some(status < 400),
    }
}

/// Keeps how an addon answered; `answer` is None when nothing came.
fn addon_answered(base: Option<&str>, answer: Option<Option<bool>>) {
    let ok = match answer {
        Some(ok) => {
            if let Ok(mut at) = ANSWERED_AT.write() {
                *at = Some(Instant::now());
            }
            ok
        }
        None => ANSWERED_AT.read().is_ok_and(|at| at.is_some_and(|at| at.elapsed() < ONLINE)).then_some(false),
    };
    let (Some(base), Some(ok)) = (base, ok) else { return };
    let Ok(mut failing) = FAILING_ADDONS.write() else { return };
    if if ok { failing.remove(base) } else { failing.insert(base.to_owned()) } {
        let _ = write_storage(FAILING_KEY, serde_json::to_string(&*failing).ok());
    }
}

/// Port of an addon on the home network that a personal build answers on the
/// phone itself (`LOCAL_ADDON_PORT` when compiling; none in the releases).
const LOCAL_ADDON_PORT: Option<&str> = option_env!("LOCAL_ADDON_PORT");

/// The same address on this phone, for the addon at `port` of the home network.
fn on_this_phone(url: &str, port: Option<&str>) -> Option<String> {
    let rest = url.strip_prefix("http://192.168.")?;
    let (host, path) = rest.split_once('/')?;
    let (_, asked) = host.split_once(':')?;
    (Some(asked) == port && path.contains("stream/")).then(|| format!("http://127.0.0.1:{asked}/{path}"))
}

pub struct AndroidEnv;

impl AndroidEnv {
    /// Sets the folder for the storage (once, before the runtime starts).
    pub fn set_storage_dir(dir: PathBuf) {
        let _ = std::fs::create_dir_all(&dir);
        let _ = STORAGE_DIR.set(dir);
    }

    fn storage_path(key: &str) -> Result<PathBuf, EnvError> {
        let dir = STORAGE_DIR
            .get()
            .ok_or_else(|| EnvError::StorageUnavailable)?;
        let name: String = key
            .chars()
            .map(|c| if c.is_ascii_alphanumeric() || c == '_' || c == '-' { c } else { '_' })
            .collect();
        Ok(dir.join(format!("{name}.json")))
    }
}

fn read_storage<T: for<'de> Deserialize<'de>>(key: &str) -> Result<Option<T>, EnvError> {
    let path = AndroidEnv::storage_path(key)?;
    match std::fs::read(&path) {
        Ok(bytes) => serde_json::from_slice(&bytes).map(Some).map_err(EnvError::from),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(None),
        Err(e) => Err(EnvError::StorageReadError(e.to_string())),
    }
}

fn write_storage(key: &str, json: Option<String>) -> Result<(), EnvError> {
    let path = AndroidEnv::storage_path(key)?;
    let result = match json {
        Some(json) => {
            // Write to a temporary file and rename it: a crash never leaves half a file.
            let tmp = path.with_extension("json.tmp");
            std::fs::write(&tmp, json).and_then(|_| std::fs::rename(&tmp, &path))
        }
        None => match std::fs::remove_file(&path) {
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
            other => other,
        },
    };
    result.map_err(|e| EnvError::StorageWriteError(e.to_string()))
}

impl Env for AndroidEnv {
    fn fetch<IN, OUT>(request: Request<IN>) -> TryEnvFuture<OUT>
    where
        IN: Serialize + Send + 'static,
        OUT: for<'de> Deserialize<'de> + Send + 'static,
    {
        let (parts, body) = request.into_parts();
        let body = match serde_json::to_string(&body) {
            Ok(body) if body != "null" && parts.method != Method::GET => Some(body),
            _ => None,
        };
        let url = parts.uri.to_string();
        if is_disabled(&url) {
            return futures::future::err(EnvError::Fetch("addon turned off".to_owned())).boxed_env();
        }
        let asked = addon_base(&url).map(str::to_owned);
        let url = on_this_phone(&url, LOCAL_ADDON_PORT).unwrap_or(url);
        let method = reqwest::Method::from_bytes(parts.method.as_str().as_bytes()).unwrap_or(reqwest::Method::GET);
        let mut builder = HTTP.request(method, &url);
        for (name, value) in parts.headers.iter() {
            builder = builder.header(name.as_str(), value.as_bytes());
        }
        if let Some(body) = body {
            builder = builder.header("content-type", "application/json").body(body);
        }
        let future = async move {
            let response = builder.send().await.map_err(|e| {
                addon_answered(asked.as_deref(), None);
                EnvError::Fetch(e.to_string())
            })?;
            let status = response.status().as_u16();
            let content_type = response.headers().get("content-type").and_then(|v| v.to_str().ok()).unwrap_or_default();
            addon_answered(asked.as_deref(), Some(works(status, content_type)));
            let bytes = response.bytes().await.map_err(|e| EnvError::Fetch(e.to_string()))?;
            let parsed = serde_json::from_slice::<OUT>(&bytes);
            if ![200, 201].contains(&status) {
                return parsed.map_err(|_| EnvError::Fetch(format!("Unexpected HTTP status code {status}")));
            }
            parsed.map_err(|e| EnvError::Fetch(e.to_string()))
        };
        // reqwest needs a tokio reactor: run the request there, whoever polls it.
        TOKIO
            .spawn(future)
            .map(|joined| joined.unwrap_or_else(|e| Err(EnvError::Fetch(e.to_string()))))
            .boxed_env()
    }

    fn get_storage<T>(key: &str) -> TryEnvFuture<Option<T>>
    where
        T: for<'de> Deserialize<'de> + Send + 'static,
    {
        futures::future::ready(read_storage(key)).boxed_env()
    }

    fn set_storage<T: Serialize>(key: &str, value: Option<&T>) -> TryEnvFuture<()> {
        // Serialize now (the value is borrowed); write on the blocking pool.
        let key = key.to_owned();
        let json = match value.map(serde_json::to_string).transpose() {
            Ok(json) => json,
            Err(e) => return futures::future::err(EnvError::from(e)).boxed_env(),
        };
        TOKIO
            .spawn_blocking(move || write_storage(&key, json))
            .map(|joined| joined.unwrap_or_else(|e| Err(EnvError::StorageWriteError(e.to_string()))))
            .boxed_env()
    }

    fn exec_concurrent<F: Future<Output = ()> + Send + 'static>(future: F) {
        TOKIO.spawn(future);
    }

    fn exec_sequential<F: Future<Output = ()> + Send + 'static>(future: F) {
        let _ = SEQUENTIAL.send(future.boxed());
    }

    fn now() -> DateTime<Utc> {
        Utc::now()
    }

    fn flush_analytics() -> futures::future::BoxFuture<'static, ()> {
        futures::future::ready(()).boxed()
    }

    fn client_info() -> ClientInfo {
        ClientInfo {
            platform: "android".to_owned(),
            os: Some("android".to_owned()),
            app_version: Some(APP_VERSION.to_owned()),
            shell_version: None,
            installation_id: None,
            notification_templates: vec![],
        }
    }

    fn analytics_context(_: &Ctx, _: &StreamingServer, _: &str) -> serde_json::Value {
        serde_json::Value::Null
    }

    #[cfg(debug_assertions)]
    fn log(message: String) {
        crate::app::log(&message);
    }
}

/// Runs the storage schema migrations (as the web does at start).
pub fn init() -> TryEnvFuture<()> {
    AndroidEnv::migrate_storage_schema().map_ok(|_| ()).boxed_env()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_personal_addon_is_asked_on_the_phone() {
        let url = "http://192.168.15.5:7000/stream/movie/tt1.json";
        assert_eq!(on_this_phone(url, Some("7000")).as_deref(), Some("http://127.0.0.1:7000/stream/movie/tt1.json"));
        assert_eq!(on_this_phone(url, None), None);
        assert_eq!(on_this_phone(url, Some("7001")), None);
        assert_eq!(on_this_phone("https://a.example/stream/movie/tt1.json", Some("7000")), None);
    }

    #[test]
    fn an_addon_that_does_not_answer_is_marked_until_it_does() {
        let base = addon_base("https://a.example/stream/x/stream/movie/tt1.json?a=/meta/b.json");
        assert_eq!(base, Some("https://a.example/stream/x/"));
        assert_eq!(addon_base("https://a.example/manifest.json"), None);
        assert_eq!(addon_base("https://api.example/meta/x"), None);
        let marked = || failing_addons().contains(&"https://a.example/stream/x/manifest.json".to_owned());
        // Nothing has answered yet: it may be the connection.
        addon_answered(base, None);
        assert!(!marked());
        addon_answered(None, Some(works(200, "application/json")));
        addon_answered(base, None);
        assert!(marked());
        addon_answered(base, Some(works(404, "application/json")));
        assert!(marked());
        addon_answered(base, Some(works(200, "application/json")));
        assert!(!marked());
        addon_answered(base, Some(works(200, "text/html; charset=utf-8")));
        assert!(marked());
        addon_answered(base, Some(works(200, "")));
        addon_answered(base, Some(works(503, "")));
        assert!(marked());
    }

    #[test]
    fn an_addon_turned_off_is_not_asked() {
        set_disabled_addons(&["https://a.example/sort=x%7Cy/manifest.json".to_owned(), "nonsense".to_owned()]);
        assert!(is_disabled("https://a.example/sort=x%7Cy/stream/movie/tt1.json"));
        assert!(!is_disabled("https://a.example/sort=x%7Cy/manifest.json"));
        // The same addon with other options is another addon.
        assert!(!is_disabled("https://a.example/sort=z/stream/movie/tt1.json"));
        set_disabled_addons(&[]);
        assert!(!is_disabled("https://a.example/sort=x%7Cy/stream/movie/tt1.json"));
    }
}
