import Foundation
import VideoToolbox

/// What a stream's name and description say about it, and how good it is for
/// this phone: the same reading and the same scores as on Android
/// (StreamInfo.kt), web and TV.
struct StreamInfo {
    enum Debrid { case cached, uncached }

    enum Warning {
        case dolbyVision, av1, hevc, no4k, cam
        var label: String {
            switch self {
            case .dolbyVision: return t("warn_dolby_vision")
            case .av1: return t("warn_av1")
            case .hevc: return t("warn_hevc")
            case .no4k: return t("warn_no_4k")
            case .cam: return t("warn_cam")
            }
        }
    }

    var resolution: Int?
    var hdr: String?
    var dolbyVisionOnly = false
    var codec: String?
    var source: String?
    var audio: String?
    var bytes: Double?
    var seeders: Int?
    /// The addon's number, when `seeders` was counted now.
    var listed: Int?
    var portuguese = false
    var title: String?
    var debrid: Debrid?

    init(_ stream: Stream) {
        let text = [stream.name, stream.description].compactMap { $0 }.joined(separator: "\n")
        func first(_ options: [(String, String)]) -> String? { options.first { text.has($0.1) }?.0 }

        resolution = text.has(#"\b(2160p|4k|uhd)\b"#) ? 2160 : text.firstMatch(#"\b(1080|720|576|480|360)p\b"#).flatMap(Int.init)
        hdr = first([
            ("DV", #"\b(dv|dovi|dolby[ .]?vision)\b"#), ("HDR10+", #"\bhdr10(\+|plus)"#), ("HDR10", #"\bhdr10\b"#),
            ("HLG", #"\bhlg\b"#), ("HDR", #"\bhdr\b"#),
        ])
        dolbyVisionOnly = hdr == "DV" && !text.has(#"\bhdr(10)?\b|\bhdr10(\+|plus)"#)
        codec = first([
            ("AV1", #"\bav1\b"#), ("VP9", #"\bvp9\b"#), ("HEVC", #"\b(hevc|[xh][ .]?265)\b"#), ("H.264", #"\b(avc|[xh][ .]?264)\b"#),
        ])
        source = first([
            ("REMUX", #"\bremux\b"#), ("WEB-DL", #"\bweb[ .-]?dl\b"#), ("BluRay", #"\b(blu-?ray|bdrip|brrip|bdremux|bd)\b"#),
            ("WEBRip", #"\bweb[ .-]?rip\b|\bweb\b"#), ("HDTV", #"\bhdtv\b"#), ("HDRip", #"\b(hdrip|dvdrip|dvd)\b"#),
            ("CAM", #"\b(cam|camrip|hdcam|ts|telesync|hdts)\b"#),
        ])
        let sound = first([
            ("Atmos", #"\batmos\b"#), ("TrueHD", #"\btrue-?hd\b"#), ("DTS", #"\bdts(-?hd|-?x)?\b"#),
            ("DD+", #"\b(ddp|dd\+|e-?ac-?3)"#), ("DD", #"\b(dd|ac-?3)\b"#), ("AAC", #"\baac\b"#),
        ])
        var channels = text.firstMatch(#"\b([257][ .][01])\b"#)?.replacingOccurrences(of: " ", with: ".")
        if channels == nil, let count = text.firstMatch(#"\b([268])ch\b"#) {
            channels = ["8": "7.1", "6": "5.1"][count] ?? "2.0"
        }
        let parts = [sound, channels].compactMap { $0 }
        audio = parts.isEmpty ? nil : parts.joined(separator: " ")
        if let size = text.allMatches(#"([\d.,]+)\s*(TB|GB|MB)\b"#).last, let n = Double(size[1].replacingOccurrences(of: ",", with: ".")) {
            bytes = n * (["TB": 1e12, "GB": 1e9][size[2].uppercased()] ?? 1e6)
        }
        seeders = text.firstMatch(#"👤\s*(\d+)"#).flatMap(Int.init)
        // Releases list their languages as flags, subtitles included: a Portuguese
        // flag says "audio" only among a few, not among twenty.
        portuguese = text.has(#"\b(dublado|dual[ .-]?[áa]udio|pt-?br|portugu[eê]s|nacional)\b"#)
            || ((text.contains("🇧🇷") || text.contains("🇵🇹")) && text.allMatches("[\\x{1F1E6}-\\x{1F1FF}]{2}").count <= 3)
        title = stream.description?.split(separator: "\n").map(StreamInfo.clean)
            .first { !$0.isEmpty && !$0.contains("👤") && !$0.contains("💾") }
        let name = stream.name ?? ""
        if name.has(#"\[(RD|AD|PM|TB|DL|ED|OC|PP)\+\]|⚡"#) {
            debrid = .cached
        } else if name.has(#"\[(RD|AD|PM|TB|DL|ED|OC|PP)\s*(⬇|download)"#) {
            debrid = .uncached
        }
    }

    /// Without the icon in front.
    private static func clean(_ line: Substring) -> String {
        String(line.drop { !$0.isLetter && !$0.isNumber && !"[(\"'".contains($0) }).trimmingCharacters(in: .whitespaces)
    }

    var warning: Warning? {
        if dolbyVisionOnly { return .dolbyVision }
        if codec == "AV1", !Decoders.av1 { return .av1 }
        if codec == "HEVC", !Decoders.hevc { return .hevc }
        if resolution == 2160, codec == "VP9" { return .no4k }
        return source == "CAM" ? .cam : nil
    }

    /// The picture would come out wrong or never keep up.
    private var unplayable: Bool {
        if dolbyVisionOnly { return true }
        guard resolution == 2160 else { return false }
        return codec == "VP9" || (codec == "AV1" && !Decoders.av1) || (codec == "HEVC" && !Decoders.hevc)
    }

    /// Without the streams that would only end in an error: a picture this
    /// phone does not play, or a torrent whose seeders right now cannot keep
    /// up (8 Mbps each at best). A count is trusted only when the addon lists
    /// few (15): the trackers asked may not know the torrent. When nothing
    /// better is left, all stay. The rules of core's seeders.rs.
    static func playable(_ all: [Ranked], _ counted: [String: Int], runtimeMs: Double?) -> [Ranked] {
        var plays = all.filter { !$0.info.unplayable }
        if plays.isEmpty { plays = all }
        let alive = plays.filter { one in
            guard let hash = one.stream.infoHash, let seeders = counted[hash], one.info.debrid != .cached, one.info.listed ?? 0 <= 15 else { return true }
            let lines = one.info.resolution ?? 480
            let rate = one.info.bitrate(runtimeMs) ?? (lines >= 2160 ? 20 : lines >= 1080 ? 8 : lines >= 720 ? 4 : 1.5)
            return Double(seeders) * 8 >= rate
        }
        return alive.isEmpty ? plays : alive
    }

    /// "Recommended": 1080p, seeded, Portuguese audio, decoded by the chip.
    var score: Double {
        var s: Double
        switch resolution {
        case 1080: s = 40
        case 2160: s = 34
        case 720: s = 30
        case nil: s = 18
        default: s = 12
        }
        switch debrid {
        case .cached: s += 45
        case .uncached: s -= 25
        case nil: if let seeders { s += seeders == 0 ? -40 : log(Double(seeders) + 1) * 5 }
        }
        if portuguese { s += 8 }
        if source == "REMUX" { s -= 6 }
        if source == "CAM" { s -= 50 }
        switch warning {
        case nil: break
        case .dolbyVision, .av1, .no4k: s -= 30
        default: s -= 15
        }
        return s
    }

    /// From the size and the runtime; nil when unknown or absurd (a season pack).
    func bitrate(_ runtimeMs: Double?) -> Double? {
        guard let bytes, let runtimeMs, runtimeMs > 0 else { return nil }
        let mbps = bytes * 8 / (runtimeMs / 1000) / 1_000_000
        return mbps > 0.3 && mbps < 150 ? mbps : nil
    }

    /// "Best": the best picture that plays without stopping on this connection.
    /// The constants were measured on real swarms (see StreamInfo.kt).
    func best(runtimeMs: Double?, internet: Double) -> Double {
        let lines = resolution ?? 720
        let rate = bitrate(runtimeMs) ?? (lines >= 2160 ? 20 : lines >= 1080 ? 8 : lines >= 720 ? 4 : 1.5)
        let torrent = debrid != .cached && seeders != nil
        let listed = (pack ? 0.02 : 1) * Double(seeders ?? 0)
        let arrival = !torrent ? internet : listed <= 5 ? 0 : 0.4 * internet * (1 - exp(-(listed - 5) / 40))
        let headroom = arrival / (rate * (torrent ? 1.2 : 1.5))
        let stalls = headroom >= 1 ? 0 : 25 + 40 * (1 - headroom)
        let alive = listed <= 5 ? 0 : 1 - exp(-(listed - 5) / 25)
        let swarm = torrent ? 8 * (alive - 1) - (seeders == 0 ? 10 : 0) : 2
        let origins: [String: Double] = ["REMUX": 6.0, "BluRay": 5, "WEB-DL": 4, "WEBRip": 3, "HDTV": 2, "CAM": -10]
        let origin = origins[source ?? ""] ?? 2
        var quality = Double(resolution ?? 600) / 100 + origin
        if hdr != nil { quality += hdr == "DV" ? 4 : 3 }
        if let bytes { quality += min(4, bytes / (8 * 1024 * 1024 * 1024)) }
        var issues = 0.0
        switch warning {
        case nil, .cam: break
        case .hevc: issues += 4
        default: issues += 8
        }
        if debrid == .uncached { issues += 6 }
        if foreign { issues += 10 }
        if portuguese { issues -= 2 }
        return quality + 2 * log2(1 + rate) + swarm - stalls - issues
    }

    /// A torrent of many films: its seeders mostly send the others.
    private var pack: Bool {
        title?.has(#"\b(collection|cole[çc][ãa]o|pack|trilog(y|ia)|quadrilogy|saga|part \d+ of \d+|\d{2,} (movies|films|videos|filmes))\b"#) == true
    }

    /// Named in Cyrillic without Portuguese: the first audio is a Russian dub.
    private var foreign: Bool { !portuguese && title?.has("[\\x{0400}-\\x{04FF}]") == true }

    var badges: [String] {
        [resolution.map { $0 == 2160 ? "4K" : "\($0)p" }, hdr, codec, source, audio].compactMap { $0 }
    }

    var facts: [String] {
        var out: [String] = []
        switch debrid {
        case .cached: out.append(t("debrid_cached"))
        case .uncached: out.append(t("debrid_uncached"))
        case nil: if let seeders { out.append(t("seeders", seeders)) }
        }
        if let bytes { out.append(bytes >= 1e9 ? String(format: "%.1f GB", bytes / 1e9) : "\(Int(bytes / 1e6)) MB") }
        if portuguese { out.append(t("portuguese_audio")) }
        return out
    }
}

/// What this phone's chip decodes. Those that take HEVC take it in 4K.
enum Decoders {
    static let hevc = VTIsHardwareDecodeSupported(kCMVideoCodecType_HEVC)
    static let av1 = VTIsHardwareDecodeSupported(kCMVideoCodecType_AV1)
}

enum StreamSort: String, CaseIterable, Identifiable {
    case recommended, best, quality, seeders, size, addon
    var id: String { rawValue }
    var label: String { t("sort_\(rawValue)") }
}

/// A stream with where the core has it (group, index), for playing it.
struct Ranked: Identifiable {
    let group: Int
    let index: Int
    let addon: String
    let stream: Stream
    let info: StreamInfo
    var id: String { "\(group)-\(index)" }

    static func list(_ groups: [Details.Group], _ sort: StreamSort, runtimeMs: Double?, internet: Double, counted: [String: Int] = [:]) -> [Ranked] {
        let listed = groups.enumerated().flatMap { g, group in
            group.streams.enumerated().map { i, stream -> Ranked in
                var info = StreamInfo(stream)
                if let hash = stream.infoHash, let now = counted[hash] {
                    info.listed = info.seeders
                    info.seeders = now
                }
                return Ranked(group: g, index: i, addon: group.addon, stream: stream, info: info)
            }
        }
        let all = StreamInfo.playable(listed, counted, runtimeMs: runtimeMs)
        /// Highest first; equal ones keep the addons' order.
        func by(_ keys: @escaping (StreamInfo) -> [Double]) -> [Ranked] {
            all.enumerated().map { (offset: $0.offset, item: $0.element, keys: keys($0.element.info)) }
                .sorted { a, b in
                    for (x, y) in zip(a.keys, b.keys) where x != y { return x > y }
                    return a.offset < b.offset
                }
                .map(\.item)
        }
        switch sort {
        case .addon: return all
        case .best: return by { [$0.best(runtimeMs: runtimeMs, internet: internet)] }
        case .recommended: return by { [$0.score] }
        case .quality: return by { [Double($0.resolution ?? 0), $0.hdr == nil ? 0 : 1, $0.bytes ?? 0] }
        case .size: return by { [$0.bytes ?? 0] }
        case .seeders: return by { [Double($0.seeders ?? -1)] }
        }
    }
}
