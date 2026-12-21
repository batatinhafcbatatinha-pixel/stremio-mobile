# Performance notes

## 2026-12-21: speed pass from the phone tests (branch perf/velocidade)

Changes from the "Stremio mobile" list of the speed study (`velocidade.md`),
made by reading the code: nothing was built or measured for this pass (the
PC was out of disk space), so every number below is the one to measure.

| Change | Number to measure on the phone | Before (S24 Ultra, 0.3.0) |
|---|---|---|
| mpv keeps 128 + 32 MiB of a local torrent in RAM, not 512 + 256 | PSS playing a 4K torrent | 927 MB |
| Seek-bar preview over a torrent: one key frame where the finger rests, no retries, reads dropped on release | Seek time over a torrent | 4.6-6.4 s (~100 s on a slow one) |
| Details page starts the top torrent's engine on the server | Tap to first frame | ~10.2 s |
| Subtitle sync over a torrent samples only what was played | Stalls with addon subtitles; data read by `StremioSubs` | 12 windows over the whole file |
| `cache-pause-wait=4` on torrents; each stall logged (`Player` tag) with speed, peers, buffer and `hwdec-current`; speed/peers/% under the spinner | Stalls in 3.5 min | 12 |
| Server: at least two critical pieces | Same | |
| Seek bar on a torrent seeks to the key frame | Seek time | 4.6-6.4 s |
| Hand-written baseline profile (`src/main/baseline-prof.txt`) | Cold start; jank opening details | 345 ms; 18 % |
| Home shows the last session's rows while the addons answer; recommendations wait 3 s | Catalogs after opening | 2.4 s |
| Coil memory cache at 15 % of the heap, no poster crossfade | PSS on the Home screen | 281-411 MB |
| Episodes as lazy items; 150 ms screen fade | Jank opening a series | 18 % |
| `track-list` read as one JSON | mpv errors in the log | |

The baseline profile is written by hand: the app's packages, coroutines,
Coil and OkHttp, all as hot/startup/post-startup. After the next release
build, check that the APK has `assets/dexopt/baseline.prof`; a generated
profile (Macrobenchmark with the baselineprofile plugin) would be tighter.

## 2026-12-16: device sync stops polling in the background

### What was found

The Android release build was already set up for size: R8 (`isMinifyEnabled`),
`isShrinkResources`, one APK per ABI (`arm64-v8a`, `x86_64`, no universal APK),
compressed native libraries, `META-INF`/Kotlin metadata excluded,
profileinstaller (so the libraries' own baseline profiles, Compose's among
them, were installed; the app had no profile of its own until 2026-12-21),
and the Rust core built with `lto = true`, `codegen-units = 1`,
`strip = true`. Startup already defers the streaming server (1.5 s after the
first screen) and starts the core on a background thread.

The one real idle cost found: `ServerService` is a sticky foreground service,
so the app's process stays alive after the user leaves the app, and
`DeviceSync` kept pulling the PC's `/sync` endpoint every 60 s for as long as
the process lived (an HTTP request plus a JSON parse and `LocalStore` reads
each time, and a Wi-Fi wake-up on the phone), all day if the phone stayed on.

### Change

- `DeviceSync.visible` (a `StateFlow`) is set by `MainActivity.onStart` and
  `onStop`. The pull loop (`pollWhile`) waits while the app is not on screen,
  and pulls right away when it comes back. Local changes are still pushed as
  soon as they are made (that path is event-driven and unchanged). Picture in
  picture keeps the activity started, so syncing continues there.
- New unit test `PollWhileTest`: nothing runs while hidden, it runs right away
  and then every interval once visible, and at most one more run after it is
  hidden again.

| Metric | Before | After |
|---|---|---|
| Device-sync pulls per hour with the app in the background (process kept alive by the streaming server) | 60 | 0 |
| Pull when the app comes back to the screen | up to 60 s later | right away |
| `pollWhile` runs during a 300 ms hidden window (unit test, 20 ms interval) | n/a (old loop had no gate) | 0 |

The 60 to 0 figure follows from `PULL_EVERY_MS = 60_000` and the gate; it was
not measured on a phone (no device was used for this pass). The unit test
checks the gate itself.

### Method

```
cd android
./gradlew :app:testDebugUnitTest -PskipRust     # 12 tests, all pass
./gradlew :app:assembleRelease -PskipRust       # R8 release build
unzip -lv app/build/outputs/apk/release/app-arm64-v8a-release.apk | sort -k1 -n -r | head
```

### Not changed, and why

- **APK size.** The arm64 release APK examined (built 2026-12-10) is
  46,942,393 bytes. Most of it is required native code: `libnode.so` (streaming
  server, 15.4 MB compressed), FFmpeg + mpv (~10 MB), the Rust core (4.1 MB),
  ML Kit face detection (3.4 MB) and LiteRT (1.8 MB), and the X-Ray face
  model (4.0 MB, stored).
- **ML Kit bundled models (candidate, ~1.5 MB compressed).** The detector is
  built with `PERFORMANCE_MODE_ACCURATE` + `LANDMARK_MODE_ALL` only, yet the
  APK carries `contours.tfl` (1.02 MB compressed), the fast-mode
  `fssd_25_8bit*_v2.tflite` pair (464 KB) and the classification
  `BCL*.emd` files (23 KB). Excluding them with `packaging.resources.excludes`
  would save about 3% of the APK, but ML Kit's native loader is closed source,
  and whether it opens those files regardless of the options can only be
  checked by running X-Ray on a device. Left as is until it can be tested.
- **Rust core `opt-level`.** `"s"`/`"z"` would shrink `libstremio_mobile.so`
  but slow the core; `panic = "abort"` is unsafe across the JNI boundary.
- **Other loops** (`LiveScreen` guide refresh every 30 s, QR login check every
  3 s, the player's 1 s tick, watch party's 300 ms check) only run while their
  screen or feature is in use, and each tick is in-memory work.
- **APK size before/after** was not compared: the change is a few lines of
  Kotlin. The release build (`assembleRelease -PskipRust`, R8 on) was run
  after the change and succeeds (arm64-v8a APK: 47,196,799 bytes).
