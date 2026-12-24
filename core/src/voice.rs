//! Where people speak in a recording: Silero VAD v6 (MIT, Silero Team) without
//! an ONNX runtime, the same as the TV's (stremio-tv, src/voice/model.js; the
//! weights come from its scripts/voice-model.py). Loudness, used before, takes
//! film music for speech.
//!
//! The model's first layer, a fixed 256-point DFT, is an FFT here; the rest is
//! four small convolutions and an LSTM of 128.

use std::sync::LazyLock;

/// Samples per second the model hears.
pub const RATE: usize = 16_000;
/// Speech is marked in bins of this many ms.
pub const BIN_MS: usize = 20;
const WINDOW: usize = 512;
const CONTEXT: usize = 64;
const N: usize = 256;
const BINS: usize = N / 2 + 1;
const HIDDEN: usize = 128;

struct Weights {
    w: [Vec<f32>; 4],
    b: [Vec<f32>; 4],
    lw: Vec<f32>,
    lr: Vec<f32>,
    lb: Vec<f32>,
    ow: Vec<f32>,
    ob: f32,
}

static WEIGHTS: LazyLock<Weights> = LazyLock::new(|| {
    let mut half = include_bytes!("silero-v6.f16").chunks_exact(2).map(|b| from_half(u16::from_le_bytes([b[0], b[1]])));
    let mut take = |size: usize| -> Vec<f32> { half.by_ref().take(size).collect() };
    // In the file's order.
    let (w0, b0) = (take(128 * 387), take(128));
    let (w1, b1) = (take(64 * 384), take(64));
    let (w2, b2) = (take(64 * 192), take(64));
    let (w3, b3) = (take(128 * 192), take(128));
    let (lw, lr, lb) = (take(512 * HIDDEN), take(512 * HIDDEN), take(512));
    let ow = take(HIDDEN);
    let ob = take(1)[0];
    Weights { w: [w0, w1, w2, w3], b: [b0, b1, b2, b3], lw, lr, lb, ow, ob }
});

fn from_half(value: u16) -> f32 {
    let exponent = i32::from((value >> 10) & 31);
    let fraction = f32::from(value & 1023);
    let size = if exponent == 0 { fraction * 2f32.powi(-24) } else { (1.0 + fraction / 1024.0) * 2f32.powi(exponent - 15) };
    if value & 0x8000 != 0 { -size } else { size }
}

/// Eight sums side by side, so the compiler uses the processor's vectors.
fn dot(a: &[f32], b: &[f32]) -> f32 {
    let mut sums = [0f32; 8];
    let (a8, b8) = (a.chunks_exact(8), b.chunks_exact(8));
    let rest: f32 = a8.remainder().iter().zip(b8.remainder()).map(|(x, y)| x * y).sum();
    for (x, y) in a8.zip(b8) {
        for i in 0..8 {
            sums[i] += x[i] * y[i];
        }
    }
    rest + sums.iter().sum::<f32>()
}

fn sigmoid(x: f32) -> f32 {
    1.0 / (1.0 + (-x).exp())
}

struct Fft {
    hann: [f32; N],
    cos: [f32; N / 2],
    sin: [f32; N / 2],
}

impl Fft {
    fn new() -> Fft {
        let angle = |i: usize| 2.0 * std::f64::consts::PI * i as f64 / N as f64;
        Fft {
            hann: std::array::from_fn(|i| (0.5 - 0.5 * angle(i).cos()) as f32),
            cos: std::array::from_fn(|i| angle(i).cos() as f32),
            sin: std::array::from_fn(|i| -angle(i).sin() as f32),
        }
    }

    /// The magnitudes of two real frames, as one transform's real and imaginary parts.
    fn pair(&self, one: &[f32], two: &[f32], out_one: &mut [f32], out_two: &mut [f32]) {
        let (mut re, mut im) = ([0f32; N], [0f32; N]);
        for i in 0..N {
            let r = (i as u8).reverse_bits() as usize;
            re[r] = one[i] * self.hann[i];
            im[r] = two[i] * self.hann[i];
        }
        let mut size = 2;
        while size <= N {
            let (step, half) = (N / size, size / 2);
            for start in (0..N).step_by(size) {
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
            size *= 2;
        }
        for k in 0..BINS {
            let j = (N - k) % N;
            let (ar, ai) = ((re[k] + re[j]) * 0.5, (im[k] - im[j]) * 0.5);
            let (br, bi) = ((im[k] + im[j]) * 0.5, (re[j] - re[k]) * 0.5);
            out_one[k] = (ar * ar + ai * ai).sqrt();
            out_two[k] = (br * br + bi * bi).sqrt();
        }
    }
}

/// Convolution of 3 over time-first rows, an empty one each side; so are the weights.
fn conv(input: &[f32], channels: usize, weights: &[f32], bias: &[f32], stride: usize, steps: usize, output: &mut [f32]) {
    let outputs = bias.len();
    let width = channels * 3;
    for t in 0..steps {
        let x = &input[t * stride * channels..][..width];
        for o in 0..outputs {
            output[(t + 1) * outputs + o] = (bias[o] + dot(&weights[o * width..][..width], x)).max(0.0);
        }
    }
}

/// Chance of voice (0-1) in each 32 ms of 16 kHz mono samples.
fn chances(samples: &[f32]) -> Vec<f32> {
    let m = &*WEIGHTS;
    let fft = Fft::new();
    let mut frame = [0f32; CONTEXT + WINDOW + CONTEXT];
    let mut spectrum = vec![0f32; 6 * BINS];
    let (mut c0, mut c1, mut c2, mut c3) = (vec![0f32; 6 * 128], vec![0f32; 4 * 64], vec![0f32; 3 * 64], vec![0f32; 3 * 128]);
    let (mut h, mut c) = ([0f32; HIDDEN], [0f32; HIDDEN]);
    let mut gates = [0f32; 4 * HIDDEN];
    (0..samples.len().div_ceil(WINDOW))
        .map(|w| {
            for (i, x) in frame[..CONTEXT + WINDOW].iter_mut().enumerate() {
                *x = (w * WINDOW + i).checked_sub(CONTEXT).and_then(|at| samples.get(at)).copied().unwrap_or(0.0);
            }
            for i in 0..CONTEXT {
                frame[CONTEXT + WINDOW + i] = frame[CONTEXT + WINDOW - 2 - i];
            }
            for first in [0, 2] {
                let (one, two) = spectrum[(first + 1) * BINS..(first + 3) * BINS].split_at_mut(BINS);
                fft.pair(&frame[first * 128..][..N], &frame[(first + 1) * 128..][..N], one, two);
            }
            conv(&spectrum, BINS, &m.w[0], &m.b[0], 1, 4, &mut c0);
            conv(&c0, 128, &m.w[1], &m.b[1], 2, 2, &mut c1);
            conv(&c1, 64, &m.w[2], &m.b[2], 2, 1, &mut c2);
            conv(&c2, 64, &m.w[3], &m.b[3], 1, 1, &mut c3);
            let x = &c3[HIDDEN..2 * HIDDEN];
            for (g, gate) in gates.iter_mut().enumerate() {
                *gate = m.lb[g] + dot(&m.lw[g * HIDDEN..][..HIDDEN], x) + dot(&m.lr[g * HIDDEN..][..HIDDEN], &h);
            }
            let mut out = m.ob;
            for i in 0..HIDDEN {
                c[i] = sigmoid(gates[256 + i]) * c[i] + sigmoid(gates[i]) * gates[384 + i].tanh();
                h[i] = sigmoid(gates[128 + i]) * c[i].tanh();
                out += h[i].max(0.0) * m.ow[i];
            }
            sigmoid(out)
        })
        .collect()
}

/// Chances of voice -> speech in samples, by the rules of faster-whisper's
/// get_speech_timestamps as stremio-subgen calls it: threshold 0.5, 100 ms of
/// speech at least, pauses of 150 ms, 30 ms around.
fn runs(chances: &[f32], samples: usize) -> Vec<(usize, usize)> {
    let (min_speech, min_pause, pad) = (RATE / 10, RATE * 15 / 100, RATE * 3 / 100);
    let mut found = Vec::new();
    let mut from = None;
    let mut quiet = None;
    for (i, &chance) in chances.iter().enumerate() {
        let at = i * WINDOW;
        if chance >= 0.5 {
            quiet = None;
            from = from.or(Some(at));
        } else if let (true, Some(start)) = (chance < 0.35, from) {
            let end = *quiet.get_or_insert(at);
            if at - end < min_pause {
                continue;
            }
            if end - start > min_speech {
                found.push((start, end));
            }
            (from, quiet) = (None, None);
        }
    }
    if let Some(start) = from.filter(|start| samples.saturating_sub(*start) > min_speech) {
        found.push((start, samples));
    }
    found.into_iter().map(|(a, b)| (a.saturating_sub(pad), samples.min(b + pad))).collect()
}

/// Mono samples at `rate` -> speech in bins of [`BIN_MS`].
pub fn speech(samples: &[f32], rate: usize) -> Vec<bool> {
    let resampled;
    let samples = if rate == RATE {
        samples
    } else {
        resampled = resample(samples, rate, RATE);
        &resampled
    };
    let bin = RATE * BIN_MS / 1000;
    let mut speech = vec![false; samples.len() / bin];
    for (a, b) in runs(&chances(samples), samples.len()) {
        let to = b.div_ceil(bin).min(speech.len());
        speech[(a / bin).min(to)..to].fill(true);
    }
    speech
}

/// Each new sample is the average of those it covers (a plain low-pass).
pub(crate) fn resample(samples: &[f32], rate: usize, to_rate: usize) -> Vec<f32> {
    let rate = rate.max(1);
    let count = samples.len() * to_rate / rate;
    (0..count)
        .map(|i| {
            let from = i * rate / to_rate;
            let to = ((i + 1) * rate / to_rate).clamp(from + 1, samples.len().max(from + 1));
            let covered = &samples[from.min(samples.len())..to.min(samples.len())];
            covered.iter().sum::<f32>() / covered.len().max(1) as f32
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_all_the_weights() {
        let m = &*WEIGHTS;
        let size: usize = m.w.iter().chain(&m.b).map(Vec::len).sum::<usize>() + m.lw.len() + m.lr.len() + m.lb.len() + m.ow.len() + 1;
        assert_eq!(size * 2, include_bytes!("silero-v6.f16").len());
    }

    /// The same as the TV's model gives (stremio-tv, src/voice/model.js) for a
    /// buzz with the pitch and loudness of a voice.
    #[test]
    fn hears_what_the_tv_hears() {
        let sound = buzz();
        let heard = chances(&sound);
        for (at, expected) in TV {
            assert!((heard[at] - expected).abs() < 1e-3, "{at}: {} is not {expected}", heard[at]);
        }
    }

    fn buzz() -> Vec<f32> {
        let mut phase = 0f64;
        (0..RATE * 2)
            .map(|i| {
                let t = i as f64 / RATE as f64;
                phase += (120.0 + 30.0 * (2.0 * std::f64::consts::PI * 3.0 * t).sin()) / RATE as f64;
                let syllable = (2.0 * std::f64::consts::PI * 4.0 * t).sin().max(0.0);
                let tone: f64 = (1..=20).map(|k| (2.0 * std::f64::consts::PI * k as f64 * phase).sin() / k as f64).sum();
                (0.2 * syllable * tone) as f32
            })
            .collect()
    }

    const TV: [(usize, f32); 8] =
        [(0, 0.52182), (2, 0.26632), (8, 0.36327), (9, 0.55766), (17, 0.21609), (39, 0.12785), (48, 0.10651), (62, 0.00239)];

    #[test]
    fn hears_nothing_in_silence_or_a_plain_tone() {
        let tone: Vec<f32> = (0..48_000).map(|i| 0.3 * (2.0 * std::f32::consts::PI * 440.0 * i as f32 / 48_000.0).sin()).collect();
        let heard = speech(&tone, 48_000);
        assert_eq!(heard.len(), 50);
        assert!(!heard.contains(&true));
        assert!(!speech(&vec![0.0; RATE], RATE).contains(&true));
    }

    #[test]
    fn joins_short_pauses_and_drops_clicks() {
        let mut chances = vec![0f32; 100];
        chances[10..20].fill(0.9);
        chances[22..30].fill(0.9);
        chances[60..62].fill(0.9);
        assert_eq!(runs(&chances, 100 * WINDOW), [(10 * WINDOW - 480, 30 * WINDOW + 480)]);
    }
}
