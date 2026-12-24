import SwiftUI

struct HomeScreen: View {
    @ObservedObject private var core = Core.shared
    @ObservedObject private var lists = CustomLists.shared
    @State private var recommended: [Preview] = []
    /// Rows asked for up to here: the core only fetches what is asked.
    @State private var asked = 0
    @State private var gaveUp = false

    private var history: [Watched] { core.library?.history ?? [] }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 8) {
                if let items = core.continueWatching?.items, !items.isEmpty { PosterRow(title: t("continue_watching"), items: items) }
                if !recommended.isEmpty { PosterRow(title: t("recommended_for_you"), items: recommended) }
                ForEach(Array((core.board?.catalogs ?? []).enumerated()), id: \.element.key) { i, row in
                    Group {
                        if !row.items.isEmpty {
                            PosterRow(title: row.title, items: row.items)
                        } else if !gaveUp, row.state != "error", row.state != "ready" {
                            LoadingRow(title: row.title)
                        } else {
                            Color.clear.frame(height: 1)
                        }
                    }
                    .onAppear { ask(i + 4) }
                }
            }
            .padding(.vertical, 12)
        }
        .toolbar(.hidden, for: .navigationBar)
        .refreshable { load() }
        .task { if asked == 0 { load() } }
        .task {
            // An addon that never answers does not leave its row waiting forever.
            try? await Task.sleep(nanoseconds: 15_000_000_000)
            gaveUp = true
        }
        .onChange(of: core.profile?.user?.id) { _ in load() }
        .task(id: "\(history.count)|\(lists.abandoned.count)") {
            guard !history.isEmpty else { return }
            recommended = await Taste.shared.recommended(history, abandoned: lists.abandoned)
        }
    }

    private func load() {
        asked = 0
        core.send(Action.library, .library)
        core.send(Action.board, .board)
        ask(6)
    }

    private func ask(_ end: Int) {
        guard end > asked else { return }
        core.send(Action.range(asked, end), .board)
        asked = end
    }
}

struct SearchScreen: View {
    @ObservedObject private var core = Core.shared
    @State private var text = ""
    @Environment(\.theme) private var theme

    var body: some View {
        let term = text.trimmingCharacters(in: .whitespaces)
        VStack(spacing: 0) {
            HStack {
                Image(systemName: "magnifyingglass").foregroundColor(theme.muted)
                TextField(t("search_hint"), text: $text).submitLabel(.search).autocorrectionDisabled()
                if !text.isEmpty {
                    Button { text = "" } label: { Image(systemName: "xmark.circle.fill").foregroundColor(theme.muted).frame(width: 44, height: 44) }
                        .buttonStyle(.plain).accessibilityLabel(t("a11y_close"))
                }
            }
            .padding(.leading, 14).frame(minHeight: 48).background(RoundedRectangle(cornerRadius: 12).fill(theme.surface)).padding(16)
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 8) {
                    if term.count >= 2 {
                        ForEach((core.search?.catalogs ?? []).filter { !$0.items.isEmpty }) { PosterRow(title: $0.title, items: $0.items) }
                    }
                }
                .padding(.bottom, 16)
            }
            .scrollDismissesKeyboard(.immediately)
        }
        .toolbar(.hidden, for: .navigationBar)
        .task(id: term) {
            guard term.count >= 2 else { return }
            try? await Task.sleep(nanoseconds: 400_000_000)
            guard !Task.isCancelled else { return }
            core.send(Action.search(term), .search)
            core.send(Action.range(0, 30), .search)
        }
    }
}

struct LibraryScreen: View {
    @ObservedObject private var core = Core.shared
    @ObservedObject private var lists = CustomLists.shared
    @Environment(\.theme) private var theme

    var body: some View {
        let items = core.library?.items ?? []
        let guest = core.profile != nil && core.profile?.user == nil
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 8) {
                SectionTitle(text: t("tab_library"))
                if items.isEmpty {
                    Notice(text: t(guest ? "library_empty" : "library_empty_account"))
                } else if guest {
                    Text(t("library_guest_local")).font(.system(size: 13)).foregroundColor(theme.muted).padding(.horizontal, 16)
                }
                ForEach(CustomLists.Kind.allCases, id: \.self) { kind in
                    if !lists.items(kind).isEmpty { PosterRow(title: kind.label, items: lists.items(kind).map(\.preview)) }
                }
                PosterGrid(items: items)
            }
        }
        .toolbar(.hidden, for: .navigationBar)
        .onAppear { core.send(Action.library, .library) }
    }
}

struct PosterGrid: View {
    let items: [Preview]
    var last: () -> Void = {}
    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 104), spacing: 10)], spacing: 12) {
            ForEach(Array(items.enumerated()), id: \.offset) { i, item in
                NavigationLink(value: Route.title(item)) { Poster(item: item) }.buttonStyle(.plain)
                    .onAppear { if i >= items.count - 9 { last() } }
            }
        }
        .padding(16)
    }
}

/// The addons' catalogs, with filters of our own over what they list.
struct DiscoverScreen: View {
    private struct Filters: Codable, Equatable {
        var year = "any"
        var runtime = "any"
        var rating = "any"
        var state = "any"
    }

    @ObservedObject private var core = Core.shared
    @State private var filters = Preferences.json("discover.filters", as: Filters.self) ?? Filters()
    @State private var askedAt = -1

    private func fits(_ item: Discover.Item) -> Bool {
        let year = item.releaseInfo.flatMap { Int($0.prefix(4)) }
        let minutes = item.runtime.flatMap { $0.firstMatch(#"(\d+)"#) }.flatMap { Int($0) }
        if filters.year == "older" {
            guard let year, year < 2000 else { return false }
        } else if let first = Int(filters.year) {
            guard let year, year >= first else { return false }
        }
        if let most = Int(filters.runtime) { guard let minutes, minutes <= most else { return false } }
        if let least = Double(filters.rating) { guard let rating = item.rating.flatMap({ Double($0) }), rating >= least else { return false } }
        switch filters.state {
        case "unwatched": return !item.watched
        case "inLibrary": return item.inLibrary
        case "notInLibrary": return !item.inLibrary
        default: return true
        }
    }

    var body: some View {
        let discover = core.discover
        let items = (discover?.items ?? []).filter(fits).map(\.preview)
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                Chips {
                    NavigationLink(value: Route.live) { LineLabel(t("live_tv")) }.buttonStyle(.plain)
                    pick("filter_type", discover?.types ?? [])
                    pick("filter_catalog", discover?.catalogs ?? [])
                    pick("filter_genre", discover?.genres ?? [])
                }
                .padding(.vertical, 8)
                Chips {
                    filter("filter_year", $filters.year, [("2020", "2020+"), ("2010", "2010+"), ("2000", "2000+"), ("older", t("filter_older"))])
                    filter("filter_runtime", $filters.runtime, [30, 60, 120].map { (String($0), t("filter_up_to_minutes", $0)) })
                    filter("filter_rating", $filters.rating, ["6", "7", "8"].map { ($0, $0 + "+") })
                    filter("filter_state", $filters.state, [
                        ("unwatched", t("filter_unwatched")), ("inLibrary", t("filter_in_library")), ("notInLibrary", t("filter_not_in_library")),
                    ])
                }
                PosterGrid(items: items, last: next)
                if discover?.state == "loading" || discover == nil {
                    ProgressView().frame(maxWidth: .infinity).padding(24)
                } else if items.isEmpty {
                    // The filters may have left none of this page: the next one may.
                    Notice(text: t("not_found")).task(id: discover?.items.count) { next() }
                }
            }
        }
        .toolbar(.hidden, for: .navigationBar)
        .onAppear { if core.discover?.types.isEmpty != false { core.send(Action.discover(nil), .discover) } }
        .onChange(of: filters) { Preferences.save("discover.filters", $0) }
    }

    private func next() {
        guard let discover = core.discover, discover.hasMore, discover.state != "loading", askedAt != discover.items.count else { return }
        askedAt = discover.items.count
        core.send(Action.nextPage, .discover)
    }

    private func name(_ title: String, _ option: Option) -> String {
        let known = title == "filter_type" && ["movie", "series", "channel", "tv"].contains(option.label)
        let name = known ? t("type_\(option.label)") : option.label.prefix(1).uppercased() + option.label.dropFirst()
        return option.addon.map { "\(name) · \($0)" } ?? name
    }

    private func pick(_ title: String, _ options: [Option]) -> some View {
        Menu {
            ForEach(Array(options.enumerated()), id: \.offset) { _, option in
                Button {
                    askedAt = -1
                    core.send(Action.discover(option.request), .discover)
                } label: {
                    if option.selected { Label(name(title, option), systemImage: "checkmark") } else { Text(name(title, option)) }
                }
            }
        } label: {
            LineLabel(options.first(where: \.selected).map { name(title, $0) } ?? t(title))
        }
        .disabled(options.isEmpty)
    }

    private func filter(_ title: String, _ value: Binding<String>, _ options: [(String, String)]) -> some View {
        Menu {
            Picker(t(title), selection: value) {
                Text(t("filter_any")).tag("any")
                ForEach(options, id: \.0) { Text($0.1).tag($0.0) }
            }
        } label: {
            LineLabel(options.first { $0.0 == value.wrappedValue }?.1 ?? t(title))
        }
    }
}
