//! A first subtitle in place from little sound (stremio-tv,
//! src/player/subtitleSync/anchor.js). The players' own rule has each stretch
//! of speech vote alone, and three must agree; here all stretches are weighed
//! together, so fewer do (60 s of sound on three series instead of 90 to 180).
//! The other subtitles are then lined up with that one, text against text.

/// Speech in bins of 20 ms, from `start` ms of the video.
#[derive(Clone, Debug, PartialEq)]
pub struct Window {
    pub start: i64,
    pub speech: Vec<bool>,
}

/// When a caption shows: (start, end) in ms.
pub type Cue = (f64, f64);

const BIN: f64 = 20.0;
const RANGE: i64 = 150_000 / 20;
const STEP: i64 = 5;
const APART: i64 = 2000 / 20;
const SCALES: [f64; 7] = [1.0, 25.0 / 23.976, 23.976 / 25.0, 24.0 / 23.976, 23.976 / 24.0, 25.0 / 24.0, 24.0 / 25.0];
// Below these, subtitles of another episode got in too.
const MIN_CORRELATION: f64 = 0.42;
const MIN_MARGIN: f64 = 0.15;
const SURE_CORRELATION: f64 = 0.5;
const SURE_MARGIN: f64 = 0.2;
/// How alike two subtitles in place must be to speak for each other.
const MIN_ALIKE: f64 = 0.5;

struct Placed {
    cues: Vec<Cue>,
    correlation: f64,
    margin: f64,
}

fn correlation(both: f64, voice: f64, caption: f64, size: f64) -> f64 {
    let spread = (voice * caption * (size - voice) * (size - caption)).sqrt();
    if spread > 0.0 { (both * size - voice * caption) / spread } else { 0.0 }
}

/// Whether a caption shows in each of `size` bins from bin `start` on.
fn shown(cues: &[Cue], scale: f64, start: i64, size: usize) -> Vec<bool> {
    let mut bins = vec![false; size];
    for &(from, to) in cues {
        let from = ((from * scale / BIN).round() as i64 - start).clamp(0, size as i64) as usize;
        let to = ((to * scale / BIN).round() as i64 - start).clamp(0, size as i64) as usize;
        if from < to {
            bins[from..to].fill(true);
        }
    }
    bins
}

fn sums(bins: &[bool]) -> Vec<i32> {
    let mut total = 0;
    std::iter::once(0).chain(bins.iter().map(|&b| { total += i32::from(b); total })).collect()
}

fn runs(speech: &[bool]) -> Vec<(i64, i64)> {
    let mut found = Vec::new();
    let mut from = None;
    for i in 0..=speech.len() {
        match (speech.get(i).copied().unwrap_or(false), from) {
            (true, None) => from = Some(i as i64),
            (false, Some(start)) => {
                found.push((start, i as i64));
                from = None;
            }
            _ => {}
        }
    }
    found
}

/// The best place of the captions against all stretches at once.
fn place(cues: &[Cue], windows: &[Window]) -> Option<Placed> {
    let parts: Vec<_> = windows.iter().map(|w| ((w.start as f64 / BIN).round() as i64, w.speech.len() as i64, runs(&w.speech))).collect();
    let size: i64 = parts.iter().map(|p| p.1).sum();
    let voice: i64 = parts.iter().flat_map(|p| &p.2).map(|(a, b)| b - a).sum();
    if voice == 0 || voice == size {
        return None;
    }
    let mut best: Option<(f64, i64, f64, f64)> = None;
    for scale in SCALES {
        let pieces: Vec<Vec<i32>> = parts.iter().map(|p| sums(&shown(cues, scale, p.0 - RANGE, (p.1 + 2 * RANGE) as usize))).collect();
        let alike = |shift: i64| {
            let (mut both, mut caption) = (0, 0);
            for (part, sums) in parts.iter().zip(&pieces) {
                let at = |bin: i64| sums[(RANGE - shift + bin) as usize];
                both += part.2.iter().map(|&(a, b)| at(b) - at(a)).sum::<i32>();
                caption += at(part.1) - at(0);
            }
            correlation(both.into(), voice as f64, caption.into(), size as f64)
        };
        let coarse: Vec<(i64, f64)> = (-RANGE..=RANGE).step_by(STEP as usize).map(|shift| (shift, alike(shift))).collect();
        let mut top = (0, -1.0);
        for &(shift, value) in &coarse {
            if value > top.1 {
                top = (shift, value);
            }
        }
        // Little sound cannot tell close frame rates: the plain one stays
        // unless another fits clearly better.
        if best.is_some_and(|b| top.1 <= b.2 * 1.03) {
            continue;
        }
        let middle = top.0;
        let second = coarse.iter().filter(|(shift, _)| (shift - middle).abs() > APART).map(|c| c.1).fold(0.0, f64::max);
        for shift in (middle - STEP + 1).max(-RANGE)..(middle + STEP).min(RANGE) {
            let value = alike(shift);
            if value > top.1 {
                top = (shift, value);
            }
        }
        best = Some((scale, top.0, top.1, top.1 - second));
    }
    let (scale, shift, correlation, margin) = best.filter(|b| b.2 >= MIN_CORRELATION && b.3 >= MIN_MARGIN)?;
    let move_to = |ms: f64| ms * scale + shift as f64 * BIN;
    let cues = cues.iter().map(|c| (move_to(c.0), move_to(c.1))).filter(|c| c.1 > 0.0).map(|c| (c.0.max(0.0), c.1)).collect();
    Some(Placed { cues, correlation, margin })
}

/// Captions in place, as if they were speech heard all along the film.
fn heard_from(cues: &[Cue]) -> Vec<Window> {
    const MS: f64 = 60_000.0;
    let (first, last) = (cues[0].0, cues[cues.len() - 1].1);
    (0..16)
        .map(|i| {
            let start = (first + (last - first - MS) * f64::from(i) / 15.0).max(0.0).round();
            Window { start: start as i64, speech: shown(cues, 1.0, (start / BIN).round() as i64, (MS / BIN) as usize) }
        })
        .collect()
}

fn alike_in_place(cues: &[Cue], heard: &[Window]) -> f64 {
    let (mut both, mut voice, mut caption, mut size) = (0, 0, 0, 0);
    for window in heard {
        let mine = shown(cues, 1.0, (window.start as f64 / BIN).round() as i64, window.speech.len());
        for (&a, &b) in window.speech.iter().zip(&mine) {
            both += i32::from(a && b);
            voice += i32::from(a);
            caption += i32::from(b);
        }
        size += window.speech.len();
    }
    correlation(both.into(), voice.into(), caption.into(), size as f64)
}

/// From several subtitles (each in order) and the speech heard so far: what to
/// line the others up with, as if heard, or None when none is sure yet. The
/// one most others confirm wins: a film comes in versions with other cuts, and
/// the subtitles of the rare one fit well only for a while. With two stretches
/// a second subtitle has to say the same.
pub fn find(subtitles: &[Vec<Cue>], windows: &[Window], duration: i64) -> Option<Vec<Window>> {
    if windows.len() < 2 {
        return None;
    }
    let placed: Vec<Placed> = subtitles
        .iter()
        .filter(|cues| cues.len() >= 10)
        .filter_map(|cues| place(cues, windows))
        .filter(|p| p.cues.len() >= 10 && p.cues.iter().filter(|c| c.0 > duration as f64).count() < 3)
        .collect();
    let (best, heard, friends) = placed
        .iter()
        .enumerate()
        .map(|(i, p)| {
            let heard = heard_from(&p.cues);
            let friends = placed.iter().enumerate().filter(|(j, other)| *j != i && alike_in_place(&other.cues, &heard) >= MIN_ALIKE).count();
            (p, heard, friends)
        })
        .max_by(|a, b| a.2.cmp(&b.2).then(a.0.correlation.total_cmp(&b.0.correlation)))?;
    let sure = windows.len() > 2 || (best.correlation >= SURE_CORRELATION && best.margin >= SURE_MARGIN);
    (sure || friends > 0).then_some(heard)
}

/// The same in JSON, for Android (jni_api.rs says how).
pub fn find_json(input: &str) -> Option<String> {
    let input: serde_json::Value = serde_json::from_str(input).ok()?;
    let subtitles: Vec<Vec<Cue>> = input["subtitles"]
        .as_array()?
        .iter()
        .map(|s| {
            let times: Vec<f64> = s.as_array().into_iter().flatten().filter_map(|t| t.as_f64()).collect();
            times.chunks_exact(2).map(|c| (c[0], c[1])).collect()
        })
        .collect();
    let windows: Vec<Window> = input["windows"]
        .as_array()?
        .iter()
        .filter_map(|w| {
            let mut speech = vec![false; w["bins"].as_u64()? as usize];
            for run in w["runs"].as_array()? {
                let to = (run[1].as_u64()? as usize).min(speech.len());
                speech[(run[0].as_u64()? as usize).min(to)..to].fill(true);
            }
            Some(Window { start: w["start"].as_i64()?, speech })
        })
        .collect();
    let heard = find(&subtitles, &windows, input["duration"].as_i64()?)?;
    let heard: Vec<_> = heard.iter().map(|w| serde_json::json!({ "start": w.start, "bins": w.speech.len(), "runs": runs(&w.speech) })).collect();
    Some(serde_json::Value::from(heard).to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn talk(mut seed: u64) -> Vec<Cue> {
        let mut next = move || {
            seed = seed * 16807 % 2147483647;
            seed as f64 / 2147483647.0
        };
        let mut at = 5000.0;
        (0..500)
            .map(|_| {
                let start = at + 400.0 + next() * 5000.0;
                at = start + 700.0 + next() * 2500.0;
                (start, at)
            })
            .collect()
    }

    fn moved(cues: &[Cue], shift: f64) -> Vec<Cue> {
        cues.iter().map(|c| (c.0 + shift, c.1 + shift)).collect()
    }

    fn hear(cues: &[Cue], start: i64) -> Window {
        Window { start, speech: shown(cues, 1.0, start / 20, 1500) }
    }

    #[test]
    fn two_stretches_place_a_subtitle_and_refuse_another_episode() {
        let film = talk(7);
        let duration = film[499].1 as i64 + 60_000;
        let windows = [hear(&film, 300_000), hear(&film, 400_000)];
        let anchor = find(&[moved(&film, 8000.0), moved(&film, -3000.0)], &windows, duration).expect("placed");
        assert!(alike_in_place(&film, &anchor) > 0.95);
        assert!(find(&[talk(11), talk(23), talk(31)], &windows, duration).is_none());
        assert!(find(&[film], &windows[..1], duration).is_none());
    }
}
