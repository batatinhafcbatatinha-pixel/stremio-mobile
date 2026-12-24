//! Pictures of a film away from where it plays: the strip over the seek bar
//! (the key frame before a time, small) and the scene X-Ray looks at (the
//! exact one, large). One hidden player per film, opened at the first picture.

use crate::mpv::{Canvas, Mpv};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};

const SMALL: u32 = 320;
const LARGE: u32 = 1280;
/// A scene the viewer moved away from is given up after this long.
const PATIENCE: Duration = Duration::from_millis(1200);
const GIVE_UP: Duration = Duration::from_secs(20);
const TURN: Duration = Duration::from_millis(10);

struct Film {
    media: String,
    // Fields drop in order: the canvas goes before its player.
    canvas: Canvas,
    player: Mpv,
}

static FILM: Mutex<Option<Film>> = Mutex::new(None);
/// The picture wanted last: an older one stops being waited for.
static WANTED: AtomicU64 = AtomicU64::new(0);

/// `id` grows with each wish; also tells the picture being fetched to give way.
pub fn want(id: u64) {
    WANTED.fetch_max(id, Ordering::SeqCst);
}

pub fn close() {
    want(WANTED.load(Ordering::SeqCst) + 1);
    *FILM.lock().unwrap() = None;
}

fn wait(limit: Duration, stop: impl Fn(Duration) -> bool, mut done: impl FnMut() -> bool) -> bool {
    let begun = Instant::now();
    while !done() {
        if begun.elapsed() > limit || stop(begun.elapsed()) {
            return false;
        }
        std::thread::sleep(TURN);
    }
    true
}

impl Film {
    fn open(media: &str) -> Option<Film> {
        let player = Mpv::new(&[
            ("vo", "libmpv"),
            ("ao", "null"),
            ("aid", "no"),
            ("sid", "no"),
            // Copied back to memory, where the picture is scaled.
            ("hwdec", "auto-copy"),
            ("pause", "yes"),
            ("idle", "yes"),
            ("keep-open", "always"),
            ("cache", "yes"),
            ("demuxer-max-bytes", "8MiB"),
            ("demuxer-max-back-bytes", "1MiB"),
            ("demuxer-readahead-secs", "1"),
            ("vd-lavc-threads", "2"),
            ("terminal", "no"),
            ("config", "no"),
        ])
        .map_err(|e| crate::settings::log(format!("[scenes] {e}")))
        .ok()?;
        let canvas = Canvas::new(&player).map_err(|e| crate::settings::log(format!("[scenes] {e}"))).ok()?;
        player.command(&["loadfile", media, "replace"]);
        let film = Film { media: media.to_owned(), canvas, player };
        // The opening picture comes first: it must not pass for a scene.
        let shown = wait(GIVE_UP, |_| false, || film.canvas.fresh());
        (shown && film.draw(SMALL).is_some()).then_some(film)
    }

    fn draw(&self, width: u32) -> Option<image::RgbImage> {
        let (w, h) = (self.player.get_f64("dwidth")?, self.player.get_f64("dheight")?);
        let width = if w < width as f64 { ((w / 16.0) as u32 * 16).max(16) } else { width };
        let height = ((width as f64 * h / w / 2.0).round() as u32 * 2).max(2);
        self.canvas.draw(width, height)
    }

    fn picture(&self, at: f64, exact: bool, id: u64) -> Option<(image::RgbImage, f64)> {
        // What it still had to show is not the scene asked for.
        if self.canvas.fresh() {
            self.draw(SMALL);
        }
        self.player.command(&["seek", &format!("{at:.3}"), if exact { "absolute+exact" } else { "absolute+keyframes" }]);
        let given_up = |after: Duration| after > PATIENCE && WANTED.load(Ordering::SeqCst) != id;
        let arrived = wait(GIVE_UP, given_up, || self.canvas.fresh() && !self.player.get_flag("seeking").unwrap_or(true));
        if !arrived {
            return None;
        }
        let picture = self.draw(if exact { LARGE } else { SMALL })?;
        Some((picture, self.player.get_f64("time-pos").unwrap_or(at)))
    }
}

/// The picture at `at` seconds and the moment it shows; None when it did not
/// come or a newer one was asked for.
pub fn picture(media: &str, at: f64, exact: bool, id: u64) -> Option<(image::RgbImage, f64)> {
    want(id);
    let mut film = FILM.lock().unwrap();
    // Others were asked for while this one waited its turn.
    if WANTED.load(Ordering::SeqCst) != id {
        return None;
    }
    if film.as_ref().is_none_or(|f| f.media != media) {
        *film = None;
        *film = Film::open(media);
    }
    film.as_ref()?.picture(at, exact, id)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Ten seconds of red, then blue, with a key frame every second.
    #[test]
    fn pictures_of_a_film() {
        let path = std::env::temp_dir().join("scenes-test.mp4");
        let made = std::process::Command::new("ffmpeg")
            .args(["-y", "-v", "error", "-f", "lavfi", "-i", "color=red:s=640x360:d=10:r=10", "-f", "lavfi", "-i", "color=blue:s=640x360:d=10:r=10"])
            .args(["-filter_complex", "concat=n=2", "-g", "10", "-pix_fmt", "yuv420p"])
            .arg(&path)
            .status();
        if !made.is_ok_and(|s| s.success()) {
            eprintln!("no ffmpeg here: not tested");
            return;
        }
        let media = path.to_string_lossy();
        let (red, at) = picture(&media, 4.5, false, 1).expect("a scene");
        assert_eq!((red.width(), red.height()), (320, 180));
        assert!((3.9..4.6).contains(&at), "{at}");
        let p = red.get_pixel(160, 90).0;
        assert!(p[0] > 180 && p[2] < 80, "{p:?}");
        let (blue, at) = picture(&media, 15.3, true, 2).expect("the exact scene");
        assert_eq!(blue.width(), 640);
        assert!((at - 15.3).abs() < 0.15, "{at}");
        let p = blue.get_pixel(320, 180).0;
        assert!(p[2] > 180 && p[0] < 80, "{p:?}");
        close();
    }
}
