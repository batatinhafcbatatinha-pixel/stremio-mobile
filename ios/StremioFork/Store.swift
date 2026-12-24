import Foundation

/// The text for `key` in the phone's language: the Android app's strings
/// (ios/strings.py) and ios/strings/*.
func t(_ key: String, _ args: CVarArg...) -> String {
    let text = NSLocalizedString(key, comment: "")
    return args.isEmpty ? text : String(format: text, locale: .current, arguments: args)
}

/// What this phone keeps on its own.
enum Preferences {
    static let store = UserDefaults.standard

    /// The work the phone does by itself while playing: on unless turned off.
    enum Own: String, CaseIterable {
        case subtitles = "own.subtitles", scenes = "own.scenes", xray = "own.xray", intro = "own.intro"

        var on: Bool {
            get { Preferences.store.object(forKey: rawValue) as? Bool ?? true }
            nonmutating set { Preferences.store.set(newValue, forKey: rawValue) }
        }

        var label: String { t(rawValue.replacingOccurrences(of: ".", with: "_")) }
    }

    /// The optional service on a PC (stremio-subgen).
    static var companion: String {
        get { store.string(forKey: "companion") ?? "" }
        set { store.set(newValue.trimmingCharacters(in: .whitespaces), forKey: "companion") }
    }

    static func json<T: Decodable>(_ key: String, as type: T.Type) -> T? {
        store.data(forKey: key).flatMap { try? JSONDecoder().decode(type, from: $0) }
    }

    static func save<T: Encodable>(_ key: String, _ value: T) {
        store.set(try? JSONEncoder().encode(value), forKey: key)
    }
}

/// Addons turned off on this phone: they stay in the account, nothing is asked
/// of them and their sources do not show.
enum DisabledAddons {
    static var urls: [String] { Preferences.store.stringArray(forKey: "addons.disabled") ?? [] }

    static func contains(_ url: String) -> Bool { urls.contains(url) }

    @MainActor static func set(_ url: String, on: Bool) {
        let list = urls.filter { $0 != url } + (on ? [] : [url])
        Preferences.store.set(list, forKey: "addons.disabled")
        Task {
            _ = await Core.shared.ask("disable_addons", ["urls": .strings(list)])
            Core.shared.send(Action.board, .board)
            Core.shared.refreshFailing()
        }
    }
}

/// Favorites, "watch again" and "abandoned": this phone's own lists.
@MainActor
final class CustomLists: ObservableObject {
    static let shared = CustomLists()

    enum Kind: String, CaseIterable, Codable {
        case favorites, rewatch, abandoned
        var label: String { t("list_\(rawValue)") }
        var icon: String {
            switch self {
            case .favorites: return "star"
            case .rewatch: return "arrow.counterclockwise"
            case .abandoned: return "xmark.bin"
            }
        }
    }

    struct Item: Codable, Hashable {
        let id: String
        let type: String
        let name: String
        let poster: String?
        var preview: Preview { Preview(id: id, type: type, name: name, poster: poster) }
    }

    @Published private(set) var lists: [String: [Item]] = Preferences.json("lists.custom", as: [String: [Item]].self) ?? [:]

    func items(_ kind: Kind) -> [Item] { lists[kind.rawValue] ?? [] }
    func contains(_ kind: Kind, _ id: String) -> Bool { items(kind).contains { $0.id == id } }
    var abandoned: Set<String> { Set(items(.abandoned).map(\.id)) }

    func toggle(_ kind: Kind, _ title: Preview) {
        let item = Item(id: title.id, type: title.type, name: title.name, poster: title.poster)
        if contains(kind, item.id) {
            lists[kind.rawValue]?.removeAll { $0.id == item.id }
        } else {
            lists[kind.rawValue, default: []].insert(item, at: 0)
            // To watch again and given up on do not go together.
            let other: Kind? = kind == .rewatch ? .abandoned : kind == .abandoned ? .rewatch : nil
            if let other { lists[other.rawValue]?.removeAll { $0.id == item.id } }
        }
        Preferences.save("lists.custom", lists)
    }
}

/// The internet speed, learnt from playback as on Android (NetworkSpeed.kt):
/// a faster session raises it at once, a slower one lowers it gently.
enum NetworkSpeed {
    static let usual = 30.0
    private static var start: Double?
    private static var began = false
    private static var peak = 0.0
    private static var ceiling = Double.infinity

    static var mbps: Double { saved ?? usual }
    private static var saved: Double? {
        let value = Preferences.store.double(forKey: "network.mbps")
        return value > 0 ? value : nil
    }

    static func newSession() {
        began = false
        peak = 0
        ceiling = .infinity
    }

    static func record(bytesPerSecond: Double) {
        guard bytesPerSecond > 0 else { return }
        if !began {
            start = saved
            began = true
        }
        let mbps = min(bytesPerSecond * 8 / 1_000_000, ceiling)
        guard mbps > peak else { return }
        peak = mbps
        Preferences.store.set(start.map { max(mbps, $0 * 0.85 + mbps * 0.15) } ?? mbps, forKey: "network.mbps")
    }

    /// Playback stopped to load a file of this bitrate: the connection does not keep up with it.
    static func stalled(bitrate: Double) {
        guard bitrate > 0 else { return }
        ceiling = min(ceiling, bitrate * 0.9)
        peak = min(peak, ceiling)
        if mbps > ceiling { Preferences.store.set(ceiling, forKey: "network.mbps") }
    }
}

/// The audio and subtitle language chosen for a series, for its next episode.
enum TrackMemory {
    static let off = "off"

    static func series(_ videoId: String?) -> String? {
        guard let videoId, let colon = videoId.firstIndex(of: ":") else { return nil }
        return String(videoId[..<colon])
    }

    static func get(_ kind: String, _ series: String?) -> String? {
        series.flatMap { Preferences.store.string(forKey: "tracks.\(kind):\($0)") }
    }

    static func save(_ kind: String, _ series: String?, _ lang: String?) {
        guard let series else { return }
        Preferences.store.set(lang, forKey: "tracks.\(kind):\(series)")
    }
}

/// Language codes as addons and files write them, to one key each; the names
/// come from the Rust side, the same as the desktop app's.
enum Languages {
    private struct Entry: Decodable {
        let key: String
        let name: String
    }
    private static var known: [String: Entry] = [:]
    private static let lock = NSLock()

    private static func entry(_ code: String) -> Entry {
        lock.lock()
        defer { lock.unlock() }
        if let entry = known[code] { return entry }
        let found = (try? Rust.call("language", ["code": .string(code)], as: Entry.self)) ?? nil
        let entry = found ?? Entry(key: code, name: code.uppercased())
        known[code] = entry
        return entry
    }

    static func key(_ code: String?) -> String? {
        guard let code, !code.isEmpty else { return nil }
        return entry(code).key
    }

    static func name(_ code: String?) -> String {
        guard let code, !code.isEmpty else { return t("subtitles_other_language") }
        return entry(code).name
    }

    /// The account's subtitle languages in order; "Portuguese" means Brazil's first.
    static func order(_ profile: Profile?) -> [String] {
        let chosen = [profile?.text("subtitlesLanguage"), profile?.text("secondarySubtitlesLanguage")].compactMap(key)
        var out: [String] = []
        for language in chosen.isEmpty ? ["por"] : chosen {
            for one in language == "por" ? ["pob", "por"] : [language] where !out.contains(one) { out.append(one) }
        }
        return out
    }
}
