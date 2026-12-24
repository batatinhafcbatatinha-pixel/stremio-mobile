//! The optional service on a PC (stremio-subgen): dubs, marks and faces of
//! other devices. Everything here works without it.

use serde_json::Value;
use std::sync::RwLock;
use std::time::Duration;

static URL: RwLock<Option<String>> = RwLock::new(None);

pub fn set_url(url: &str) {
    let url = url.trim().trim_end_matches('/');
    *URL.write().unwrap() = (url.starts_with("http://") || url.starts_with("https://")).then(|| url.to_owned());
}

pub fn url() -> Option<String> {
    URL.read().unwrap().clone()
}

pub fn client(timeout: u64) -> reqwest::Client {
    reqwest::Client::builder().user_agent("stremio-fork").timeout(Duration::from_secs(timeout)).build().unwrap_or_default()
}

pub async fn get_json(url: &str, timeout: u64) -> Option<Value> {
    client(timeout).get(url).send().await.ok()?.error_for_status().ok()?.json().await.ok()
}

pub async fn post_json(url: &str, body: &Value, timeout: u64) -> Option<Value> {
    client(timeout).post(url).json(body).send().await.ok()?.error_for_status().ok()?.json().await.ok()
}

/// Percent-encodes a query value.
pub fn encode(value: &str) -> String {
    url::form_urlencoded::byte_serialize(value.as_bytes()).collect()
}
