import SwiftUI

struct SettingsScreen: View {
    @ObservedObject private var core = Core.shared
    @State private var own = Dictionary(uniqueKeysWithValues: Preferences.Own.allCases.map { ($0, $0.on) })
    @State private var server = ""
    @State private var companion = Preferences.companion
    @State private var leaving = false
    @Environment(\.theme) private var theme

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Text(t("tab_settings")).font(.system(size: 24, weight: .bold))
                HStack(spacing: 8) {
                    NavigationLink(value: Route.addons) { LineLabel(t("addons")) }.buttonStyle(.plain)
                    NavigationLink(value: Route.stats) { LineLabel(t("stats_title")) }.buttonStyle(.plain)
                }
                themes
                account
                heading("playback")
                ForEach(Preferences.Own.allCases, id: \.self) { one in
                    Toggle(one.label, isOn: Binding(get: { own[one] ?? true }, set: {
                        own[one] = $0
                        one.on = $0
                    }))
                    .frame(minHeight: 44)
                }
                SubtitleStyle()
                servers
                LineButton(t("update_download")) { Task { await Update.download() } }
            }
            .padding(16)
        }
        .scrollDismissesKeyboard(.interactively)
        .toolbar(.hidden, for: .navigationBar)
        .onAppear { server = core.profile?.text("streamingServerUrl") ?? "" }
        .onChange(of: core.profile?.text("streamingServerUrl")) { server = $0 ?? "" }
    }

    private func heading(_ key: String) -> some View { Text(t(key)).font(.system(size: 17, weight: .semibold)).padding(.top, 8) }

    private var themes: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(t("theme_setting", theme.name)).font(.system(size: 15, weight: .medium))
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 10) { ForEach(Theme.all) { swatch($0) } }
            }
        }
    }

    private func swatch(_ one: Theme) -> some View {
        let chosen = one == theme
        return Button { core.setSetting("interfaceTheme", .string(one.id)) } label: {
            VStack(spacing: 5) {
                VStack(alignment: .leading, spacing: 4) {
                    Capsule().fill(one.accent).frame(width: 22, height: 5)
                    Capsule().fill(one.text).frame(width: 36, height: 4)
                    RoundedRectangle(cornerRadius: 3).fill(one.surface).frame(height: 16)
                }
                .padding(8).frame(width: 74, height: 52).background(RoundedRectangle(cornerRadius: 10).fill(one.background))
                .overlay(RoundedRectangle(cornerRadius: 10).stroke(chosen ? theme.accent : theme.text.opacity(0.18), lineWidth: chosen ? 2.5 : 1))
                Text(one.name).font(.system(size: 11)).lineLimit(1).frame(width: 78)
            }
            .padding(2)
        }
        .buttonStyle(.plain).accessibilityAddTraits(chosen ? .isSelected : [])
    }

    @ViewBuilder private var account: some View {
        if let user = core.profile?.user {
            Text(t("logged_in_as", user.email))
            LineButton(t("logout")) { leaving = true }
                .confirmationDialog(t("logout"), isPresented: $leaving) {
                    Button(t("logout"), role: .destructive) { core.send(Action.logout) }
                    Button(t("cancel"), role: .cancel) {}
                }
        } else {
            Login()
        }
    }

    private func saveServer() {
        guard let url = URL(string: server.trimmingCharacters(in: .whitespaces)), ["http", "https"].contains(url.scheme ?? ""), url.host != nil else {
            Toasts.shared.show(t("server_invalid"))
            return
        }
        core.setSetting("streamingServerUrl", .string(url.absoluteString))
    }

    @ViewBuilder private var servers: some View {
        heading("streaming_server")
        Text(core.server?.ready == true ? t("server_online", core.server?.baseUrl ?? "") : t("server_offline")).foregroundColor(theme.muted)
        Field(label: t("server_address"), hint: "http://127.0.0.1:11470/", text: $server).keyboardType(.URL)
        HStack(spacing: 8) {
            LineButton(t("save_server"), action: saveServer)
            LineButton(t("reload")) { core.send(Action.reloadServer, .server) }
        }
        if core.server?.baseUrl?.contains("127.0.0.1") == false {
            LineButton(t("server_phone")) { core.setSetting("streamingServerUrl", "http://127.0.0.1:11470/") }
        }
        if let settings = core.server?.settings { cache(settings) }
        Field(label: t("party_service"), hint: t("party_service_hint"), text: $companion).keyboardType(.URL)
        LineButton(t("companion_save")) { Companion.save(companion) }
        Text(t("companion_hint")).font(.system(size: 13)).foregroundColor(theme.muted)
    }

    private func cache(_ settings: JSON) -> some View {
        let size = settings["cacheSize"]?.number.map { "\(Int($0) >> 20) MiB" } ?? "∞"
        return Menu {
            ForEach([0, 256, 512, 1024, 2048, 5120, 10240], id: \.self) { mb in
                Button("\(mb) MiB") { core.send(Action.cache(settings, bytes: Int64(mb) << 20), .server) }
            }
        } label: {
            LineLabel("Cache · \(size)")
        }
    }
}

/// iOS does not let an app install another version of itself: this downloads the
/// latest release's .ipa in the browser, to install as the first time.
private enum Update {
    private struct Release: Decodable {
        struct Asset: Decodable {
            let name: String
            let browser_download_url: String
        }
        let assets: [Asset]
    }

    @MainActor static func download() async {
        let repo = "batatinhafcbatatinha-pixel/stremio-mobile/releases/latest"
        var page = "https://github.com/\(repo)"
        if let url = URL(string: "https://api.github.com/repos/\(repo)"),
           let (data, _) = try? await URLSession.shared.data(from: url),
           let release = try? JSONDecoder().decode(Release.self, from: data),
           let ipa = release.assets.first(where: { $0.name.hasSuffix(".ipa") }) {
            page = ipa.browser_download_url
        }
        if let url = URL(string: page) { _ = await UIApplication.shared.open(url) }
    }
}

/// E-mail and password, or a code approved in a browser.
private struct Login: View {
    @ObservedObject private var core = Core.shared
    @State private var email = ""
    @State private var password = ""
    @State private var linking = false
    @Environment(\.theme) private var theme

    private func enter() {
        guard !email.isEmpty, !password.isEmpty else { return }
        core.send(Action.login(email.trimmingCharacters(in: .whitespaces), password))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(t("login_hint")).foregroundColor(theme.muted)
            Field(label: t("email"), text: $email).keyboardType(.emailAddress).textContentType(.username)
            Field(label: t("password"), text: $password, secret: true).textContentType(.password).onSubmit(enter)
            FilledButton(t("login"), action: enter).disabled(email.isEmpty || password.isEmpty)
            if linking {
                code
            } else {
                LineButton(t("login_qr")) {
                    linking = true
                    core.send(Action.link, .link)
                }
            }
        }
    }

    private var picture: UIImage? {
        core.link?.qrcode?.components(separatedBy: "base64,").last.flatMap { Data(base64Encoded: $0) }.flatMap { UIImage(data: $0) }
    }

    private var code: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(t("login_qr_hint")).foregroundColor(theme.muted)
            if let picture {
                Image(uiImage: picture).resizable().interpolation(.none).frame(width: 180, height: 180).padding(8).background(Color.white)
            }
            if let code = core.link?.code { Text(code).font(.system(size: 28, weight: .bold)).foregroundColor(theme.accent).textSelection(.enabled) }
            if let link = core.link?.link, let url = URL(string: link) { Button(link) { UIApplication.shared.open(url) }.font(.system(size: 13)) }
        }
        .task(id: core.link?.code) {
            guard core.link?.code != nil else { return }
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 3_000_000_000)
                if !Task.isCancelled { core.send(Action.readLink, .link) }
            }
        }
        .onChange(of: core.link?.authKey) { if let key = $0 { core.send(Action.login(token: key)) } }
    }
}

/// The account's subtitles: the TV and the web follow.
private struct SubtitleStyle: View {
    @ObservedObject private var core = Core.shared

    private static let texts = [("#FFFFFFFF", "white"), ("#FFFF00FF", "yellow"), ("#00FFFFFF", "cyan"), ("#00FF00FF", "green"), ("#FF8800FF", "orange"), ("#000000FF", "black")]
    private static let backs = [("#00000000", "none"), ("#00000080", "black_translucent"), ("#000000FF", "black"), ("#FFFFFF80", "white_translucent")]
    private static let outlines = [("#000000FF", "black"), ("#00000000", "none"), ("#FFFFFFFF", "white")]

    private func color(_ key: String, _ fallback: String) -> String {
        let value = (core.profile?.text(key) ?? fallback).uppercased()
        return value.count == 7 ? value + "FF" : value
    }

    var body: some View {
        let size = Int(core.profile?.number("subtitlesSize") ?? 100)
        let height = Int(core.profile?.number("subtitlesOffset") ?? 0)
        let text = color("subtitlesTextColor", "#FFFFFFFF")
        let back = color("subtitlesBackgroundColor", "#00000000")
        let line = color("subtitlesOutlineColor", "#000000FF")
        VStack(alignment: .leading, spacing: 10) {
            Text(t("subtitles_style")).font(.system(size: 17, weight: .semibold)).padding(.top, 8)
            example(size, height, text, back, line)
            menu(t("subtitles_size_setting", size), [75, 100, 125, 150, 175, 200, 250].map { ("\($0)%", JSON.int($0)) }, "subtitlesSize")
            menu(t("subtitles_offset_setting", height), [0, 5, 10, 15, 20, 25, 30, 40, 50].map { ("\($0)%", JSON.int($0)) }, "subtitlesOffset")
            colors("subtitles_text_color", SubtitleStyle.texts, text, "subtitlesTextColor")
            colors("subtitles_background_color", SubtitleStyle.backs, back, "subtitlesBackgroundColor")
            colors("subtitles_outline_color", SubtitleStyle.outlines, line, "subtitlesOutlineColor")
        }
    }

    private func example(_ size: Int, _ height: Int, _ text: String, _ back: String, _ line: String) -> some View {
        GeometryReader { space in
            Text(t("subtitles_preview_line")).font(.system(size: space.size.height * 0.05 * CGFloat(size) / 100, weight: .semibold))
                .foregroundColor(Color(css: text)).shadow(color: Color(css: line), radius: 1).shadow(color: Color(css: line), radius: 1)
                .padding(.horizontal, 4).background(Color(css: back))
                .padding(.bottom, space.size.height * CGFloat(min(90, height)) / 100 + 4)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
        }
        .aspectRatio(16 / 9, contentMode: .fit)
        .background(LinearGradient(colors: [Color(hex: "6B8FB5"), Color(hex: "C9B48A"), Color(hex: "4E5B3A")], startPoint: .top, endPoint: .bottom))
        .clipShape(RoundedRectangle(cornerRadius: 8))
    }

    private func menu(_ label: String, _ options: [(String, JSON)], _ key: String) -> some View {
        Menu {
            ForEach(options, id: \.0) { option in Button(option.0) { core.setSetting(key, option.1) } }
        } label: {
            LineLabel(label)
        }
    }

    private func colors(_ title: String, _ options: [(String, String)], _ current: String, _ key: String) -> some View {
        let name = options.first { $0.0 == current }?.1 ?? "custom"
        return menu(t(title) + ": " + t("color_\(name)"), options.map { (t("color_\($0.1)"), JSON.string($0.0)) }, key)
    }
}

struct StatsScreen: View {
    @ObservedObject private var core = Core.shared
    @State private var portrait: Taste.Portrait?
    @Environment(\.theme) private var theme

    private struct Month: Identifiable {
        let id: String
        let name: String
        let hours: Double
    }

    private var history: [Watched] { (core.library?.history ?? []).filter { $0.overallTimeWatched > 0 || $0.finished } }

    /// Hours by month of the last watch: all that the account keeps.
    private var months: [Month] {
        let calendar = Calendar.current, names = DateFormatter()
        names.dateFormat = "MMM"
        return (0..<12).reversed().map { back in
            let month = calendar.date(byAdding: .month, value: -back, to: Date()) ?? Date()
            let prefix = String(format: "%04d-%02d", calendar.component(.year, from: month), calendar.component(.month, from: month))
            let hours = history.filter { $0.lastWatched?.hasPrefix(prefix) == true }.reduce(0.0) { $0 + $1.overallTimeWatched / 3_600_000 }
            return Month(id: prefix, name: names.string(from: month), hours: hours)
        }
    }

    var body: some View {
        let history = history
        let hours = history.reduce(0.0) { $0 + $1.overallTimeWatched } / 3_600_000
        let year = String(Calendar.current.component(.year, from: Date()))
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                HStack {
                    figure("\(Int(hours)) h", "stats_watched")
                    figure("\(history.count)", "stats_titles")
                    figure("\(history.filter { $0.lastWatched?.hasPrefix(year) == true }.count)", "stats_this_year")
                }
                Text(t("stats_months")).font(.system(size: 17, weight: .semibold))
                chart
                bars("stats_genres", portrait?.genres ?? [])
                bars("stats_people", portrait?.people ?? [])
                Text(t("stats_top")).font(.system(size: 17, weight: .semibold))
                ForEach(history.sorted { $0.overallTimeWatched > $1.overallTimeWatched }.prefix(10), id: \.id) { one in
                    NavigationLink(value: Route.title(one.preview)) {
                        HStack {
                            Text(one.name.unescaped).lineLimit(1)
                            Spacer()
                            Text(String(format: "%.1f h", one.overallTimeWatched / 3_600_000)).foregroundColor(theme.muted).monospacedDigit()
                        }
                        .frame(minHeight: 44).contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(16)
        }
        .navigationTitle(t("stats_title")).navigationBarTitleDisplayMode(.inline)
        .task { portrait = await Taste.shared.portrait(of: core.library?.history ?? []) }
    }

    private var chart: some View {
        let months = months
        let most = max(1, months.map(\.hours).max() ?? 1)
        return HStack(alignment: .bottom, spacing: 6) {
            ForEach(months) { month in
                VStack(spacing: 4) {
                    RoundedRectangle(cornerRadius: 3).fill(theme.accent).frame(height: max(2, 100 * month.hours / most))
                    Text(month.name.prefix(3)).font(.system(size: 10)).foregroundColor(theme.muted).lineLimit(1)
                }
                .frame(maxWidth: .infinity).accessibilityElement(children: .ignore).accessibilityLabel("\(month.name): \(Int(month.hours)) h")
            }
        }
        .frame(height: 122, alignment: .bottom)
    }

    private func figure(_ value: String, _ label: String) -> some View {
        VStack(alignment: .leading) {
            Text(value).font(.system(size: 28, weight: .bold)).monospacedDigit()
            Text(t(label)).font(.system(size: 13)).foregroundColor(theme.muted)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder private func bars(_ title: String, _ values: [Taste.Weighted]) -> some View {
        if let top = values.first {
            Text(t(title)).font(.system(size: 17, weight: .semibold))
            ForEach(values.prefix(6), id: \.self) { one in
                VStack(alignment: .leading, spacing: 4) {
                    Text(one.name).font(.system(size: 14))
                    Bar(part: one.weight / top.weight, over: theme.surface)
                }
            }
        }
    }
}
