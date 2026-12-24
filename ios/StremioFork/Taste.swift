import Foundation

/// Recommendations from what was watched, as in the other apps (Taste.kt):
/// genres and people from Cinemeta, whose top titles of those are the candidates.
actor Taste {
    static let shared = Taste()

    struct Weighted: Hashable {
        let name: String
        let weight: Double
    }

    struct Portrait {
        let genres: [Weighted]
        let people: [Weighted]
        let types: [String: Double]
    }

    private struct Seed {
        let id: String
        let type: String
        let weight: Double
    }

    private struct Slim: Codable {
        let genres: [String]
        let director: [String]
        let cast: [String]
        let at: Date
    }

    private struct Title: Decodable {
        let id: String
        let type: String?
        let name: String?
        let poster: String?
        let genres: [String]?
        let genre: [String]?
        let director: [String]?
        let cast: [String]?
        let imdbRating: String?
        let releaseInfo: String?

        enum Keys: String, CodingKey { case id, type, name, poster, genres, genre, director, cast, imdbRating, releaseInfo }

        // Cinemeta is loose with its types: what does not fit counts as missing.
        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: Keys.self)
            id = try c.decode(String.self, forKey: .id)
            type = try? c.decode(String.self, forKey: .type)
            name = try? c.decode(String.self, forKey: .name)
            poster = try? c.decode(String.self, forKey: .poster)
            genres = try? c.decode([String].self, forKey: .genres)
            genre = try? c.decode([String].self, forKey: .genre)
            director = try? c.decode([String].self, forKey: .director)
            cast = try? c.decode([String].self, forKey: .cast)
            imdbRating = try? c.decode(String.self, forKey: .imdbRating)
            releaseInfo = try? c.decode(String.self, forKey: .releaseInfo)
        }
    }

    private struct MetaReply: Decodable { let meta: Title }
    private struct CatalogReply: Decodable { let metas: [Title] }

    private static let cinemeta = "https://v3-cinemeta.strem.io"
    private lazy var known: [String: Slim] = Preferences.json("taste.meta", as: [String: Slim].self) ?? [:]

    private static func isImdb(_ id: String) -> Bool { id.has(#"^tt\d+$"#) }

    private func seeds(_ history: [Watched]) -> [Seed] {
        let list = history
            .filter { Taste.isImdb($0.id) && ["movie", "series"].contains($0.type) && ($0.overallTimeWatched >= 900_000 || $0.finished) }
            .map { w in
                Seed(id: w.id, type: w.type, weight: log(1 + max(0, w.overallTimeWatched / 3_600_000)) + (w.finished ? 1 : 0) + (w.removed ? 0 : 0.5))
            }
        return Array(list.sorted { $0.weight > $1.weight }.prefix(40))
    }

    private func portrait(_ seeds: [Seed]) -> Portrait {
        var genres: [String: Double] = [:], people: [String: Double] = [:], types: [String: Double] = [:]
        for seed in seeds {
            types[seed.type, default: 0] += seed.weight
            guard let meta = known[seed.id] else { continue }
            meta.genres.forEach { genres[$0, default: 0] += seed.weight }
            meta.director.forEach { people[$0, default: 0] += seed.weight }
            meta.cast.prefix(4).forEach { people[$0, default: 0] += seed.weight * 0.5 }
        }
        func ranked(_ all: [String: Double]) -> [Weighted] { all.map(Weighted.init).sorted { $0.weight > $1.weight } }
        return Portrait(genres: ranked(genres), people: ranked(people), types: types)
    }

    private nonisolated func fetch<T: Decodable>(_ path: String, _ type: T.Type) async -> T? {
        guard let url = URL(string: Taste.cinemeta + path),
              let (data, _) = try? await URLSession.shared.data(from: url) else { return nil }
        return try? JSONDecoder().decode(type, from: data)
    }

    private func learn(_ seeds: [Seed]) async {
        let missing = seeds.filter { known[$0.id].map { -$0.at.timeIntervalSinceNow > 30 * 86_400 } ?? true }
        guard !missing.isEmpty else { return }
        let found = await withTaskGroup(of: (String, Slim)?.self) { group in
            for seed in missing {
                group.addTask {
                    guard let meta = await self.fetch("/meta/\(seed.type)/\(seed.id).json", MetaReply.self)?.meta else { return nil }
                    return (seed.id, Slim(genres: meta.genres ?? meta.genre ?? [], director: meta.director ?? [], cast: Array((meta.cast ?? []).prefix(6)), at: Date()))
                }
            }
            var out: [(String, Slim)] = []
            for await one in group { if let one { out.append(one) } }
            return out
        }
        for (id, slim) in found { known[id] = slim }
        let newest = known.sorted { $0.value.at > $1.value.at }.prefix(1000)
        Preferences.save("taste.meta", Dictionary(uniqueKeysWithValues: newest.map { ($0.key, $0.value) }))
    }

    private func candidates(_ portrait: Portrait, only: String? = nil) async -> [Title] {
        let types = only.map { [$0] } ?? ["movie", "series"].filter { portrait.types[$0] != nil }
        return await withTaskGroup(of: [Title].self) { group in
            for type in types {
                for genre in portrait.genres.prefix(3) {
                    for catalog in ["top", "imdbRating"] {
                        group.addTask { await self.fetch("/catalog/\(type)/\(catalog)/genre=\(genre.name.escaped).json", CatalogReply.self)?.metas ?? [] }
                    }
                }
            }
            var out: [Title] = []
            for await some in group { out += some }
            return out
        }
    }

    private func best(_ titles: [Title], _ portrait: Portrait, without excluded: Set<String>, _ limit: Int) -> [Preview] {
        let genres = Dictionary(uniqueKeysWithValues: portrait.genres.map { ($0.name, $0.weight) })
        let people = Dictionary(uniqueKeysWithValues: portrait.people.map { ($0.name, $0.weight) })
        let topGenre = portrait.genres.first?.weight ?? 1, topPerson = portrait.people.first?.weight ?? 1
        var seen = excluded
        let scored = titles.filter { Taste.isImdb($0.id) && seen.insert($0.id).inserted }.map { title -> (Title, Double) in
            let own = title.genres ?? title.genre ?? []
            let genre = own.reduce(0) { $0 + (genres[$1] ?? 0) / topGenre } / max(1, sqrt(Double(own.count)))
            let who = (title.director ?? []) + (title.cast ?? []).prefix(4)
            let person = who.reduce(0) { $0 + (people[$1] ?? 0) / topPerson }
            return (title, genre + 0.6 * person + 0.15 * (title.imdbRating.flatMap(Double.init) ?? 6))
        }
        return scored.sorted { $0.1 > $1.1 }.prefix(limit).map { Taste.preview($0.0) }
    }

    private static func preview(_ title: Title) -> Preview {
        Preview(id: title.id, type: title.type ?? "movie", name: title.name ?? "", poster: title.poster)
    }

    /// "Recommended for you": nothing already watched or abandoned.
    func recommended(_ history: [Watched], abandoned: Set<String>) async -> [Preview] {
        let seeds = seeds(history.filter { !abandoned.contains($0.id) })
        guard !seeds.isEmpty else { return [] }
        await learn(seeds)
        let portrait = portrait(seeds)
        return best(await candidates(portrait), portrait, without: Set(history.map(\.id)).union(abandoned), 20)
    }

    /// "More like this": same type, its genres and people.
    func similar(_ id: String, _ type: String, _ history: [Watched], abandoned: Set<String>) async -> [Preview] {
        guard Taste.isImdb(id), ["movie", "series"].contains(type) else { return [] }
        let seed = [Seed(id: id, type: type, weight: 1)]
        await learn(seed)
        let portrait = portrait(seed)
        let seen = history.filter { $0.overallTimeWatched > 0 || $0.finished }.map(\.id)
        return best(await candidates(portrait, only: type), portrait, without: abandoned.union(seen).union([id]), 12)
    }

    /// The films of the title's first director, oldest first.
    func moreFromDirector(_ id: String, _ type: String) async -> (String, [Preview])? {
        guard Taste.isImdb(id), type == "movie" else { return nil }
        await learn([Seed(id: id, type: type, weight: 1)])
        guard let director = known[id]?.director.first,
              let found = await fetch("/catalog/movie/top/search=\(director.escaped).json", CatalogReply.self)?.metas else { return nil }
        let others = found.filter { Taste.isImdb($0.id) && $0.id != id }
        await learn(others.map { Seed(id: $0.id, type: "movie", weight: 1) })
        let films = others.filter { known[$0.id]?.director.contains(director) == true }
            .sorted { ($0.releaseInfo ?? "9999").prefix(4) < ($1.releaseInfo ?? "9999").prefix(4) }
        return (director, films.prefix(20).map(Taste.preview))
    }

    /// Favourite genres and people, from what is already known (no network).
    func portrait(of history: [Watched]) -> Portrait { portrait(seeds(history)) }
}
