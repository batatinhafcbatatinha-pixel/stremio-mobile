import SwiftUI

struct DetailsScreen: View {
    let type: String
    let id: String
    let autoplay: Bool

    @ObservedObject private var core = Core.shared
    @ObservedObject private var player = Player.shared
    @State private var video: String?
    @State private var sort = StreamSort.recommended
    @State private var season: Int?
    @State private var ranked: [Ranked] = []
    /// Seeders now, by hash; kept while more addons answer, or what was hidden would flash back.
    @State private var counted: [String: Int] = [:]
    @State private var flags: [String: [String]] = [:]
    @State private var tuned = false
    @State private var similar: [Preview] = []
    @State private var franchise: [Preview] = []
    @State private var director: (name: String, films: [Preview])?
    @Environment(\.theme) private var theme
    @Environment(\.dismiss) private var dismiss

    init(type: String, id: String, video: String?, autoplay: Bool) {
        self.type = type
        self.id = id
        self.autoplay = autoplay
        _video = State(initialValue: video)
    }

    /// The core may still hold the last title for a moment.
    private var details: Details? { core.details.flatMap { $0.meta == nil || $0.meta?.id == id ? $0 : nil } }
    private var groups: [Details.Group] { details?.selectedVideoId == video ? details?.streamGroups ?? [] : [] }
    private var waiting: Bool { groups.isEmpty || groups.contains { $0.state == "loading" } }

    var body: some View {
        let meta = details?.meta
        GeometryReader { space in
            if space.size.width > space.size.height, let meta {
                HStack(spacing: 0) {
                    ScrollView {
                        header(meta, space.size.width / 2)
                        info(meta)
                        related
                    }
                    .ignoresSafeArea(edges: .top)
                    ScrollView { LazyVStack(alignment: .leading, spacing: 0) { choices(meta) }.padding(.top, 8).padding(.bottom, bottom) }
                }
            } else {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 0) {
                        header(meta, space.size.width)
                        if let meta {
                            info(meta)
                            choices(meta)
                            related
                        } else if details?.metaState == "error" {
                            Notice(text: t("not_found"))
                        } else {
                            ProgressView().frame(maxWidth: .infinity).padding(48)
                        }
                    }
                    .padding(.bottom, bottom)
                }
                .ignoresSafeArea(edges: .top)
            }
        }
        .overlay(alignment: .topLeading) {
            Button { dismiss() } label: {
                Image(systemName: "chevron.left").font(.system(size: 18, weight: .semibold)).foregroundColor(.white)
                    .frame(width: 44, height: 44).background(Circle().fill(.black.opacity(0.45)))
            }
            .buttonStyle(.plain).padding(.leading, 8).accessibilityLabel(t("back"))
        }
        .toolbar(.hidden, for: .navigationBar)
        .onAppear(perform: load)
        .onChange(of: video) { _ in load() }
        .task(id: groups.map { "\($0.state)\($0.streams.count)" }.joined() + "|\(sort)|\(video ?? "")") { await rank() }
        .task(id: groups.map { "\($0.streams.count)" }.joined(separator: ",") + "|\(video ?? "")") { await readFlags() }
        .task(id: "\(id)|\(core.library?.history.count ?? 0)") {
            let history = core.library?.history ?? [], abandoned = CustomLists.shared.abandoned
            similar = await Taste.shared.similar(id, type, history, abandoned: abandoned)
            director = await Taste.shared.moreFromDirector(id, type).map { (name: $0.0, films: $0.1) }
        }
        .task(id: id) {
            guard type == "movie" else { return }
            franchise = await Rust.later("franchise", ["id": .string(id), "language": .string(Bundle.main.preferredLocalizations.first ?? "en")], as: [Preview].self) ?? []
        }
        .task(id: video) { await warm() }
    }

    /// Room to scroll out from under the small player.
    private var bottom: CGFloat { player.open && player.mini ? 180 : 24 }

    private func load() {
        // Back from a title opened over this one, the core holds the other.
        core.send(Action.details(type, id, video: video), .details)
    }

    /// What the texts say at once; then again with the title's original language, which the network tells.
    private func readFlags() async {
        let texts = Array(Set(groups.flatMap { $0.streams.filter { $0.kind != "external" }.map(\.audioText) }))
        guard !texts.isEmpty else { return }
        for title in flags.isEmpty ? ["", id] : [id] {
            let read = await Rust.later("audio_flags", .object(["id": .string(title), "texts": .array(texts.map { .string($0) })]), as: [[String]].self)
            guard let read, read.count == texts.count, !Task.isCancelled else { return }
            flags = Dictionary(uniqueKeysWithValues: zip(texts, read))
        }
    }

    private func rank() async {
        let groups = groups, sort = sort, runtime = details?.meta?.runtimeMs, internet = NetworkSpeed.mbps
        let known = counted
        ranked = await Task.detached { Ranked.list(groups, sort, runtimeMs: runtime, internet: internet, counted: known) }.value
        let playable = ranked.filter { $0.stream.playable }
        if autoplay, !tuned, !playable.isEmpty {
            tuned = true
            player.play(playable, at: 0)
        }
        // The addons' numbers can be weeks old: the list again with the seeders there are now.
        let hashes = Set(groups.flatMap { $0.streams.compactMap(\.infoHash) })
        guard !hashes.isEmpty, let now = await Rust.later("seeders", .object(["hashes": .array(hashes.map { .string($0) })]), as: [String: Int].self),
              !Task.isCancelled, now != known else { return }
        counted = now
        ranked = await Task.detached { Ranked.list(groups, sort, runtimeMs: runtime, internet: internet, counted: now) }.value
    }

    /// The first torrent starts to look for peers while the page is read. Not
    /// on mobile data, nor while something plays.
    private func warm() async {
        guard video != nil else { return }
        try? await Task.sleep(nanoseconds: 1_500_000_000)
        for _ in 0..<8 where waiting { try? await Task.sleep(nanoseconds: 500_000_000) }
        guard !Task.isCancelled, !player.open, let first = ranked.first(where: { $0.stream.playable })?.stream,
              first.kind == "torrent", let url = first.url.flatMap({ URL(string: $0) }) else { return }
        var request = URLRequest(url: url)
        request.httpMethod = "HEAD"
        request.allowsExpensiveNetworkAccess = false
        _ = try? await URLSession.shared.data(for: request)
    }

    private func header(_ meta: Meta?, _ width: CGFloat) -> some View {
        ZStack(alignment: .bottom) {
            RemoteImage(url: meta?.background ?? meta?.poster)
            LinearGradient(stops: [.init(color: .clear, location: 0.4), .init(color: theme.background, location: 1)], startPoint: .top, endPoint: .bottom)
            if let logo = meta?.logo { RemoteImage(url: logo, fill: false).frame(width: width * 0.6, height: 80).padding(16) }
        }
        .frame(width: width, height: width * 10 / 16)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(meta?.name.unescaped ?? "")
    }

    private func info(_ meta: Meta) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            if meta.logo == nil { Text(meta.name.unescaped).font(.system(size: 24, weight: .bold)) }
            Text([meta.runtime, meta.releaseInfo, meta.imdbRating.map { "IMDb \($0)" }].compactMap { $0 }.joined(separator: "  ·  ")).foregroundColor(theme.muted)
            if let description = meta.description { Text(description.unescaped).font(.system(size: 14)) }
            tags(meta.genres)
            if !meta.cast.isEmpty {
                Text(t("cast")).font(.system(size: 13)).foregroundColor(theme.muted)
                tags(Array(meta.cast.prefix(12)))
            }
            ListButtons(title: meta.preview)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 16).padding(.bottom, 8)
    }

    @ViewBuilder private func tags(_ values: [String]) -> some View {
        if !values.isEmpty {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(Array(values.enumerated()), id: \.offset) { _, value in
                        Text(value).font(.system(size: 13, weight: .medium)).padding(.horizontal, 14).padding(.vertical, 6).background(Capsule().fill(theme.surface))
                    }
                }
            }
        }
    }

    @ViewBuilder private var related: some View {
        if !franchise.isEmpty { PosterRow(title: t("same_franchise"), items: franchise) }
        if !similar.isEmpty { PosterRow(title: t("more_like_this"), items: similar) }
        if let director, !director.films.isEmpty { PosterRow(title: t("more_from_director", director.name), items: director.films) }
    }

    // MARK: Episodes, then sources

    @ViewBuilder private func choices(_ meta: Meta) -> some View {
        if meta.isSeries, let episode = meta.videos.first(where: { $0.id == video }) {
            Button { video = nil } label: {
                HStack {
                    Image(systemName: "chevron.left")
                    Text(heading(episode)).font(.system(size: 16, weight: .medium)).lineLimit(1)
                }
                .padding(.horizontal, 16).frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            sources
        } else if meta.isSeries {
            episodes(meta.videos)
        } else {
            sources
        }
    }

    private func heading(_ episode: Video) -> String {
        var parts: [String] = []
        if let s = episode.season, let e = episode.episode { parts.append("S\(s) E\(e)") }
        if !episode.title.isEmpty { parts.append(episode.title.unescaped) }
        return parts.joined(separator: "  ·  ")
    }

    @ViewBuilder private func episodes(_ videos: [Video]) -> some View {
        let all = Set(videos.compactMap(\.season)).sorted()
        // The specials last.
        let seasons = all.filter { $0 > 0 } + all.filter { $0 == 0 }
        let current = season ?? seasons.first
        if seasons.count > 1 {
            Chips { ForEach(seasons, id: \.self) { s in Chip(s == 0 ? t("specials") : t("season", s), s == current) { season = s } } }
        }
        ForEach(Array(videos.filter { current == nil || $0.season == current }.enumerated()), id: \.offset) { _, one in
            Button { video = one.id } label: { row(one) }.buttonStyle(.plain)
        }
    }

    private func row(_ one: Video) -> some View {
        HStack(spacing: 12) {
            RemoteImage(url: one.thumbnail).background(theme.surface).frame(width: 120, height: 67.5).clipShape(RoundedRectangle(cornerRadius: 8))
            VStack(alignment: .leading, spacing: 4) {
                Text((one.episode.map { "\($0). " } ?? "") + one.title.unescaped).fontWeight(.medium).lineLimit(2)
                if let released = one.released { Text(released.prefix(10)).font(.system(size: 12)).foregroundColor(theme.muted) }
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 16).padding(.vertical, 8).contentShape(Rectangle())
    }

    @ViewBuilder private var sources: some View {
        let groups = groups
        if groups.isEmpty {
            ProgressView().frame(maxWidth: .infinity).padding(24)
        } else {
            if !ranked.isEmpty, type != "tv", let remaining = details?.remaining {
                EndsAt(seconds: remaining / 1000).foregroundColor(theme.muted).padding(.horizontal, 16).padding(.vertical, 6)
            }
            Chips { ForEach(StreamSort.allCases) { one in Chip(one.label, one == sort) { sort = one } } }
            ForEach(Array(groups.filter { $0.state == "loading" }.enumerated()), id: \.offset) { _, group in
                Text(t("addon_loading", group.addon)).font(.system(size: 13)).foregroundColor(theme.muted).padding(.horizontal, 16).padding(.vertical, 6)
            }
            if ranked.isEmpty, !waiting {
                Notice(text: t(groups.allSatisfy { $0.state == "error" } ? "streams_failed" : "streams_none"))
            }
            ForEach(ranked) { one in SourceCard(source: one, flags: flags[one.stream.audioText] ?? []) { open(one) } }
        }
    }

    private func open(_ one: Ranked) {
        if one.stream.playable {
            let list = ranked.filter { $0.stream.playable }
            player.play(list, at: list.firstIndex { $0.id == one.id } ?? 0)
        } else if let page = (one.stream.externalUrl ?? one.stream.url).flatMap({ URL(string: $0) }) {
            UIApplication.shared.open(page)
        }
    }
}

private extension Stream {
    /// What the addon wrote of it: its languages are read from it.
    var audioText: String { [name, description].compactMap { $0 }.joined(separator: "\n") }
}

private struct SourceCard: View {
    let source: Ranked
    let flags: [String]
    let play: () -> Void
    @Environment(\.theme) private var theme

    var body: some View {
        let info = source.info, stream = source.stream
        Button(action: play) {
            HStack(alignment: .top, spacing: 12) {
                Image(systemName: stream.playable ? "play.fill" : "arrow.up.right").font(.system(size: 14)).foregroundColor(.white)
                    .frame(width: 32, height: 32).background(Circle().fill(Color(hex: "22B365")))
                VStack(alignment: .leading, spacing: 5) {
                    HStack(spacing: 8) {
                        Text((stream.name ?? source.addon).replacingOccurrences(of: "\n", with: " ")).fontWeight(.semibold).lineLimit(1)
                        Spacer(minLength: 0)
                        if !flags.isEmpty {
                            Text((flags.prefix(4) + (flags.count > 4 ? ["+\(flags.count - 4)"] : [])).joined(separator: " "))
                                .font(.system(size: 14)).foregroundColor(theme.muted).fixedSize()
                        }
                    }
                    if !info.badges.isEmpty { badges(info) }
                    Group {
                        if let title = info.title { Text(title).lineLimit(2) }
                        if !info.facts.isEmpty { Text(info.facts.joined(separator: "  ·  ")) }
                        if info.title == nil, info.facts.isEmpty, let text = stream.description { Text(text).lineLimit(4) }
                    }
                    .font(.system(size: 13)).foregroundColor(theme.muted)
                    if let warning = info.warning { Text(warning.label).font(.system(size: 13)).foregroundColor(Color(hex: theme.light ? "7A5200" : "E8B04B")) }
                }
                .multilineTextAlignment(.leading)
                Spacer(minLength: 0)
            }
            .padding(14).background(RoundedRectangle(cornerRadius: 12).fill(theme.modal)).contentShape(Rectangle())
        }
        .buttonStyle(.plain).padding(.horizontal, 16).padding(.vertical, 5)
    }

    private func badges(_ info: StreamInfo) -> some View {
        HStack(spacing: 6) {
            ForEach(Array(info.badges.enumerated()), id: \.offset) { i, badge in
                let strong = i == 0 && info.resolution != nil
                Text(badge).font(.system(size: 12, weight: strong ? .semibold : .medium)).lineLimit(1)
                    .foregroundColor(strong ? theme.text : theme.muted).padding(.horizontal, 7).padding(.vertical, 2)
                    .background(RoundedRectangle(cornerRadius: 6).fill(strong ? theme.accent.opacity(0.22) : theme.text.opacity(0.07)))
            }
        }
    }
}

private struct ListButtons: View {
    let title: Preview
    @ObservedObject private var lists = CustomLists.shared
    @Environment(\.theme) private var theme

    var body: some View {
        HStack(spacing: 8) {
            ForEach(CustomLists.Kind.allCases, id: \.self) { kind in
                let on = lists.contains(kind, title.id)
                Button { lists.toggle(kind, title) } label: {
                    VStack(spacing: 4) {
                        Image(systemName: kind.icon).symbolVariant(on ? .fill : .none).font(.system(size: 18)).frame(height: 22)
                        Text(kind.label).font(.system(size: 12)).lineLimit(1).minimumScaleFactor(0.8)
                    }
                    .foregroundColor(on ? theme.accent : theme.text).frame(maxWidth: .infinity, minHeight: 52)
                    .background(RoundedRectangle(cornerRadius: 10).fill(theme.surface))
                }
                .buttonStyle(.plain).accessibilityAddTraits(on ? .isSelected : [])
            }
        }
    }
}
