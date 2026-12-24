import Foundation

/// Who is talked to or about in an animation's scene, by the subtitle (no
/// faces to compare in a drawing).
enum SubtitleCues {
    struct Cue {
        let start: Double
        let end: Double
        let text: String
    }

    static func read(_ file: String) async -> [Cue] {
        var data: Data?
        if file.hasPrefix("http"), let url = URL(string: file) {
            data = try? await URLSession.shared.data(from: url).0
        } else {
            data = FileManager.default.contents(atPath: file)
        }
        guard let data, let text = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .windowsCP1252) else { return [] }
        var cues: [Cue] = []
        for block in text.replacingOccurrences(of: "\r", with: "").components(separatedBy: "\n\n") {
            guard let times = block.allMatches(#"(?:(\d+):)?(\d+):(\d+)[,.](\d+)\s*-->\s*(?:(\d+):)?(\d+):(\d+)[,.](\d+)[^\n]*\n([\s\S]*)"#).first else { continue }
            func seconds(_ at: Int) -> Double {
                let hours = Double(times[at]) ?? 0, minutes = Double(times[at + 1]) ?? 0
                let seconds = Double("\(times[at + 2]).\(times[at + 3])") ?? 0
                return hours * 3600 + minutes * 60 + seconds
            }
            cues.append(Cue(start: seconds(1), end: seconds(5), text: times[9]))
        }
        return cues
    }

    /// The characters named in the last two minutes, the latest first.
    static func named(_ cues: [Cue], at now: Double, _ cast: [Member]) -> [Member] {
        let recent = cues.filter { $0.start <= now + 1 && $0.start > now - 120 }.reversed()
        var found: [Member] = []
        for cue in recent {
            for member in cast where !found.contains(member) {
                let names = (member.character ?? "").components(separatedBy: CharacterSet.alphanumerics.inverted).filter { $0.count > 2 }
                if names.contains(where: { cue.text.has("\\b\(NSRegularExpression.escapedPattern(for: $0))\\b") }) { found.append(member) }
            }
        }
        return found
    }
}
