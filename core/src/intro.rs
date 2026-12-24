//! The opening music is the same in every episode of a season: the stretch two
//! episodes have in common is the intro. Port of the TV's (stremio-tv,
//! src/intro/fingerprint.js and introWorker.js): Haitsma-Kalker hashes, 32
//! bits every 64 ms.

/// Samples per second it hears.
pub const RATE: usize = 8000;
const FRAME: usize = 2048;
const HOP: usize = 512;
const HOP_SECONDS: f64 = HOP as f64 / RATE as f64;
/// How long one hash lasts, in ms.
pub const HASH_MS: f64 = HOP_SECONDS * 1000.0;
const BANDS: usize = 33;
const MIN_SECONDS: f64 = 12.0;
const MAX_SECONDS: f64 = 150.0;
/// Mean differing bits for "same audio"; unrelated is about 16.
const MATCH_BITS: u32 = 12;
const SMOOTH: usize = 32;
/// A few noisy seconds inside the theme.
const MAX_GAP: usize = (4.0 / HOP_SECONDS) as usize;
const MAX_SLIDE: i64 = 2;
/// Between two comparisons with another episode, in hashes (about 15 s).
const EVERY: usize = 230;
/// The theme may still be playing this near the end of what was heard.
const EDGE: usize = 80;
const LEAST: usize = (MIN_SECONDS / HOP_SECONDS) as usize;

struct Hasher {
    hann: Vec<f32>,
    cos: Vec<f32>,
    sin: Vec<f32>,
    edges: Vec<usize>,
    previous: Option<Vec<f32>>,
}

impl Hasher {
    fn new() -> Hasher {
        let turn = |i: usize, of: usize| 2.0 * std::f64::consts::PI * i as f64 / of as f64;
        Hasher {
            hann: (0..FRAME).map(|i| (0.5 - 0.5 * turn(i, FRAME - 1).cos()) as f32).collect(),
            cos: (0..FRAME / 2).map(|i| turn(i, FRAME).cos() as f32).collect(),
            sin: (0..FRAME / 2).map(|i| -turn(i, FRAME).sin() as f32).collect(),
            edges: (0..=BANDS)
                .map(|i| (300.0 * 10f64.powf(i as f64 / BANDS as f64) * FRAME as f64 / RATE as f64 - 1e-9).ceil() as usize)
                .collect(),
            previous: None,
        }
    }

    /// Energy of each band of one frame.
    fn energies(&self, frame: &[f32]) -> Vec<f32> {
        let mut re = vec![0f32; FRAME];
        let mut im = vec![0f32; FRAME];
        let bits = FRAME.trailing_zeros();
        for (i, value) in re.iter_mut().enumerate() {
            let from = i.reverse_bits() >> (usize::BITS - bits);
            *value = frame[from] * self.hann[from];
        }
        let mut half = 1;
        while half < FRAME {
            let step = FRAME / (2 * half);
            for start in (0..FRAME).step_by(2 * half) {
                for k in 0..half {
                    let (a, b) = (start + k, start + k + half);
                    let (c, s) = (self.cos[k * step], self.sin[k * step]);
                    let (x, y) = (re[b] * c - im[b] * s, re[b] * s + im[b] * c);
                    re[b] = re[a] - x;
                    im[b] = im[a] - y;
                    re[a] += x;
                    im[a] += y;
                }
            }
            half *= 2;
        }
        self.edges
            .windows(2)
            .map(|edge| (edge[0]..edge[1]).map(|bin| re[bin] * re[bin] + im[bin] * im[bin]).sum::<f32>().ln_1p())
            .collect()
    }

    /// One hash per hop of `frames` frames, going on from the frame before.
    fn hash(&mut self, samples: &[f32], frames: usize) -> Vec<u32> {
        let mut hashes = Vec::with_capacity(frames);
        for f in 0..frames {
            let energies = self.energies(&samples[f * HOP..][..FRAME]);
            let diff: Vec<f32> = energies.windows(2).map(|pair| pair[0] - pair[1]).collect();
            if let Some(previous) = &self.previous {
                let bits = diff.iter().zip(previous).enumerate();
                hashes.push(bits.fold(0u32, |hash, (b, (now, before))| if now - before > 0.0 { hash | 1 << b } else { hash }));
            }
            self.previous = Some(diff);
        }
        hashes
    }
}

/// Where two fingerprints sound the same at one distance (`lag`), in hashes of `a`.
#[derive(Clone, Copy)]
struct Run {
    lag: i64,
    from: usize,
    to: usize,
}

/// A stretch in common, in hashes: where it starts in each one.
#[derive(Clone, Copy, Debug, PartialEq)]
struct Common {
    a: usize,
    b: usize,
    length: usize,
}

/// Only the hashes of `a` from `start` on are looked at.
fn runs_of(a: &[u32], b: &[u32], start: usize) -> Vec<Run> {
    let limit = MATCH_BITS * SMOOTH as u32;
    let mut runs = Vec::new();
    if a.len() < SMOOTH || b.len() < SMOOTH {
        return runs;
    }
    let mut errors = vec![0u32; a.len().min(b.len())];
    for lag in (start + SMOOTH) as i64 - b.len() as i64..=(a.len() - SMOOTH) as i64 {
        let a0 = (start as i64).max(lag) as usize;
        let b0 = (a0 as i64 - lag) as usize;
        let length = (a.len() - a0).min(b.len() - b0);
        let mut sum = 0;
        let mut run: Option<Run> = None;
        for i in 0..length {
            errors[i] = (a[a0 + i] ^ b[b0 + i]).count_ones();
            sum += errors[i];
            if i >= SMOOTH {
                sum -= errors[i - SMOOTH];
            }
            if i < SMOOTH - 1 || sum >= limit {
                continue;
            }
            // The window that ends here.
            let (from, to) = (a0 + i + 1 - SMOOTH, a0 + i + 1);
            match &mut run {
                Some(open) if from <= open.to => open.to = to,
                _ => runs.extend(run.replace(Run { lag, from, to })),
            }
        }
        runs.extend(run);
    }
    runs
}

/// The longest stretch in common, when `least` long. One copy of the theme may
/// run 1 % faster than the other, so the distance may slide on the way.
fn stretch_of(runs: &mut [Run], least: usize) -> Option<Common> {
    struct Chain {
        from: usize,
        to: usize,
        lag: i64,
        first: i64,
    }
    runs.sort_by_key(|run| run.from);
    let mut chains: Vec<Chain> = Vec::new();
    let mut best: Option<Common> = None;
    for run in runs.iter() {
        let mut chosen: Option<usize> = None;
        for i in (0..chains.len()).rev() {
            let other = &chains[i];
            let slide = (run.lag - other.lag).abs();
            let near = run.from <= other.to + if slide == 0 { MAX_GAP } else { 0 };
            let longer = chosen.is_none_or(|c| other.to - other.from > chains[c].to - chains[c].from);
            if slide <= MAX_SLIDE && near && longer {
                chosen = Some(i);
            }
        }
        let i = chosen.unwrap_or_else(|| {
            chains.push(Chain { from: run.from, to: run.to, lag: run.lag, first: run.lag });
            chains.len() - 1
        });
        let chain = &mut chains[i];
        if run.to > chain.to {
            chain.to = run.to;
            chain.lag = run.lag;
        }
        let length = chain.to - chain.from;
        if length >= least && best.is_none_or(|b| length > b.length) {
            best = Some(Common { a: chain.from, b: (chain.from as i64 - chain.first).max(0) as usize, length });
        }
    }
    let best = best.filter(|b| b.length as f64 * HOP_SECONDS <= MAX_SECONDS && b.length > SMOOTH)?;
    // The windows at both ends are half outside of it.
    Some(Common { a: best.a + SMOOTH / 2, b: best.b + SMOOTH / 2, length: best.length - SMOOTH })
}

/// Compares a fingerprint that grows with a whole one: each call looks at what is new.
struct Comparer {
    other: Vec<u32>,
    least: usize,
    runs: Vec<Run>,
    done: usize,
}

impl Comparer {
    fn new(other: Vec<u32>, least: usize) -> Comparer {
        Comparer { other, least, runs: Vec::new(), done: 0 }
    }

    fn look(&mut self, print: &[u32]) -> Option<Common> {
        self.runs.extend(runs_of(print, &self.other, self.done.saturating_sub(SMOOTH)));
        self.done = print.len();
        stretch_of(&mut self.runs, self.least)
    }
}

/// An intro heard, in hashes from the start of the episode.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Found {
    pub from: usize,
    pub length: usize,
    /// Nothing more to listen for.
    pub sure: bool,
}

/// Listens to an episode from its start: for the theme of the season when it
/// is known, else for what it has in common with another episode.
pub struct Ear {
    hasher: Hasher,
    /// Sound not hashed yet.
    sound: Vec<f32>,
    print: Vec<u32>,
    theme: Option<Comparer>,
    other: Option<Comparer>,
    compared: usize,
    best: usize,
}

impl Ear {
    /// `theme` and `other` are fingerprints an earlier `Ear` gave.
    pub fn new(theme: Option<Vec<u32>>, other: Option<Vec<u32>>) -> Ear {
        Ear {
            hasher: Hasher::new(),
            sound: Vec::new(),
            print: Vec::new(),
            // Half of it is enough to know it.
            theme: theme.filter(|t| t.len() > SMOOTH).map(|t| {
                let least = t.len() / 2;
                Comparer::new(t, least)
            }),
            other: other.map(|o| Comparer::new(o, LEAST)),
            compared: 0,
            best: 0,
        }
    }

    pub fn print(&self) -> &[u32] {
        &self.print
    }

    /// The next `samples`, mono at `rate`. `last`: there are no more.
    pub fn hear(&mut self, samples: &[f32], rate: usize, last: bool) -> Option<Found> {
        self.sound.extend(crate::voice::resample(samples, rate, RATE));
        if self.sound.len() >= FRAME {
            let frames = (self.sound.len() - FRAME) / HOP + 1;
            self.print.extend(self.hasher.hash(&self.sound, frames));
            self.sound.drain(..frames * HOP);
        }
        if let Some(theme) = &mut self.theme {
            if let Some(found) = theme.look(&self.print) {
                return Some(Found { from: found.a.saturating_sub(found.b), length: theme.other.len(), sure: true });
            }
            if !last {
                return None;
            }
            self.theme = None; // another opening from this episode on
        }
        let heard = self.print.len();
        if !last && heard - self.compared < EVERY {
            return None;
        }
        self.compared = heard;
        let common = self.other.as_mut()?.look(&self.print)?;
        // Still playing at the end of what was heard: wait for the rest.
        if common.length <= self.best || (!last && common.a + common.length + EDGE > heard) {
            return None;
        }
        self.best = common.length;
        Some(Found { from: common.a, length: common.length, sure: false })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Notes of a quarter of a second, a few at a time.
    fn music(seconds: f64, mut seed: u64) -> Vec<f32> {
        let mut next = || {
            seed = (seed * 1_664_525 + 1_013_904_223) % 4_294_967_296;
            seed as f64 / 4_294_967_296.0
        };
        let size = (seconds * RATE as f64).round() as usize;
        let mut samples = vec![0f32; size];
        for at in (0..size).step_by(RATE / 4) {
            let notes: Vec<f64> = (0..5).map(|_| 300.0 + 2600.0 * next()).collect();
            for (i, sample) in samples.iter_mut().enumerate().skip(at).take(RATE / 4) {
                *sample = notes.iter().map(|hz| 0.15 * (2.0 * std::f64::consts::PI * hz * i as f64 / RATE as f64).sin()).sum::<f64>() as f32;
            }
        }
        samples
    }

    fn episode(before: f64, theme: &[f32], after: f64, seed: u64) -> Vec<f32> {
        [music(before, seed), theme.to_vec(), music(after, seed + 1)].concat()
    }

    fn near(hashes: usize, seconds: f64) -> bool {
        (hashes as f64 * HOP_SECONDS - seconds).abs() < 1.5
    }

    #[test]
    fn finds_what_two_episodes_share_and_then_the_theme() {
        let theme = music(30.0, 7);
        let mut first = Ear::new(None, None);
        assert_eq!(first.hear(&episode(41.3, &theme, 40.0, 100), RATE, true), None);

        let mut second = Ear::new(None, Some(first.print().to_vec()));
        let mut found = None;
        let sound = episode(12.7, &theme, 50.0, 200);
        let pieces = sound.len().div_ceil(15 * RATE);
        for (i, piece) in sound.chunks(15 * RATE).enumerate() {
            found = second.hear(piece, RATE, i + 1 == pieces).or(found);
        }
        let found = found.expect("the theme they share");
        assert!(near(found.from, 12.7) && near(found.length, 30.0), "{found:?}");

        let theme = second.print()[found.from..][..found.length].to_vec();
        let mut third = Ear::new(Some(theme.clone()), None);
        let again = third.hear(&episode(20.0, &music(30.0, 7), 20.0, 300), RATE, false).expect("the same theme");
        assert!(again.sure && near(again.from, 20.0), "{again:?}");
        assert_eq!(Ear::new(Some(theme), None).hear(&music(90.0, 901), RATE, true), None);
    }
}
