import SwiftUI

/// The row a channel was picked in: the player's buttons go along it.
@MainActor
enum Lineup {
    static var channels: [Preview] = []

    static func contains(_ id: String?) -> Bool { channels.count > 1 && channels.contains { $0.id == id } }

    static func step(_ by: Int) {
        guard let at = channels.firstIndex(where: { $0.id == Core.shared.player?.videoId }) else { return }
        let next = channels[(at + by + channels.count) % channels.count]
        Task {
            Core.shared.send(Action.details(next.type, next.id, video: next.id), .details)
            // Its first source, once an addon answers.
            for _ in 0..<40 {
                try? await Task.sleep(nanoseconds: 250_000_000)
                guard let details = Core.shared.details, details.selectedVideoId == next.id else { continue }
                let list = Ranked.list(details.streamGroups, .recommended, runtimeMs: nil, internet: NetworkSpeed.mbps).filter { $0.stream.playable }
                if !list.isEmpty {
                    Player.shared.play(list, at: 0)
                    return
                }
            }
            Toasts.shared.show(t("no_more_streams"))
        }
    }
}

/// What is on now, from the addon's own guide.
private actor Guide {
    static let shared = Guide()

    struct Programme: Decodable {
        let title: String?
        let name: String?
        let startTime: String?
        let endTime: String?
    }

    struct OnAir {
        let title: String
        let part: Double
        let minutes: Int
    }

    private struct Reply: Decodable {
        struct Channel: Decodable { let videos: [Programme]? }
        let meta: Channel?
    }

    private var known: [String: (at: Date, list: [Programme])] = [:]

    func onAir(_ addon: String, _ channel: Preview) async -> OnAir? {
        let base = addon.replacingOccurrences(of: "/manifest.json", with: "")
        let key = "\(base)/meta/\(channel.type.escaped)/\(channel.id.escaped).json"
        if known[key].map({ -$0.at.timeIntervalSinceNow > 300 }) ?? true {
            var list: [Programme] = []
            if let url = URL(string: key), let (data, _) = try? await URLSession.shared.data(from: url) {
                list = (try? JSONDecoder().decode(Reply.self, from: data))?.meta?.videos ?? []
            }
            known[key] = (Date(), list)
        }
        let now = Date(), plain = ISO8601DateFormatter(), exact = ISO8601DateFormatter()
        exact.formatOptions.insert(.withFractionalSeconds)
        func date(_ text: String?) -> Date? { text.flatMap { plain.date(from: $0) ?? exact.date(from: $0) } }
        for one in known[key]?.list ?? [] {
            guard let start = date(one.startTime), let end = date(one.endTime), start <= now, now < end else { continue }
            let title = one.title ?? one.name ?? ""
            // stremio-livetv fills days without a schedule with this.
            guard !title.isEmpty, title != "Sem programação" else { return nil }
            return OnAir(title: title, part: now.timeIntervalSince(start) / end.timeIntervalSince(start), minutes: Int(end.timeIntervalSince(now) / 60) + 1)
        }
        return nil
    }
}

struct LiveScreen: View {
    @ObservedObject private var core = Core.shared

    var body: some View {
        let rows = (core.search?.catalogs ?? []).filter { $0.type == "tv" && !$0.items.isEmpty }
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 8) {
                if rows.isEmpty { Notice(text: t("live_empty")) }
                ForEach(rows) { row in
                    SectionTitle(text: row.title)
                    ScrollView(.horizontal, showsIndicators: false) {
                        LazyHStack(alignment: .top, spacing: 10) {
                            ForEach(Array(row.items.enumerated()), id: \.offset) { _, channel in
                                NavigationLink(value: Route.details(type: channel.type, id: channel.id, video: channel.id, autoplay: true)) {
                                    ChannelCard(channel: channel, addon: String(row.key.prefix { $0 != "|" }))
                                }
                                .buttonStyle(.plain)
                                .simultaneousGesture(TapGesture().onEnded { Lineup.channels = row.items })
                            }
                        }
                        .padding(.horizontal, 16)
                    }
                }
            }
            .padding(.bottom, 16)
        }
        .navigationTitle(t("live_tv")).navigationBarTitleDisplayMode(.inline)
        .onAppear {
            core.send(Action.live, .search)
            core.send(Action.range(0, 40), .search)
        }
    }
}

private struct ChannelCard: View {
    let channel: Preview
    let addon: String
    @State private var now: Guide.OnAir?
    @Environment(\.theme) private var theme

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            Poster(item: Preview(id: channel.id, type: channel.type, name: channel.name, poster: channel.poster, shape: "landscape"), width: 160)
            Text(channel.name).font(.system(size: 13)).lineLimit(1)
            if let now {
                Text(now.title).font(.system(size: 12)).foregroundColor(theme.muted).lineLimit(1)
                Bar(part: now.part, over: theme.surface)
                Text(t("minutes_left", now.minutes)).font(.system(size: 11)).foregroundColor(theme.muted)
            }
        }
        .frame(width: 160)
        .task(id: channel.id) {
            try? await Task.sleep(nanoseconds: 300_000_000)
            while !Task.isCancelled {
                now = await Guide.shared.onAir(addon, channel)
                try? await Task.sleep(nanoseconds: 30_000_000_000)
            }
        }
    }
}
