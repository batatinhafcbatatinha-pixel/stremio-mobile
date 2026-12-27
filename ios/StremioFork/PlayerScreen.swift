import SwiftUI
import UniformTypeIdentifiers

private let scrim = Color.black.opacity(0.55)

private struct VideoSurface: UIViewRepresentable {
    func makeUIView(context: Context) -> VideoView { Player.shared.view }
    func updateUIView(_ view: VideoView, context: Context) {}
}

func clock(_ seconds: Double) -> String {
    let s = max(0, Int(seconds.isFinite ? seconds : 0))
    return s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String(format: "%02d:%02d", s / 60, s % 60)
}

/// "Ends at 22:47", with this much left and playing from now.
struct EndsAt: View {
    let seconds: Double

    var body: some View {
        // While paused nothing else changes, and the end moves on.
        TimelineView(.periodic(from: .now, by: 10)) { _ in
            Text(t("ends_at", Date().addingTimeInterval(seconds).formatted(date: .omitted, time: .shortened))).font(.system(size: 13)).monospacedDigit()
        }
    }
}

/// The player over the app: full screen, or in the corner.
struct PlayerLayer: View {
    @ObservedObject private var player = Player.shared

    var body: some View {
        GeometryReader { space in
            let small = player.mini
            ZStack {
                Color.black
                VideoSurface()
                if small { MiniControls() } else { PlayerScreen() }
            }
            .frame(width: small ? 240 : space.size.width + space.safeAreaInsets.leading + space.safeAreaInsets.trailing,
                   height: small ? 135 : space.size.height + space.safeAreaInsets.top + space.safeAreaInsets.bottom)
            .clipShape(RoundedRectangle(cornerRadius: small ? 10 : 0))
            .shadow(radius: small ? 12 : 0)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: small ? .bottomTrailing : .center)
            .padding(.trailing, small ? 12 : 0)
            .padding(.bottom, small ? 64 : 0)
            .ignoresSafeArea(edges: small ? [] : .all)
        }
        .statusBarHidden(!player.mini)
        .persistentSystemOverlays(player.mini ? .automatic : .hidden)
    }
}

private struct MiniControls: View {
    @ObservedObject private var player = Player.shared
    @Environment(\.theme) private var theme

    var body: some View {
        ZStack {
            Color.black.opacity(0.25).contentShape(Rectangle()).onTapGesture { player.expand() }
            if player.buffering {
                ProgressView().tint(.white)
            } else {
                IconSpot(player.paused ? "play.fill" : "pause.fill", size: 26, label: t(player.paused ? "a11y_play" : "a11y_pause")) { player.togglePause() }
            }
        }
        .overlay(alignment: .topTrailing) { IconSpot("xmark", size: 15, label: t("a11y_close")) { player.close() } }
        .overlay(alignment: .bottomLeading) {
            GeometryReader { space in
                theme.accent.frame(width: space.size.width * (player.duration > 0 ? min(1, player.position / player.duration) : 0), height: 3)
                    .frame(maxHeight: .infinity, alignment: .bottom)
            }
            .allowsHitTesting(false)
        }
    }
}

private struct IconSpot: View {
    let icon: String
    let size: CGFloat
    let label: String
    let action: () -> Void

    init(_ icon: String, size: CGFloat = 20, label: String, action: @escaping () -> Void) {
        self.icon = icon
        self.size = size
        self.label = label
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            Image(systemName: icon).font(.system(size: size, weight: .medium)).foregroundColor(.white)
                .frame(width: max(44, size + 20), height: max(44, size + 20)).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }
}

private enum Panel { case subtitles, audio, speed, scaling, party, technical }

private struct PlayerScreen: View {
    @ObservedObject private var player = Player.shared
    @ObservedObject private var scenes = Player.shared.scenes
    @ObservedObject private var party = WatchParty.shared
    @ObservedObject private var core = Core.shared
    @State private var controls = true
    @State private var panel: Panel?
    @State private var touched = Date()
    @State private var jump: Double?

    var body: some View {
        GeometryReader { space in
            let landscape = space.size.width > space.size.height
            ZStack {
                HStack(spacing: 0) {
                    side(back: true)
                    side(back: false)
                }
                if !player.started { cover }
                if player.floating { Image(systemName: "pip").font(.system(size: 56)).foregroundColor(.white.opacity(0.6)) }
                if player.buffering { waiting }
                if let jump {
                    Text(jump < 0 ? "−10 s" : "+10 s").bold().foregroundColor(.white)
                        .padding(.horizontal, 16).padding(.vertical, 8).background(Capsule().fill(scrim))
                        .frame(maxWidth: .infinity, alignment: jump < 0 ? .leading : .trailing).padding(.horizontal, 72)
                        .allowsHitTesting(false)
                }
                if controls, panel == nil {
                    Controls(landscape: landscape, panel: $panel, touched: $touched).transition(.opacity)
                }
                if panel == nil { offer.padding(.trailing, 28).padding(.bottom, controls ? 140 : 36) }
                if controls, player.paused, !scenes.active, panel == nil, !player.onScreen.isEmpty {
                    XrayCard(people: player.onScreen)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading).padding(.leading, 28).padding(.top, 72)
                }
                if party.status == .on {
                    VStack(alignment: .trailing, spacing: 8) {
                        ForEach(party.emotes) { one in
                            HStack {
                                Text(WatchParty.emotes.first { $0.0 == one.emote }?.1 ?? "•").font(.system(size: 26))
                                Text(one.name).font(.system(size: 14, weight: .semibold)).foregroundColor(.white)
                            }
                            .padding(.horizontal, 12).padding(.vertical, 4).background(Capsule().fill(scrim))
                        }
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .trailing).padding(.trailing, 28).allowsHitTesting(false)
                }
                if let panel {
                    PanelView(panel: panel) { self.panel = nil }
                        .frame(width: min(360, space.size.width * 0.92))
                        .frame(maxWidth: .infinity, alignment: .trailing)
                        .transition(.move(edge: .trailing).combined(with: .opacity))
                }
            }
            .animation(.easeOut(duration: 0.18), value: controls)
            .animation(.easeOut(duration: 0.2), value: panel)
        }
        .padding(.horizontal, 4)
        // The controls leave after 3.5 s without a touch.
        .task(id: "\(touched.timeIntervalSince1970)|\(controls)|\(player.paused)|\(scenes.active)|\(panel == nil)") {
            guard controls, !player.paused, !scenes.active, panel == nil else { return }
            try? await Task.sleep(nanoseconds: 3_500_000_000)
            if !Task.isCancelled { controls = false }
        }
        .task(id: jump) {
            try? await Task.sleep(nanoseconds: 650_000_000)
            if !Task.isCancelled { jump = nil }
        }
        .onChange(of: core.profile?.settingsAll) { _ in player.applySubtitleStyle() }
    }

    /// Half of the picture: a tap shows the controls, two jump.
    private func side(back: Bool) -> some View {
        Color.clear.contentShape(Rectangle())
            .onTapGesture(count: 2) {
                player.seek(by: back ? -10 : 10)
                jump = back ? -10 : 10
                touched = Date()
            }
            .onTapGesture {
                if panel != nil { panel = nil } else { controls.toggle() }
                touched = Date()
            }
    }

    /// Until the first picture: the title's own.
    private var cover: some View {
        ZStack {
            RemoteImage(url: player.meta?.background ?? player.meta?.poster)
            Color.black.opacity(0.45)
            if let logo = player.meta?.logo { RemoteImage(url: logo, fill: false).frame(maxWidth: 280, maxHeight: 110) }
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
    }

    private var waiting: some View {
        ProgressView().controlSize(.large).tint(.white)
            .overlay(alignment: .top) {
                if let stall = player.stall {
                    Text(stall).font(.system(size: 13)).foregroundColor(.white).fixedSize()
                        .padding(.horizontal, 12).padding(.vertical, 4).background(Capsule().fill(scrim)).offset(y: 56)
                }
            }
            .allowsHitTesting(false)
    }

    @ViewBuilder private var offer: some View {
        Group {
            if scenes.active {
                EmptyView()
            } else if let skip = player.skip {
                pill(t(skip.kind == "recap" ? "skip_recap" : "skip_intro")) { player.seek(to: skip.end / 1000) }
            } else if player.offersNext {
                pill(t("next_episode")) { player.playNext() }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
    }

    private func pill(_ label: String, _ action: @escaping () -> Void) -> some View {
        Button {
            action()
            touched = Date()
        } label: {
            HStack(spacing: 8) {
                Text(label).font(.system(size: 15, weight: .semibold))
                Image(systemName: "forward.end.fill").font(.system(size: 13))
            }
            .foregroundColor(Color(hex: "0F0E17")).padding(.horizontal, 18).padding(.vertical, 12)
            .background(RoundedRectangle(cornerRadius: 10).fill(.white.opacity(0.94)))
        }
        .buttonStyle(.plain)
    }
}

private struct Controls: View {
    let landscape: Bool
    @Binding var panel: Panel?
    @Binding var touched: Date
    @ObservedObject private var player = Player.shared
    @ObservedObject private var scenes = Player.shared.scenes
    @ObservedObject private var core = Core.shared

    var body: some View {
        ZStack {
            VStack(spacing: 0) {
                LinearGradient(colors: [scrim, .clear], startPoint: .top, endPoint: .bottom).frame(height: 120)
                Spacer()
                LinearGradient(colors: [.clear, .black.opacity(0.7)], startPoint: .top, endPoint: .bottom).frame(height: 170)
            }
            .ignoresSafeArea().allowsHitTesting(false)
            VStack(spacing: 0) {
                top
                Spacer()
                bottom
            }
            .padding(.horizontal, landscape ? 16 : 6)
            HStack(spacing: landscape ? 96 : 48) {
                IconSpot("gobackward.10", size: 32, label: t("a11y_rewind")) { act { player.seek(by: -10) } }
                ZStack {
                    if !player.buffering {
                        IconSpot(player.paused ? "play.fill" : "pause.fill", size: 44, label: t(player.paused ? "a11y_play" : "a11y_pause")) {
                            act { player.togglePause() }
                        }
                    }
                }
                .frame(width: 76, height: 76)
                IconSpot("goforward.10", size: 32, label: t("a11y_forward")) { act { player.seek(by: 10) } }
            }
            .opacity(scenes.active ? 0 : 1)
        }
    }

    private func act(_ action: () -> Void) {
        action()
        touched = Date()
    }

    private var top: some View {
        HStack(spacing: 0) {
            IconSpot("chevron.down", label: t("back")) { player.shrink() }
            Text((core.player?.title ?? player.meta?.name ?? "").unescaped).font(.system(size: 18, weight: .semibold)).foregroundColor(.white).lineLimit(1)
                .frame(maxWidth: .infinity, alignment: .leading)
            if player.pipUrl != nil { IconSpot("pip.enter", label: t("a11y_pip")) { player.float() } }
            if Lineup.contains(core.player?.videoId) {
                IconSpot("chevron.left.2", label: t("channel_previous")) { Lineup.step(-1) }
                IconSpot("chevron.right.2", label: t("channel_next")) { Lineup.step(1) }
            }
            IconSpot("info.circle", label: t("tech_details")) { panel = .technical }
            IconSpot("rotate.right", label: t("rotate_screen")) { act { Orientation.turn(landscape: !Orientation.isLandscape) } }
        }
        .padding(.top, 6)
    }

    private var bottom: some View {
        VStack(spacing: 2) {
            if player.duration > 0, !Lineup.contains(core.player?.videoId) {
                EndsAt(seconds: max(0, player.duration - (scenes.target ?? player.position)) / max(0.1, player.speed))
                    .foregroundColor(.white.opacity(0.7)).frame(maxWidth: .infinity, alignment: .trailing).padding(.horizontal, 8)
            }
            HStack(spacing: 14) {
                Text(clock(scenes.target ?? player.position)).monospacedDigit()
                SeekBar(landscape: landscape, touched: $touched)
                Text(clock(player.duration)).monospacedDigit()
            }
            .font(.system(size: 14, weight: .medium)).foregroundColor(.white).padding(.horizontal, 8)
            HStack(spacing: landscape ? 28 : 0) {
                action("captions.bubble", "subtitles", .subtitles)
                action("waveform", "audio", .audio)
                action("speedometer", "speed", .speed)
                action("aspectratio", "video_scaling", .scaling)
                action("person.2", "party", .party)
            }
        }
        .padding(.bottom, 8)
    }

    @ViewBuilder private func action(_ icon: String, _ name: String, _ target: Panel) -> some View {
        Button { panel = target } label: {
            if landscape {
                HStack(spacing: 8) {
                    Image(systemName: icon).font(.system(size: 18))
                    Text(t(name)).font(.system(size: 15))
                }
                .padding(.horizontal, 12).padding(.vertical, 10).contentShape(Rectangle())
            } else {
                VStack(spacing: 4) {
                    Image(systemName: icon).font(.system(size: 18)).frame(height: 22)
                    Text(t(name)).font(.system(size: 11)).lineLimit(1)
                }
                .frame(maxWidth: .infinity).padding(.vertical, 6).contentShape(Rectangle())
            }
        }
        .buttonStyle(.plain).foregroundColor(.white)
    }
}

/// A finger on it shows the scenes there; the film goes when it lifts.
private struct SeekBar: View {
    let landscape: Bool
    @Binding var touched: Date
    @ObservedObject private var player = Player.shared
    @ObservedObject private var scenes = Player.shared.scenes
    @Environment(\.theme) private var theme

    var body: some View {
        GeometryReader { space in
            let width = space.size.width
            let active = scenes.active
            let part = player.duration > 0 ? min(1, max(0, (scenes.target ?? player.position) / player.duration)) : 0
            ZStack(alignment: .leading) {
                Capsule().fill(.white.opacity(0.28)).frame(height: active ? 5 : 3)
                Capsule().fill(theme.accent).frame(width: width * part, height: active ? 5 : 3)
                Circle().fill(theme.accent).frame(width: active ? 18 : 13).offset(x: width * part - (active ? 9 : 6.5))
            }
            .frame(height: space.size.height)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { drag in
                        guard player.duration > 0 else { return }
                        scenes.move(to: min(1, max(0, drag.location.x / width)) * player.duration, duration: player.duration, torrent: player.torrent != nil)
                    }
                    .onEnded { _ in
                        touched = Date()
                        if let at = scenes.finish(from: player.position) { player.seek(to: at, keyframes: player.torrent != nil) }
                    }
            )
            .overlay(alignment: .bottomLeading) {
                if active {
                    let strip = Preferences.Own.scenes.on
                    let total: CGFloat = strip ? (landscape ? 176 + 2 * 120 : 176) : 80
                    preview(strip).frame(width: total)
                        .offset(x: min(max(0, width * part - total / 2), max(0, width - total)), y: -44)
                        .allowsHitTesting(false)
                }
            }
        }
        .frame(height: 44)
        .accessibilityElement()
        .accessibilityValue(clock(player.position))
        .accessibilityAdjustableAction { player.seek(by: $0 == .increment ? 10 : -10) }
    }

    private func preview(_ strip: Bool) -> some View {
        VStack(spacing: 6) {
            if strip {
                HStack(spacing: 8) {
                    if landscape { beside(scenes.sides[1]) }
                    picture(scenes.center, 176, 99).overlay(RoundedRectangle(cornerRadius: 8).stroke(.white.opacity(0.18)))
                    if landscape { beside(scenes.sides[2]) }
                }
            }
            Text(clock(scenes.target ?? 0)).font(.system(size: 13, weight: .semibold)).monospacedDigit().foregroundColor(.white)
                .padding(.horizontal, 10).padding(.vertical, 2).background(Capsule().fill(scrim))
        }
    }

    private func beside(_ one: Scenes.Picture?) -> some View { picture(one, 112, 63).opacity(0.75) }

    private func picture(_ one: Scenes.Picture?, _ width: CGFloat, _ height: CGFloat) -> some View {
        ZStack {
            Color(hex: "15151C")
            if let one { Image(uiImage: one.image).resizable().scaledToFill() }
        }
        .frame(width: width, height: height).clipShape(RoundedRectangle(cornerRadius: 8))
    }
}

/// Who is in the paused scene; never the whole cast.
private struct XrayCard: View {
    let people: [Member]
    @Environment(\.theme) private var theme

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("X-Ray").font(.system(size: 16, weight: .bold))
            ForEach(people, id: \.self) { one in
                HStack(spacing: 12) {
                    ZStack {
                        Color(hex: "2A2A33")
                        Text(one.actor.split(separator: " ").prefix(2).compactMap(\.first).map(String.init).joined())
                            .font(.system(size: 15, weight: .semibold)).opacity(0.6)
                        if let photo = one.photo { RemoteImage(url: photo) }
                    }
                    .frame(width: 48, height: 60).clipShape(RoundedRectangle(cornerRadius: 6))
                    VStack(alignment: .leading, spacing: 2) {
                        Text(one.actor).font(.system(size: 15, weight: .semibold)).lineLimit(1)
                        if let role = one.character { Text(role).font(.system(size: 14)).opacity(0.65).lineLimit(1) }
                        if let voice = one.dubber { Text(t("xray_dubbed_by", voice)).font(.system(size: 13)).foregroundColor(theme.accent).lineLimit(1) }
                    }
                }
            }
        }
        .foregroundColor(.white).padding(12).background(RoundedRectangle(cornerRadius: 12).fill(scrim))
        .frame(maxWidth: 340, alignment: .leading)
    }
}

// MARK: - Panels

private struct PanelView: View {
    let panel: Panel
    let close: () -> Void
    @Environment(\.theme) private var theme

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 2) {
                switch panel {
                case .subtitles: SubtitlePanel(close: close)
                case .audio: AudioPanel(close: close)
                case .speed: SpeedPanel(close: close)
                case .scaling: ScalingPanel(close: close)
                case .party: PartyPanel()
                case .technical: TechnicalPanel()
                }
            }
            .padding(.leading, 24).padding(.trailing, 12).padding(.vertical, 20)
        }
        .background(theme.modal.opacity(0.96).ignoresSafeArea())
        .foregroundColor(theme.text)
    }
}

private struct PanelTitle: View {
    let text: String
    var body: some View { Text(text).font(.system(size: 17, weight: .semibold)).padding(.leading, 12).padding(.bottom, 8) }
}

private struct PanelHeading: View {
    let text: String
    var body: some View {
        Text(text.uppercased()).font(.system(size: 12, weight: .semibold)).kerning(1).opacity(0.5)
            .padding(.leading, 12).padding(.top, 14).padding(.bottom, 4)
    }
}

private struct OptionRow: View {
    let label: String
    let selected: Bool
    let action: () -> Void
    @Environment(\.theme) private var theme

    init(_ label: String, _ selected: Bool = false, action: @escaping () -> Void) {
        self.label = label
        self.selected = selected
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            HStack {
                Text(label).lineLimit(2).fontWeight(selected ? .semibold : .regular).opacity(selected ? 1 : 0.78)
                Spacer()
                if selected { Circle().fill(theme.accent).frame(width: 7) }
            }
            .padding(.horizontal, 12).frame(minHeight: 44)
            .background(RoundedRectangle(cornerRadius: 10).fill(theme.text.opacity(selected ? 0.08 : 0)))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private struct StepButton: View {
    let label: String
    let action: () -> Void
    @Environment(\.theme) private var theme
    var body: some View {
        Button(action: action) {
            Text(label).font(.system(size: 20)).frame(width: 44, height: 44).background(Circle().fill(theme.text.opacity(0.1)))
        }
        .buttonStyle(.plain)
    }
}

private struct AudioPanel: View {
    let close: () -> Void
    @ObservedObject private var player = Player.shared

    var body: some View {
        PanelTitle(text: t("audio"))
        ForEach(player.audioTracks) { track in
            let parts = [track.lang.map(Languages.name), track.title].compactMap { $0 }.filter { !$0.isEmpty }
            OptionRow(parts.isEmpty ? "#\(track.id)" : parts.joined(separator: " · "), track.selected) {
                player.choose(audio: track)
                close()
            }
        }
    }
}

/// Languages first, then one language's subtitles by who offers them.
private struct SubtitlePanel: View {
    let close: () -> Void
    @ObservedObject private var player = Player.shared
    @State private var language: String?
    @State private var opened = false
    @State private var delay = 0.0
    @State private var picking = false
    @State private var asking = false
    @State private var link = ""

    private struct Row: Identifiable {
        let id: String
        let language: String
        let origin: String
        let name: String?
        let selected: Bool
        let pick: () -> Void
    }

    private var rows: [Row] {
        let tracks = player.subtitleTracks
        let files = Set(player.subtitles.map(\.file))
        func row(_ track: Track, _ origin: String) -> Row {
            Row(id: "t\(track.id)", language: Languages.key(track.lang) ?? "und", origin: origin, name: track.title, selected: track.selected) {
                player.choose(subtitle: track)
            }
        }
        return tracks.filter { !$0.external }.map { row($0, t("subtitles_in_file")) }
            + player.subtitles.map { one in
                Row(id: one.file, language: one.language, origin: one.origin.isEmpty ? t("addon_subtitles") : one.origin,
                    name: one.checked ? nil : t("subtitles_unverified"), selected: tracks.contains { $0.file == one.file && $0.selected }) {
                    player.choose(one)
                }
            }
            + tracks.filter { $0.external && !files.contains($0.file ?? "") }.map { row($0, t("subtitles_loaded")) }
    }

    private func name(_ key: String) -> String { key == "und" ? t("subtitles_other_language") : Languages.name(key) }

    var body: some View {
        let rows = rows
        let shown = rows.filter { $0.language == language }
        Group {
            PanelTitle(text: t("subtitles") + (language.map { " · " + name($0) } ?? ""))
            HStack {
                Text(t("subtitle_delay")).opacity(0.78)
                Spacer()
                StepButton(label: "−") { shift(-0.1) }
                Text(String(format: "%+.1f s", delay)).monospacedDigit().frame(width: 64).onTapGesture { shift(-delay) }
                StepButton(label: "+") { shift(0.1) }
            }
            .padding(.leading, 12).padding(.bottom, 6)
            if shown.isEmpty { languages(rows) } else { choices(shown) }
        }
        .onAppear {
            delay = player.subtitleDelay
            guard !opened else { return }
            opened = true
            language = rows.first(where: \.selected)?.language ?? player.wantedLanguages.first { key in rows.contains { $0.language == key } }
        }
        .fileImporter(isPresented: $picking, allowedContentTypes: [.item]) { result in
            guard case .success(let file) = result, file.startAccessingSecurityScopedResource() else { return }
            defer { file.stopAccessingSecurityScopedResource() }
            // mpv opens it later, when the permission is gone.
            let copy = FileManager.default.temporaryDirectory.appendingPathComponent(file.lastPathComponent)
            try? FileManager.default.removeItem(at: copy)
            guard (try? FileManager.default.copyItem(at: file, to: copy)) != nil else { return }
            player.load(subtitle: copy.path, name: file.lastPathComponent)
            close()
        }
        .alert(t("subtitle_from_link"), isPresented: $asking) {
            TextField("https://….srt", text: $link).keyboardType(.URL).textInputAutocapitalization(.never)
            Button(t("load")) {
                guard link.hasPrefix("http") else { return }
                player.load(subtitle: link, name: String(link.split(separator: "/").last ?? ""))
                close()
            }
            Button(t("cancel"), role: .cancel) {}
        }
    }

    private func shift(_ by: Double) {
        delay = ((delay + by) * 10).rounded() / 10
        player.subtitleDelay = delay
    }

    @ViewBuilder private func languages(_ rows: [Row]) -> some View {
        let groups = Dictionary(grouping: rows, by: \.language)
        let playing = rows.first(where: \.selected)?.language
        let order = [playing].compactMap { $0 } + Languages.order(Core.shared.profile)
        let keys = groups.keys.sorted { a, b in
            let x = order.firstIndex(of: a) ?? (a == "und" ? 99 : 50), y = order.firstIndex(of: b) ?? (b == "und" ? 99 : 50)
            return x == y ? name(a) < name(b) : x < y
        }
        OptionRow(t("off"), playing == nil) {
            player.choose(subtitle: nil)
            close()
        }
        ForEach(keys, id: \.self) { key in
            let count = groups[key]?.count ?? 0
            OptionRow("\(name(key))  ·  \(count == 1 ? t("subtitles_count_one") : t("subtitles_count", count))", key == playing) { language = key }
        }
        PanelHeading(text: t("more"))
        OptionRow(t("subtitle_from_file")) { picking = true }
        OptionRow(t("subtitle_from_link")) { asking = true }
    }

    @ViewBuilder private func choices(_ rows: [Row]) -> some View {
        OptionRow("‹ " + t("subtitles_languages")) { language = nil }
        ForEach(rows.map(\.origin).reduce(into: [String]()) { if !$0.contains($1) { $0.append($1) } }, id: \.self) { origin in
            PanelHeading(text: origin)
            ForEach(Array(rows.filter { $0.origin == origin }.enumerated()), id: \.element.id) { i, row in
                OptionRow([row.name.flatMap { $0 == t("subtitles_unverified") ? nil : $0 } ?? "\(name(row.language)) \(i + 1)",
                           row.name == t("subtitles_unverified") ? row.name : nil].compactMap { $0 }.joined(separator: " · "), row.selected) {
                    row.pick()
                    close()
                }
            }
        }
    }
}

private struct SpeedPanel: View {
    let close: () -> Void
    @ObservedObject private var player = Player.shared
    @Environment(\.theme) private var theme

    private var loop: String {
        guard let (a, b) = player.loop else { return t("ab_set_a") }
        return "\(clock(a)) → \(b.map(clock) ?? "…")"
    }

    var body: some View {
        PanelTitle(text: t("speed"))
        Button { player.stepLoop() } label: {
            HStack {
                Text(t("ab_repeat")).opacity(0.78)
                Spacer()
                Text(loop).font(.system(size: 14)).foregroundColor(player.loop == nil ? theme.muted : theme.accent)
            }
            .padding(.horizontal, 12).frame(minHeight: 44).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        HStack(spacing: 8) {
            Text(t("frame_step")).opacity(0.78)
            Spacer()
            StepButton(label: "‹") { player.step(back: true) }
            StepButton(label: "›") { player.step(back: false) }
        }
        .padding(.leading, 12)
        if player.canMarkIntro {
            OptionRow(t(player.introStart == nil ? "mark_intro" : "mark_intro_end"), player.introStart != nil) { player.markIntro() }
        }
        ForEach([0.25, 0.5, 0.75, 1, 1.25, 1.5, 1.75, 2, 2.5, 3], id: \.self) { value in
            OptionRow(value == 1 ? t("speed_normal") : "\(value.formatted())×", value == player.speed) {
                player.setSpeed(value)
                close()
            }
        }
    }
}

private struct ScalingPanel: View {
    let close: () -> Void
    @ObservedObject private var player = Player.shared

    var body: some View {
        PanelTitle(text: t("video_scaling"))
        ForEach(["fit", "fill", "stretch"], id: \.self) { mode in
            OptionRow(t("scale_\(mode)"), player.scaling == mode) {
                player.setScaling(mode)
                close()
            }
        }
    }
}

private struct TechnicalPanel: View {
    var body: some View {
        PanelTitle(text: t("tech_details"))
        TimelineView(.periodic(from: .now, by: 1)) { _ in
            VStack(spacing: 0) {
                ForEach(Player.shared.technical(), id: \.0) { row in
                    HStack(alignment: .top) {
                        Text(row.0).opacity(0.6)
                        Spacer(minLength: 12)
                        Text(row.1).fontWeight(.medium).multilineTextAlignment(.trailing)
                    }
                    .font(.system(size: 14)).padding(.horizontal, 12).padding(.vertical, 7)
                }
            }
        }
    }
}

private struct PartyPanel: View {
    @ObservedObject private var party = WatchParty.shared
    @State private var service = Preferences.companion
    @State private var code = ""
    @Environment(\.theme) private var theme

    private func start(_ code: String) {
        Companion.save(service)
        let player = Player.shared
        let email = Core.shared.profile?.user?.email.split(separator: "@").first.map(String.init)
        let media = ["#/detail", player.meta?.type, player.meta?.id, player.videoId].compactMap { $0 }.joined(separator: "/")
        party.join(service, code, name: email ?? t("party_guest"), media: media)
    }

    var body: some View {
        PanelTitle(text: t("party_title"))
        if let room = party.room {
            Text(room).font(.system(size: 30, weight: .bold)).kerning(4).padding(.leading, 12).textSelection(.enabled)
            if party.status == .connecting || party.status == .failed {
                Text(t(party.status == .failed ? "party_error" : "party_connecting")).font(.system(size: 13)).opacity(0.7).padding(.horizontal, 12)
            }
            if let meta = Player.shared.meta {
                ShareLink(item: t("party_invite_text", room, WatchParty.invite(service, meta, video: Player.shared.videoId, code: room))) {
                    Text(t("party_invite")).fontWeight(.semibold).foregroundColor(theme.onAccent)
                        .frame(maxWidth: .infinity, minHeight: 44).background(Capsule().fill(theme.accent))
                }
                .padding(8)
            }
            if party.status == .on {
                PanelHeading(text: t("party_reactions"))
                LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: 4)) {
                    ForEach(WatchParty.emotes, id: \.0) { emote in
                        Button { party.react(emote.0) } label: { Text(emote.1).font(.system(size: 28)).frame(width: 54, height: 54) }.buttonStyle(.plain)
                    }
                }
                PanelHeading(text: t("party_people"))
                ForEach(party.people) { Text($0.name).font(.system(size: 15)).padding(.horizontal, 12).padding(.vertical, 6) }
            }
            OptionRow(t("party_leave")) { party.leave() }
        } else {
            Field(label: t("party_service"), hint: t("party_service_hint"), text: $service).keyboardType(.URL).padding(8)
            FilledButton(t("party_create")) { start(WatchParty.newCode()) }.disabled(!service.hasPrefix("http")).padding(8)
            HStack(alignment: .bottom) {
                Field(label: t("party_code"), hint: "ABC123", text: $code)
                FilledButton(t("party_join"), wide: false) { start(code) }.disabled(!service.hasPrefix("http") || !WatchParty.valid(code))
            }
            .padding(8)
        }
    }
}
