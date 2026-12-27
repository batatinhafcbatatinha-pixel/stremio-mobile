import AVFoundation
import Combine
import UIKit

/// What plays: mpv, the film's subtitles, skips, cast and scenes. It outlives
/// its screen, which Back shrinks to a corner of the app.
@MainActor
final class Player: ObservableObject {
    static let shared = Player()

    /// A subtitle an addon offers: put in time by the voices, or as it came.
    struct Subtitle: Identifiable, Equatable {
        let language: String
        let origin: String
        let file: String
        let checked: Bool
        var id: String { file }
    }

    @Published private(set) var open = false
    @Published var mini = false
    @Published private(set) var paused = false
    /// About four times a second; `exactPosition` asks mpv.
    @Published private(set) var position = 0.0
    @Published private(set) var duration = 0.0
    @Published private(set) var buffering = true
    /// The first picture came.
    @Published private(set) var started = false
    @Published private(set) var tracks: [Track] = []
    @Published private(set) var subtitles: [Subtitle] = []
    @Published private(set) var segments: [Segment] = []
    @Published private(set) var onScreen: [Member] = []
    /// Under the spinner: speed, peers and how much of the wait is done.
    @Published private(set) var stall: String?
    @Published private(set) var floating = false
    @Published private(set) var speed = 1.0
    @Published private(set) var scaling = "fit"
    /// A-B repeat.
    @Published private(set) var loop: (Double, Double?)?
    @Published private(set) var introStart: Double?

    let view = VideoView()
    let scenes = Scenes()
    private var mpv: Mpv?
    private var pip: SystemPip?
    private var cancellables: Set<AnyCancellable> = []

    private(set) var url: String?
    private var film: Int64 = 0
    /// Stopped when another file opens.
    private var work: [Task<Void, Never>] = []
    private var queue: [Ranked] = []
    private var queueAt = 0
    private var tracksPicked = false
    private var autoUnchecked: Subtitle?
    private var asked: Set<PlayerState.Subtitle> = []
    private var synced: [Subtitle] = []
    private var chosenLanguage: String?
    private var introAsked = false
    private var heard: Segment?
    private var known: [Segment] = []
    private var cast: [Member]?
    private var castAsked = false
    private var cues: (file: String, list: [SubtitleCues.Cue])?
    private var lookedAt: Double?

    private var core: Core { Core.shared }
    private var state: PlayerState? { core.player }
    var videoId: String? { state?.videoId }
    private var series: String? { TrackMemory.series(videoId) }
    private var episode: String? { videoId.flatMap { $0.has(#"^tt\d+:\d+:\d+$"#) ? $0 : nil } }
    /// The title's page, still in the core behind the player.
    var meta: Meta? { core.details?.meta }
    var torrent: String? { url?.firstMatch(#"^(https?://[^/]+/[0-9a-fA-F]{40})/"#) }
    var exactPosition: Double { mpv?.number("time-pos") ?? position }

    private init() {
        core.$player.sink { [weak self] state in
            DispatchQueue.main.async { self?.changed(state) }
        }.store(in: &cancellables)
        core.onFilm = { [weak self] name, args in self?.received(name, args) }
        let center = NotificationCenter.default
        center.publisher(for: UIApplication.didEnterBackgroundNotification).sink { [weak self] _ in self?.hidden() }.store(in: &cancellables)
        center.publisher(for: UIApplication.willEnterForegroundNotification).sink { [weak self] _ in self?.shown() }.store(in: &cancellables)
        center.publisher(for: AVAudioSession.interruptionNotification).sink { [weak self] note in
            if note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt == AVAudioSession.InterruptionType.began.rawValue {
                DispatchQueue.main.async { self?.setPaused(true) }
            }
        }.store(in: &cancellables)
    }

    // MARK: Opening and closing

    /// Plays `list[at]`; the ones after it are what to try if it does not open.
    func play(_ list: [Ranked], at index: Int) {
        guard list.indices.contains(index) else { return }
        queue = list
        queueAt = index
        let one = list[index]
        Task {
            if let error = await core.ask("play", ["group": .int(Int64(one.group)), "index": .int(Int64(one.index))]) {
                Toasts.shared.show("\(t("play_failed")): \(error)")
                return
            }
            if !open {
                prepare()
                open = true
                Orientation.turn(landscape: true)
            }
            mini = false
        }
    }

    func playNext() {
        Task { if let error = await core.ask("play_next") { NSLog("next episode: \(error)") } }
    }

    func close() {
        guard open else { return }
        WatchParty.shared.leave()
        pip?.stop()
        stopWork()
        mpv?.command("stop")
        url = nil
        open = false
        mini = false
        core.send(Action.unload, .player)
        UIApplication.shared.isIdleTimerDisabled = false
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        Orientation.turn(landscape: false)
    }

    func shrink() {
        mini = true
        Orientation.turn(landscape: false)
    }

    func expand() {
        mini = false
        Orientation.turn(landscape: true)
    }

    private func prepare() {
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        try? AVAudioSession.sharedInstance().setActive(true)
        guard mpv == nil else { return }
        mpv = Mpv(view: view) { event in
            DispatchQueue.main.async { MainActor.assumeIsolated { Player.shared.happened(event) } }
        }
        let pip = SystemPip(host: view)
        pip.onActive = { [weak self] on in self?.floating = on }
        pip.onFail = { [weak self] in self?.setPaused(false) }
        pip.onEnd = { [weak self] time, playing in
            self?.seek(to: time)
            self?.setPaused(!playing)
        }
        self.pip = pip
    }

    private func stopWork() {
        work.forEach { $0.cancel() }
        work = []
        film += 1
        scenes.reset(nil, film: film)
        Rust.tell("playing", ["film": .int(film)])
        started = false
        buffering = true
        position = 0
        duration = 0
        tracks = []
        subtitles = []
        synced = []
        segments = []
        known = []
        heard = nil
        onScreen = []
        stall = nil
        loop = nil
        introStart = nil
        introAsked = false
        tracksPicked = false
        autoUnchecked = nil
        chosenLanguage = nil
        asked = []
        cast = nil
        castAsked = false
        cues = nil
        lookedAt = nil
    }

    private func changed(_ state: PlayerState?) {
        guard open || state?.stream != nil else { return }
        if let next = state?.stream?.url, next != url {
            prepare()
            load(next, at: (state?.timeOffset ?? 0) / 1000)
        } else if started {
            findSubtitles()
        }
    }

    private func load(_ address: String, at start: Double) {
        stopWork()
        url = address
        scenes.reset(address, film: film)
        speed = 1
        mpv?.set("speed", "1")
        mpv?.set("ab-loop-a", "no")
        mpv?.set("ab-loop-b", "no")
        mpv?.set("sub-delay", "0")
        mpv?.set("sid", "no")
        // A torrent gathers a little more before it goes on.
        mpv?.set("cache-pause-wait", torrent == nil ? "1" : "4")
        mpv?.set("start", start > 5 ? String(Int(start)) : "none")
        mpv?.command("loadfile", address)
        setPaused(false)
        applySubtitleStyle()
        NetworkSpeed.newSession()
        work = [
            Task { await self.report() },
            Task { await self.watchStalls() },
            Task { await self.giveUpDead() },
            Task { await self.measureSpeed() },
        ]
    }

    // MARK: Events

    private func happened(_ event: Mpv.Event) {
        guard open else { return }
        switch event {
        case .number("time-pos", let value):
            if abs(value - position) >= 0.25 { position = value }
        case .number("duration", let value):
            if value > 0, value != duration { duration = value }
        case .number("track-list/count", _):
            refreshTracks()
        case .flag("pause", let value):
            paused = value
            UIApplication.shared.isIdleTimerDisabled = !value
            core.send(Action.paused(value), .player)
            if value { lookSoon() } else { onScreen = []; lookedAt = nil }
        case .flag("paused-for-cache", let value):
            if started { buffering = value }
        case .flag("seeking", let value):
            if started { buffering = value || mpv?.string("paused-for-cache") == "yes" }
        case .flag("eof-reached", true):
            finished()
        case .loaded:
            refreshTracks()
        case .ended(let failed):
            if failed, !started { tryNext() } else if !failed { finished() }
        default: break
        }
        if !started, duration > 0, position > 0 || mpv?.number("time-pos") != nil, mpv?.string("seeking") != "yes" { begin() }
    }

    private func finished() {
        guard started, duration > 0, duration - position < 30 else { return }
        core.send(Action.ended, .player)
        if state?.hasNextStream == true, state?.nextVideo != nil { playNext() }
    }

    private func tryNext() {
        guard queueAt + 1 < queue.count else {
            Toasts.shared.show(t("no_more_streams"))
            buffering = false
            return
        }
        Toasts.shared.show(t("trying_next_stream"))
        play(queue, at: queueAt + 1)
    }

    private func begin() {
        started = true
        buffering = false
        refreshTracks()
        pickTracks()
        findSubtitles()
        findSegments()
        work.append(Task {
            try? await Task.sleep(nanoseconds: 20_000_000_000)
            if !Task.isCancelled { await self.learnCast() }
        })
    }

    private func received(_ name: String, _ args: JSON) {
        guard open, args["film"]?.number == Double(film) else { return }
        func decode<T: Decodable>(_ value: JSON?, _ type: T.Type) -> T? {
            value.flatMap { try? JSONEncoder().encode($0) }.flatMap { try? JSONDecoder().decode(type, from: $0) }
        }
        switch name {
        case "Subtitles":
            struct Found: Decodable {
                let lang: String
                let origin: String
                let path: String
            }
            let found = (decode(args["list"], [Found].self) ?? []).map {
                Subtitle(language: Languages.key($0.lang) ?? $0.lang, origin: $0.origin, file: $0.path, checked: true)
            }
            // The first answer holds only the preferred language.
            synced += found.filter { new in !synced.contains { $0.file == new.file } }
            listSubtitles()
            if let auto = autoUnchecked, let better = synced.first(where: { $0.language == auto.language }),
               tracks.contains(where: { $0.file == auto.file && $0.selected }) {
                autoUnchecked = nil
                add(better)
            }
            pickTracks()
        case "Segments":
            known = decode(args["list"], [Segment].self) ?? []
            mergeSegments()
            if !known.contains(where: { $0.kind == "intro" }) { listenForIntro() }
        case "Intro":
            heard = decode(args["segment"], Segment.self)
            mergeSegments()
        default: break
        }
    }

    // MARK: Controls

    func setPaused(_ on: Bool) { mpv?.set("pause", on ? "yes" : "no") }
    func togglePause() { setPaused(!paused) }

    func seek(to seconds: Double, keyframes: Bool = false) {
        let target = max(0, duration > 0 ? min(seconds, duration - 1) : seconds)
        position = target
        mpv?.command("seek", String(format: "%.3f", target), keyframes ? "absolute+keyframes" : "absolute+exact")
        onScreen = []
        if paused { lookSoon() }
    }

    func seek(by seconds: Double) { seek(to: exactPosition + seconds, keyframes: torrent != nil) }

    func setSpeed(_ value: Double) {
        speed = value
        mpv?.set("speed", String(value))
    }

    func setScaling(_ mode: String) {
        scaling = mode
        mpv?.set("keepaspect", mode == "stretch" ? "no" : "yes")
        mpv?.set("panscan", mode == "fill" ? "1" : "0")
    }

    func step(back: Bool) { mpv?.command(back ? "frame-back-step" : "frame-step") }

    /// Sets A, then B, then clears.
    func stepLoop() {
        let now = exactPosition
        if let (a, b) = loop, b == nil, now - a >= 0.5 {
            loop = (a, now)
        } else {
            loop = loop == nil ? (now, nil) : nil
        }
        mpv?.set("ab-loop-a", loop.map { String($0.0) } ?? "no")
        mpv?.set("ab-loop-b", (loop?.1).map { String($0) } ?? "no")
    }

    var canMarkIntro: Bool { episode != nil }

    /// The first tap is where the intro starts, the second where it ends.
    func markIntro() {
        guard let episode else { return }
        let now = exactPosition * 1000
        guard let start = introStart else {
            introStart = now
            return
        }
        introStart = nil
        guard now > start else { return }
        Rust.tell("mark", ["episode": .string(episode), "kind": "intro", "start": .double(start), "end": .double(now)])
        heard = nil
        known = known.filter { $0.kind != "intro" } + [Segment(kind: "intro", start: start, end: now)]
        mergeSegments()
    }

    // MARK: Skips

    private func mergeSegments() {
        let own = heard.map { intro in known.contains { $0.kind == "intro" } ? known : known + [intro] }
        segments = own ?? known
    }

    var skip: Segment? {
        let now = position * 1000
        return segments.first { ["intro", "recap"].contains($0.kind) && now >= $0.start && now < $0.end - 1000 }
    }

    /// The credits, or the last 40 s, with an episode after this one.
    var offersNext: Bool {
        guard state?.hasNextStream == true, state?.nextVideo != nil, duration > 0 else { return false }
        let now = position * 1000
        return segments.contains { ["outro", "credits"].contains($0.kind) && now >= $0.start } || duration - position < 40
    }

    private func findSegments() {
        guard let episode, let url else { return }
        Rust.tell("segments", ["film": .int(film), "episode": .string(episode), "duration": .double(duration * 1000), "media": .string(url)])
        // No answer at all still leaves the ear.
        work.append(Task {
            try? await Task.sleep(nanoseconds: 15_000_000_000)
            if !Task.isCancelled, !known.contains(where: { $0.kind == "intro" }) { listenForIntro() }
        })
    }

    private func listenForIntro() {
        guard !introAsked, Preferences.Own.intro.on, let episode, let url, position < 600 else { return }
        introAsked = true
        Rust.tell("intro", [
            "film": .int(film), "episode": .string(episode), "media": .string(url),
            "duration": .double(duration * 1000), "audio": .int(Int64(audioIndex)),
        ])
    }

    // MARK: Tracks

    var audioTracks: [Track] { tracks.filter { $0.type == "audio" } }
    var subtitleTracks: [Track] { tracks.filter { $0.type == "sub" } }
    private var audioIndex: Int { audioTracks.firstIndex(where: \.selected) ?? 0 }
    private var audioLanguage: String? { Languages.key(audioTracks.first(where: \.selected)?.lang) }

    private func refreshTracks() { tracks = mpv?.tracks() ?? [] }

    /// Languages in the order the person wants them; none when they turned subtitles off.
    var wantedLanguages: [String] {
        let order = Languages.order(core.profile)
        if let chosenLanguage { return chosenLanguage == TrackMemory.off ? [] : [chosenLanguage] }
        guard let remembered = TrackMemory.get("sub", series) else { return order }
        return remembered == TrackMemory.off ? [] : [remembered] + order.filter { $0 != remembered }
    }

    /// The series' last choice, else the account's languages; nothing over an
    /// audio already in that language.
    private func pickTracks() {
        guard started, !tracksPicked else { return }
        if let lang = TrackMemory.get("audio", series), let track = audioTracks.first(where: { Languages.key($0.lang) == lang }), !track.selected {
            mpv?.set("aid", String(track.id))
        }
        let remembered = TrackMemory.get("sub", series)
        let wanted = wantedLanguages
        if wanted.isEmpty || (remembered == nil && audioLanguage != nil && audioLanguage == wanted.first) {
            tracksPicked = true
            return
        }
        for language in wanted {
            if let track = subtitleTracks.first(where: { !$0.external && Languages.key($0.lang) == language }) {
                tracksPicked = true
                mpv?.set("sid", String(track.id))
                return
            }
            if let one = subtitles.first(where: { $0.language == language }) {
                tracksPicked = true
                if !one.checked { autoUnchecked = one }
                add(one)
                return
            }
        }
    }

    private func add(_ subtitle: Subtitle) {
        mpv?.set("sub-delay", "0")
        mpv?.command("sub-add", subtitle.file, "select", Languages.name(subtitle.language), subtitle.language)
    }

    /// Asks for those in time with the voices, and lists the rest meanwhile.
    private func findSubtitles() {
        guard started, let url, let offered = state?.subtitles, !offered.isEmpty else { return }
        listSubtitles()
        pickTracks()
        let wanted = wantedLanguages
        guard Preferences.Own.subtitles.on, duration >= 90, !wanted.isEmpty, Set(offered) != asked else { return }
        asked = Set(offered)
        let candidates: [JSON] = offered.map {
            ["id": .string($0.id), "lang": .string($0.lang), "url": .string($0.url), "origin": .string($0.origin)]
        }
        Rust.tell("subtitles", [
            "film": .int(film), "media": .string(url), "duration": .int(Int64(duration * 1000)), "position": .int(Int64(position * 1000)),
            "audio": .int(Int64(audioIndex)), "prefer": .string(wanted[0]), "candidates": .array(candidates),
        ])
    }

    /// The ones in time, then three as they came for each language without any.
    private func listSubtitles() {
        var list = synced
        var count: [String: Int] = [:]
        let done = Set(synced.map(\.language))
        for one in state?.subtitles ?? [] {
            let language = Languages.key(one.lang) ?? one.lang
            guard !done.contains(language), count[language, default: 0] < 3 else { continue }
            count[language, default: 0] += 1
            list.append(Subtitle(language: language, origin: one.origin, file: one.url, checked: false))
        }
        if list != subtitles { subtitles = list }
    }

    func choose(audio track: Track) {
        mpv?.set("aid", String(track.id))
        TrackMemory.save("audio", series, Languages.key(track.lang))
    }

    func choose(subtitle track: Track?) {
        tracksPicked = true
        autoUnchecked = nil
        mpv?.set("sid", track.map { String($0.id) } ?? "no")
        remember(track.map { Languages.key($0.lang) } ?? TrackMemory.off)
    }

    func choose(_ subtitle: Subtitle) {
        tracksPicked = true
        autoUnchecked = nil
        if let track = subtitleTracks.first(where: { $0.file == subtitle.file }) {
            mpv?.set("sub-delay", "0")
            mpv?.set("sid", String(track.id))
        } else {
            add(subtitle)
        }
        remember(subtitle.language)
    }

    private func remember(_ language: String?) {
        chosenLanguage = language
        TrackMemory.save("sub", series, language)
        // Asked for only now that they are wanted.
        if language != TrackMemory.off { findSubtitles() }
    }

    func load(subtitle file: String, name: String) {
        tracksPicked = true
        autoUnchecked = nil
        mpv?.command("sub-add", file, "select", name)
    }

    var subtitleDelay: Double {
        get { mpv?.number("sub-delay") ?? 0 }
        set { mpv?.set("sub-delay", String(format: "%.1f", newValue)) }
    }

    /// The account's subtitle size, height and colours.
    func applySubtitleStyle() {
        guard let mpv, let profile = core.profile else { return }
        mpv.set("sub-scale", String((profile.number("subtitlesSize") ?? 100) / 100))
        mpv.set("sub-pos", String(100 - Int(profile.number("subtitlesOffset") ?? 0)))
        /// mpv writes the opacity first.
        func color(_ name: String, _ fallback: String) -> String {
            let digits = (profile.text(name) ?? fallback).replacingOccurrences(of: "#", with: "")
            return digits.count == 8 ? "#" + digits.suffix(2) + digits.prefix(6) : "#FF" + digits.prefix(6)
        }
        let background = color("subtitlesBackgroundColor", "#00000000")
        mpv.set("sub-color", color("subtitlesTextColor", "#FFFFFFFF"))
        mpv.set("sub-border-color", color("subtitlesOutlineColor", "#000000FF"))
        mpv.set("sub-back-color", background)
        mpv.set("sub-border-style", background.hasPrefix("#00") ? "outline-and-shadow" : "opaque-box")
    }

    // MARK: X-Ray

    private func learnCast() async {
        guard !castAsked, Preferences.Own.xray.on, let meta, let videoId else { return }
        castAsked = true
        let film = film
        let info = state?.stream.map(StreamInfo.init)
        let dubbed = audioLanguage.map { ["por", "pob"].contains($0) } ?? (info?.portuguese == true)
        let list = await Rust.later("cast", [
            "type": .string(meta.type), "imdb": .string(meta.id), "video": .string(videoId), "name": .string(meta.name),
            "billing": .strings(meta.cast), "dubbed": .bool(dubbed), "voices": .bool(meta.isAnimation),
        ], as: [Member].self)
        guard film == self.film else { return }
        cast = list ?? []
        if paused { await look() }
    }

    private func lookSoon() {
        guard started, Preferences.Own.xray.on else { return }
        work.append(Task {
            try? await Task.sleep(nanoseconds: 250_000_000)
            guard !Task.isCancelled, paused, !scenes.active else { return }
            if cast == nil { await learnCast() } else { await look() }
        })
    }

    /// Who is in the paused picture.
    private func look() async {
        guard let cast, !cast.isEmpty, let url, paused else { return }
        let at = exactPosition, film = film
        guard lookedAt != at else { return }
        lookedAt = at
        var found: [Member] = []
        if meta?.isAnimation == true {
            guard let file = subtitleTracks.first(where: \.selected)?.file else { return }
            if cues?.file != file { cues = (file, await SubtitleCues.read(file)) }
            found = SubtitleCues.named(cues?.list ?? [], at: at, cast)
        } else {
            let who = await Rust.later("faces", [
                "media": .string(url), "at": .double(at), "id": .int(scenes.nextId()), "cast": .array(cast.map(\.json)),
            ], as: [Int].self)
            found = (who ?? []).filter(cast.indices.contains).map { cast[$0] }
        }
        if film == self.film, paused, abs(exactPosition - at) < 0.5 { onScreen = Array(found.prefix(4)) }
    }

    // MARK: Watching over the film

    private func pause(_ seconds: Double) async -> Bool {
        try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
        return !Task.isCancelled
    }

    /// Progress to the core, for "continue watching".
    private func report() async {
        var played = 0
        while await pause(1) {
            guard started, duration > 0, !buffering else { continue }
            core.send(Action.time(position, of: duration), .player)
            // The core writes it down every 3 minutes, and when told that the film
            // plays: closed before that, it was not in "continue watching".
            if !paused {
                played += 1
                if played == 10 { core.send(Action.paused(false), .player) }
            }
            let ahead = mpv?.number("demuxer-cache-duration") ?? 0
            Rust.tell("position", ["seconds": .double(position), "roomy": .bool(!scenes.active && ahead >= 20)])
        }
    }

    private struct Stats: Decodable {
        let peers: Int?
        let downloadSpeed: Double?
        let downloaded: Double?
    }

    private func stats() async -> Stats? {
        guard let torrent, let address = URL(string: torrent + "/stats.json") else { return nil }
        var request = URLRequest(url: address)
        request.timeoutInterval = 3
        guard let (data, _) = try? await URLSession.shared.data(for: request) else { return nil }
        return try? JSONDecoder().decode(Stats.self, from: data)
    }

    private func watchStalls() async {
        var waited = 0
        while await pause(1) {
            guard buffering else {
                if stall != nil { stall = nil }
                waited = 0
                continue
            }
            waited += 1
            let stats = await stats()
            var parts: [String] = []
            if let speed = stats?.downloadSpeed ?? mpv?.number("cache-speed"), speed > 0 { parts.append(String(format: "%.1f MB/s", speed / 1_000_000)) }
            if let peers = stats?.peers { parts.append("\(peers) peers") }
            if let percent = mpv?.number("cache-buffering-state"), percent > 0, percent <= 100 { parts.append("\(Int(percent))%") }
            stall = parts.isEmpty ? nil : parts.joined(separator: " · ")
            // A link that stops does not keep up with this file; a torrent only says something of its swarm.
            if started, waited == 2, torrent == nil, let rate = mpv?.number("video-bitrate") { NetworkSpeed.stalled(bitrate: rate / 1_000_000) }
        }
    }

    /// A torrent nobody sends: on to the next source without waiting a minute.
    /// Nor for one whose peers send next to nothing: a film that starts takes 10-25 s.
    private func giveUpDead() async {
        guard torrent != nil else { return }
        let began = Date()
        var last = began, received = 0.0
        while await pause(1) {
            guard !started else { return }
            let stats = await stats()
            let now = Date()
            // `downloaded` counts whole pieces only, and theirs are large.
            received = max(received + (stats?.downloadSpeed ?? 0) * now.timeIntervalSince(last), stats?.downloaded ?? 0)
            last = now
            let waited = now.timeIntervalSince(began)
            guard !Task.isCancelled, !started, received < 3_000_000 else { return }
            if waited >= 25, let stats, stats.peers ?? 0 == 0, received == 0 { return tryNext() }
            if waited >= 45 {
                if queueAt + 1 < queue.count { tryNext() } else { Toasts.shared.show(t("source_no_data")) }
                return
            }
        }
    }

    private func measureSpeed() async {
        while await pause(10) {
            guard started else { continue }
            let speed = torrent == nil ? mpv?.number("cache-speed") : await stats()?.downloadSpeed
            if let speed { NetworkSpeed.record(bytesPerSecond: speed) }
        }
    }

    // MARK: Away from the app

    /// iOS only floats what its own player plays: the files it understands, or
    /// any through a streaming server on a PC.
    var pipUrl: URL? {
        guard started, SystemPip.supported, let url else { return nil }
        let format = mpv?.string("file-format") ?? ""
        let codec = mpv?.string("video-format") ?? ""
        if format.contains("mp4") || format.contains("hls"), ["h264", "hevc"].contains(codec) { return URL(string: url) }
        guard let base = core.server?.baseUrl, !base.contains("127.0.0.1"), !url.contains("127.0.0.1") else { return nil }
        let id = UUID().uuidString.replacingOccurrences(of: "-", with: "")
        return URL(string: "\(base.hasSuffix("/") ? base : base + "/")hlsv2/\(id)/master.m3u8?mediaURL=\(url.escaped)&videoCodecs=h264&audioCodecs=aac&maxAudioChannels=2")
    }

    func float() {
        guard let target = pipUrl else { return }
        setPaused(true)
        pip?.start(url: target, at: exactPosition)
    }

    private func hidden() {
        guard open, !floating else { return }
        setPaused(true)
        // Metal may not draw in the background.
        mpv?.set("vid", "no")
    }

    private func shown() {
        core.revive()
        if open { mpv?.set("vid", "auto") }
    }

    /// Codecs, colour, bitrate and buffer, for "Technical details".
    func technical() -> [(String, String)] {
        guard let mpv else { return [] }
        var rows: [(String, String)] = []
        func add(_ key: String, _ value: String?) {
            if let value, !value.isEmpty { rows.append((t(key), value)) }
        }
        if let w = mpv.string("video-params/w"), let h = mpv.string("video-params/h") { add("tech_resolution", "\(w)×\(h)") }
        add("tech_video", mpv.string("video-codec"))
        add("tech_fps", mpv.number("container-fps").map { String(format: "%.3f", $0) })
        add("tech_hdr", [mpv.string("video-params/primaries"), mpv.string("video-params/gamma")].compactMap { $0 }.joined(separator: " · "))
        add("tech_pixel", mpv.string("video-params/pixelformat"))
        add("tech_decoder", mpv.string("hwdec-current"))
        add("audio", [mpv.string("audio-codec-name"), mpv.string("audio-params/hr-channels")].compactMap { $0 }.joined(separator: " · "))
        add("tech_bitrate_now", mpv.number("video-bitrate").map { String(format: "%.1f Mb/s", $0 / 1_000_000) })
        add("tech_dropped", mpv.string("frame-drop-count"))
        add("tech_buffer", mpv.number("demuxer-cache-duration").map { String(format: "%.0f s", $0) })
        add("tech_download", mpv.number("cache-speed").map { String(format: "%.1f MB/s", $0 / 1_000_000) })
        return rows
    }
}

/// The pictures over the seek bar, read from the film by the Rust side.
@MainActor
final class Scenes: ObservableObject {
    struct Picture {
        let image: UIImage
        let time: Double
    }

    static let step = 10.0
    /// Where the finger is, while on the bar.
    @Published private(set) var target: Double?
    @Published private(set) var center: Picture?
    /// Two before, two after.
    @Published private(set) var sides: [Picture?] = [nil, nil, nil, nil]

    private var media: String?
    private var film: Int64 = 0
    private var known: [Picture] = []
    private var id: Int64 = 0
    private var work: Task<Void, Never>?

    var active: Bool { target != nil }

    func reset(_ media: String?, film: Int64) {
        work?.cancel()
        self.media = media
        self.film = film
        known = []
        center = nil
        sides = [nil, nil, nil, nil]
        target = nil
    }

    /// Older requests stop at once.
    func nextId() -> Int64 {
        // Scenes, faces and closed films count together on the Rust side.
        id = max(id + 1, Int64(Date().timeIntervalSince1970 * 1000))
        return id
    }

    private func near(_ time: Double, within: Double) -> Picture? {
        known.min { abs($0.time - time) < abs($1.time - time) }.flatMap { abs($0.time - time) <= within ? $0 : nil }
    }

    func move(to time: Double, duration: Double, torrent: Bool) {
        target = time
        guard Preferences.Own.scenes.on, let media else { return }
        center = near(time, within: 12) ?? center
        let spots = [-2.0, -1, 1, 2].map { time + $0 * Scenes.step }
        sides = spots.map { near($0, within: 4) }
        let id = nextId()
        work?.cancel()
        Rust.tell("scene_wanted", ["id": .int(id)])
        work = Task {
            // A torrent: only where the finger rests, each spot asks the swarm for other pieces.
            try? await Task.sleep(nanoseconds: torrent ? 300_000_000 : 60_000_000)
            if near(time, within: 1) == nil { await read(media, time, exact: false, id) { self.center = $0 } }
            if !torrent {
                try? await Task.sleep(nanoseconds: 350_000_000)
                await read(media, time, exact: true, id) { self.center = $0 }
            }
            for i in [2, 1] where spots[i] >= 0 && spots[i] < duration && sides[i] == nil {
                await read(media, spots[i], exact: false, id) { self.sides[i] = $0 }
            }
        }
    }

    private struct Answer: Decodable {
        let path: String
        let time: Double
    }

    private func read(_ media: String, _ at: Double, exact: Bool, _ id: Int64, _ show: (Picture) -> Void) async {
        guard !Task.isCancelled else { return }
        let film = film
        let args: JSON = ["media": .string(media), "at": .double(at), "exact": .bool(exact), "id": .int(id)]
        guard let answer = await Rust.later("scene", args, as: Answer.self) else { return }
        let data = FileManager.default.contents(atPath: answer.path)
        try? FileManager.default.removeItem(atPath: answer.path)
        guard film == self.film, let image = data.flatMap(UIImage.init) else { return }
        let picture = Picture(image: image, time: answer.time)
        known.append(picture)
        if known.count > 60 { known.removeFirst() }
        if !Task.isCancelled { show(picture) }
    }

    /// The finger lifted: where to play from, the scene that was shown.
    func finish(from origin: Double) -> Double? {
        guard let target else { return nil }
        work?.cancel()
        defer {
            self.target = nil
            center = nil
        }
        guard Preferences.Own.scenes.on, let shown = center?.time, abs(shown - target) <= 12 else { return target }
        // Never back to where it was when moving ahead.
        return target > origin && shown <= origin ? target : shown
    }
}

/// Turns the screen for the player, as its button does.
enum Orientation {
    @MainActor static func turn(landscape: Bool) {
        guard UIDevice.current.userInterfaceIdiom == .phone, let scene else { return }
        scene.requestGeometryUpdate(.iOS(interfaceOrientations: landscape ? .landscapeRight : .portrait)) { _ in }
    }

    @MainActor static var scene: UIWindowScene? { UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first }
    @MainActor static var isLandscape: Bool { scene?.interfaceOrientation.isLandscape ?? false }
}

/// A line at the bottom for a moment.
@MainActor
final class Toasts: ObservableObject {
    static let shared = Toasts()
    @Published private(set) var text: String?
    private var turn = 0

    func show(_ text: String) {
        self.text = text
        turn += 1
        let mine = turn
        Task {
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            if mine == turn { self.text = nil }
        }
    }
}
