import SwiftUI

/// Stremio Fork for iPhone and iPad: SwiftUI over the Rust core of the Android
/// app (ios/core), which also plays torrents on the phone itself.
@main
struct StremioFork: App {
    @ObservedObject private var core = Core.shared
    @Environment(\.scenePhase) private var phase

    init() { Core.shared.start() }

    private var theme: Theme { Theme.named(core.profile?.text("interfaceTheme")) }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(\.theme, theme)
                .tint(theme.accent)
                .foregroundColor(theme.text)
                .preferredColorScheme(theme.light ? .light : .dark)
                .onChange(of: phase) { if $0 == .active { core.revive() } }
        }
    }
}

enum Route: Hashable {
    /// `video`: the episode (or the film itself) whose sources to list.
    case details(type: String, id: String, video: String?, autoplay: Bool = false)
    case addons, stats, live

    /// A film goes straight to its sources.
    static func title(_ one: Preview) -> Route { .details(type: one.type, id: one.id, video: one.type == "movie" ? one.id : nil) }
}

struct RootView: View {
    enum Tab: String, CaseIterable {
        case home, discover, search, library, settings
        var icon: String {
            switch self {
            case .home: return "house"
            case .discover: return "safari"
            case .search: return "magnifyingglass"
            case .library: return "books.vertical"
            case .settings: return "gearshape"
            }
        }
    }

    @ObservedObject private var core = Core.shared
    @ObservedObject private var player = Player.shared
    @ObservedObject private var toasts = Toasts.shared
    @State private var tab = Tab.home
    @Environment(\.theme) private var theme

    var body: some View {
        ZStack {
            theme.background.ignoresSafeArea()
            if core.started {
                TabView(selection: $tab) {
                    ForEach(Tab.allCases, id: \.self) { one in
                        Screens(tab: one)
                            .toolbarBackground(theme.modal, for: .tabBar)
                            .toolbarBackground(.visible, for: .tabBar)
                            .tabItem { Label(t("tab_\(one.rawValue)"), systemImage: one.icon) }
                            .tag(one)
                    }
                }
            } else if let failure = core.failure {
                Text(failure).padding()
            } else {
                ProgressView()
            }
            if player.open { PlayerLayer() }
            if let text = toasts.text {
                Text(text).font(.system(size: 14)).foregroundColor(.white).multilineTextAlignment(.center)
                    .padding(.horizontal, 16).padding(.vertical, 10).background(RoundedRectangle(cornerRadius: 12).fill(.black.opacity(0.8)))
                    .frame(maxHeight: .infinity, alignment: .bottom).padding(.bottom, 90).padding(.horizontal, 24)
                    .allowsHitTesting(false).transition(.opacity)
            }
        }
        .animation(.easeOut(duration: 0.2), value: toasts.text)
        .onChange(of: core.problem) { problem in
            guard let problem else { return }
            toasts.show(problem)
            core.problem = nil
        }
    }
}

/// A tab and what was opened from it.
private struct Screens: View {
    let tab: RootView.Tab
    @State private var path: [Route] = []
    @Environment(\.theme) private var theme

    var body: some View {
        NavigationStack(path: $path) {
            root.background(alignment: .top) { SeasonLights(theme: theme).ignoresSafeArea(edges: .top) }.themed()
                .navigationDestination(for: Route.self) { route in
                    Group {
                        switch route {
                        case .details(let type, let id, let video, let autoplay): DetailsScreen(type: type, id: id, video: video, autoplay: autoplay)
                        case .addons: AddonsScreen()
                        case .stats: StatsScreen()
                        case .live: LiveScreen()
                        }
                    }
                    .themed()
                }
        }
    }

    @ViewBuilder private var root: some View {
        switch tab {
        case .home: HomeScreen()
        case .discover: DiscoverScreen()
        case .search: SearchScreen()
        case .library: LibraryScreen()
        case .settings: SettingsScreen()
        }
    }
}

private struct Themed: ViewModifier {
    @Environment(\.theme) private var theme
    func body(content: Content) -> some View {
        content.background(theme.background.ignoresSafeArea()).foregroundColor(theme.text)
            .toolbarBackground(theme.background, for: .navigationBar)
    }
}

extension View {
    func themed() -> some View { modifier(Themed()) }
}
