//! Where the app keeps its files, and its log.

use std::path::PathBuf;
use std::sync::OnceLock;

static DATA: OnceLock<PathBuf> = OnceLock::new();
static CACHE: OnceLock<PathBuf> = OnceLock::new();

pub fn set_dirs(data: PathBuf, cache: PathBuf) {
    let _ = std::fs::create_dir_all(&data);
    let _ = std::fs::create_dir_all(&cache);
    let _ = DATA.set(data);
    let _ = CACHE.set(cache);
}

pub fn data_dir() -> PathBuf {
    DATA.get().cloned().unwrap_or_else(std::env::temp_dir)
}

pub fn cache_dir() -> PathBuf {
    CACHE.get().cloned().unwrap_or_else(std::env::temp_dir)
}

pub fn log(message: impl AsRef<str>) {
    eprintln!("{}", message.as_ref());
}
