import Foundation

// The core's views (core/src/app/view.rs), as they come.

struct Preview: Decodable, Identifiable, Hashable {
    let id: String
    let type: String
    let name: String
    var poster: String?
    var shape: String?
    /// 0 to 100, for a title being watched.
    var progress: Double?
    var videoId: String?
}

struct Catalogs: Decodable {
    struct Row: Decodable, Identifiable {
        let key: String
        let title: String
        let type: String
        let state: String
        let items: [Preview]
        var id: String { key }
    }
    let catalogs: [Row]
}

struct ContinueWatching: Decodable {
    let items: [Preview]
}

struct Watched: Decodable {
    let id: String
    let type: String
    let name: String
    let poster: String?
    let removed: Bool
    let temp: Bool
    let overallTimeWatched: Double
    let timesWatched: Int
    let flaggedWatched: Int
    let lastWatched: String?

    var finished: Bool { timesWatched > 0 || flaggedWatched > 0 }
    var preview: Preview { Preview(id: id, type: type, name: name, poster: poster) }
}

struct Library: Decodable {
    let items: [Preview]
    let history: [Watched]
}

struct Option: Decodable, Identifiable {
    let label: String
    var addon: String?
    let selected: Bool
    let request: JSON
    var id: String { "\(addon ?? "")|\(label)" }
}

struct Discover: Decodable {
    struct Item: Decodable, Identifiable {
        let id: String
        let type: String
        let name: String
        let poster: String?
        let shape: String?
        let releaseInfo: String?
        let runtime: String?
        let rating: String?
        let inLibrary: Bool
        let watched: Bool
        var preview: Preview { Preview(id: id, type: type, name: name, poster: poster, shape: shape) }
    }
    let types: [Option]
    let catalogs: [Option]
    let genres: [Option]
    let items: [Item]
    let state: String
    let hasMore: Bool
}

struct Video: Decodable, Identifiable {
    let id: String
    let title: String
    let season: Int?
    let episode: Int?
    let released: String?
    let thumbnail: String?
    let overview: String?
}

struct Meta: Decodable {
    let id: String
    let type: String
    let name: String
    let poster: String?
    let background: String?
    let logo: String?
    let description: String?
    let releaseInfo: String?
    let runtime: String?
    let imdbRating: String?
    let genres: [String]
    let cast: [String]
    let directors: [String]
    let videos: [Video]

    var isSeries: Bool { videos.count > 1 || (type == "series" && !videos.isEmpty) }
    var isAnimation: Bool { genres.contains { ["animation", "animação", "animacao"].contains($0.lowercased()) } }
    var preview: Preview { Preview(id: id, type: type, name: name, poster: poster) }

    /// "92 min", "1h 32min", "2h", in milliseconds.
    var runtimeMs: Double? {
        guard let runtime else { return nil }
        let hours = runtime.firstMatch(#"(\d+)\s*h"#).flatMap(Double.init) ?? 0
        let minutes = runtime.firstMatch(#"(\d+)\s*m"#).flatMap(Double.init) ?? 0
        let total = (hours * 60 + minutes) * 60_000
        return total > 0 ? total : nil
    }
}

struct Stream: Decodable, Hashable {
    let name: String?
    let description: String?
    let kind: String
    let url: String?
    let externalUrl: String?
    let infoHash: String?

    var playable: Bool { kind == "url" || kind == "torrent" }
}

struct Details: Decodable {
    struct Group: Decodable {
        let addon: String
        let state: String
        let streams: [Stream]
    }
    let metaState: String
    let meta: Meta?
    let selectedVideoId: String?
    let inLibrary: Bool
    /// Milliseconds left of the selected video, from where it stopped.
    let remaining: Double?
    let streamGroups: [Group]
}

struct PlayerState: Decodable {
    struct Next: Decodable {
        let id: String
        let title: String
    }
    struct Subtitle: Decodable, Hashable {
        let id: String
        let lang: String
        let url: String
        let origin: String
    }
    let stream: Stream?
    let title: String?
    let timeOffset: Double?
    let videoId: String?
    let nextVideo: Next?
    let hasNextStream: Bool
    let subtitles: [Subtitle]
}

struct Server: Decodable {
    let baseUrl: String?
    let ready: Bool
    let settings: JSON?
}

struct Link: Decodable {
    let state: String
    let code: String?
    let link: String?
    let qrcode: String?
    let authKey: String?
}

struct Addon: Decodable, Identifiable {
    let id: String
    let name: String
    let version: String
    let description: String?
    let logo: String?
    let types: [String]
    let transportUrl: String
    let protected: Bool
    let configurable: Bool
    let needsConfiguration: Bool
    let installed: Bool

    /// Only the host: the rest of the address often holds the person's keys.
    var host: String { URL(string: transportUrl)?.host ?? "" }
    var configureUrl: URL? { URL(string: transportUrl.replacingOccurrences(of: "/manifest.json", with: "/configure")) }
}

struct Addons: Decodable {
    let addons: [Addon]
}

struct RemoteAddons: Decodable {
    let types: [Option]
    let addons: [Addon]
    let state: String
}

struct AddonDetails: Decodable {
    let url: String?
    let state: String
    let addon: Addon?
}

struct Profile: Decodable {
    struct User: Decodable {
        let id: String
        let email: String
    }
    let user: User?
    let settingsAll: JSON

    func text(_ name: String) -> String? { settingsAll[name]?.string }
    func number(_ name: String) -> Double? { settingsAll[name]?.number }
}

/// Part of an episode one may skip, in milliseconds.
struct Segment: Decodable, Equatable {
    let kind: String
    let start: Double
    let end: Double
}

/// Someone of the cast, for X-Ray.
struct Member: Codable, Hashable {
    let actor: String
    var character: String?
    var photo: String?
    var guest: Bool
    var dubber: String?

    var json: JSON {
        ["actor": .string(actor), "character": .optional(character), "photo": .optional(photo), "guest": .bool(guest), "dubber": .optional(dubber)]
    }
}

extension String {
    /// The first group `pattern` finds (or all it matched), ignoring case.
    func firstMatch(_ pattern: String) -> String? {
        guard let regex = Patterns.get(pattern) else { return nil }
        guard let match = regex.firstMatch(in: self, range: NSRange(startIndex..., in: self)) else { return nil }
        let range = Range(match.range(at: match.numberOfRanges > 1 ? 1 : 0), in: self)
        return range.map { String(self[$0]) }
    }

    func has(_ pattern: String) -> Bool {
        guard let regex = Patterns.get(pattern) else { return false }
        return regex.firstMatch(in: self, range: NSRange(startIndex..., in: self)) != nil
    }

    func allMatches(_ pattern: String) -> [[String]] {
        guard let regex = Patterns.get(pattern) else { return [] }
        return regex.matches(in: self, range: NSRange(startIndex..., in: self)).map { match in
            (0..<match.numberOfRanges).map { i in Range(match.range(at: i), in: self).map { String(self[$0]) } ?? "" }
        }
    }

    /// Some addons send names with HTML entities.
    var unescaped: String {
        guard contains("&") else { return self }
        return [("&quot;", "\""), ("&#39;", "'"), ("&#039;", "'"), ("&apos;", "'"), ("&lt;", "<"), ("&gt;", ">"), ("&nbsp;", " "), ("&amp;", "&")]
            .reduce(self) { $0.replacingOccurrences(of: $1.0, with: $1.1) }
    }

    /// For a part of an address.
    var escaped: String {
        addingPercentEncoding(withAllowedCharacters: CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "-._~"))) ?? self
    }
}

/// Compiled once each.
private enum Patterns {
    private static var known: [String: NSRegularExpression] = [:]
    private static let lock = NSLock()

    static func get(_ pattern: String) -> NSRegularExpression? {
        lock.lock()
        defer { lock.unlock() }
        if let regex = known[pattern] { return regex }
        let regex = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive])
        known[pattern] = regex
        return regex
    }
}
