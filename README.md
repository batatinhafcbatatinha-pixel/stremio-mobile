**English** | [Português (Brasil)](README.pt-BR.md)

# Stremio Fork for Android

The Android app (phone and Android TV) of the [stremio-web fork](https://github.com/batatinhafcbatatinha-pixel/stremio-web), with a Rust core and the mpv player. An iPhone and iPad build is on the way.

It has its own streaming server inside, so torrents play on the phone with no PC around.

## X-Ray

Pause and you see who is on screen, recognized by face, with photo, actor and character. For animation it shows the voice cast, including the Brazilian dub when the audio is dubbed. Face matching runs on the phone, with no PC needed.

![X-Ray on pause, in the TV app](docs/img/xray.jpg)

## Watch party

Create a room and send the link. Everyone stays on the same play, pause and position. With the cinema room on, the video becomes a movie screen and each person is an avatar in a seat, Xbox 360 party style, with reactions. The room runs on [stremio-subgen](https://github.com/batatinhafcbatatinha-pixel/stremio-subgen) on a PC.

![Cinema room](docs/img/sala-de-cinema.jpg)

## Seek bar previews

Slide your finger along the seek bar to see the frame at that point. In landscape there is also a strip with three scenes.

![Frame preview on the seek bar](docs/img/previa-quadro.jpg)

## Everything else

- Skip intro, recap and credits, and the next episode at the end.
- Subtitles that stay in sync: only the ones that match the video's speech show up, already timed. Subtitles made by people, Brazilian Portuguese picked first, adjustable delay, load from a file or link, choice remembered per series.
- Sources with quality badges, sorted by Best match (quality, seeders and whether the file keeps up with your connection), a warning when the phone can't decode something, and a switch to the next source when one fails.
- Optional: download a buffer before playing, and cap the resolution so a PC converts big files.
- Themes (the account's, including ones from a link), Discover filters, live TV, recommendations, similar titles, more from the director, lists (Favorites, Watch again, Gave up) and stats.
- In the player: technical panel, A-B repeat, frame by frame, AI subtitles, Anime4K (light modes).
- Extensions (the same as on the web) and sync of lists, marks and filters across the account's devices, through the PC service.
- Miniplayer and picture in picture.
- mpv plays HEVC, AV1, ASS subtitles and HDR with the device's decoder.
- On Android TV the app shows up on the home screen.

Only four things need [stremio-subgen](https://github.com/batatinhafcbatatinha-pixel/stremio-subgen) on a PC: AI subtitles, human-made subtitles, watch party and sync between devices. Everything else works on the phone alone.

## Install

1. Download the APK from [Releases](https://github.com/batatinhafcbatatinha-pixel/stremio-mobile/releases): `arm64-v8a` for almost every phone and TV, `x86_64` for emulators.
2. Open it on the device and allow installs from unknown sources. On Android TV, use the Downloader app or `adb install`.
3. Open Stremio Fork. It already uses the phone's own streaming server.

To use a PC's server instead (the official Stremio or the [one in this repo](#streaming-server-on-a-pc), same network): menu key on the remote or long press the icon › Streaming server, and type the address, like `192.168.0.10`. The port 11470 is added for you. "This phone" switches back.

## iPhone and iPad

`ios/` builds the same interface over mpv ([MPVKit](https://github.com/mpvkit/MPVKit)) with the same Rust core. The unsigned `.ipa` comes in the same release as the APK, to install with AltStore, SideStore or Sideloadly. iOS doesn't let apps run Node, so the streaming server has to be a PC on the network; the app asks for its address the first time. It builds in CI but **has not been tested on a device yet**.

## Streaming server on a PC

For phones and TVs on the network to use a PC as their server (the native PC app doesn't need this):

```sh
node scripts/pc-server.mjs
```

The first time, it downloads Stremio's official `server.js` (the same version as in the APK, checked by SHA-256) and runs it on port 11470. Set `FFMPEG_BIN` and `FFPROBE_BIN` if ffmpeg is not on your PATH.

## Build

You need JDK 17, the Android SDK and NDK, Rust (rustup) with `cargo-ndk`, and Node.

```sh
rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk
# the interface, in stremio-web next to this folder
npx pnpm@11 install && npx pnpm@11 run build
cd android && ./gradlew assembleRelease   # or -PwebBuild=<web build folder>
```

The APKs end up in `android/app/build/outputs/apk/`.

## Legal

Unofficial project, not affiliated with Stremio or Smart Code. It doesn't host or distribute any content. What you watch comes from the addons you install, and how you use it is up to you. The screenshots show public domain films.

## License

[GPL-2.0](LICENSE), same as stremio-web. mpv and FFmpeg have their own licenses (GPL/LGPL). The voice detector for subtitle timing uses the [Silero VAD](https://github.com/snakers4/silero-vad) v6 model (MIT).
