import Foundation

/// Calls to the Rust side by name, JSON in and out.
enum Rust {
    struct Failure: LocalizedError {
        let reason: String
        var errorDescription: String? { reason }
    }

    private struct Reply<T: Decodable>: Decodable {
        let ok: T?
        let error: String?
    }

    /// Blocks until answered: long ones go through `later`.
    @discardableResult
    static func call<T: Decodable>(_ name: String, _ args: JSON = nil, as type: T.Type) throws -> T? {
        let text = (try? JSONEncoder().encode(args)).flatMap { String(data: $0, encoding: .utf8) } ?? "null"
        guard let answer = sf_call(name, text) else { throw Failure(reason: name) }
        defer { sf_free(answer) }
        let reply = try JSONDecoder().decode(Reply<T>.self, from: Data(bytes: answer, count: strlen(answer)))
        if let error = reply.error { throw Failure(reason: error) }
        return reply.ok
    }

    static func run(_ name: String, _ args: JSON = nil) throws {
        try call(name, args, as: JSON.self)
    }

    private static let turns = DispatchQueue(label: "rust-turns", qos: .userInitiated)

    /// One after another, without waiting for the answer.
    static func tell(_ name: String, _ args: JSON = nil) {
        turns.async {
            do {
                try run(name, args)
            } catch {
                NSLog("\(name): \(error.localizedDescription)")
            }
        }
    }

    private static let slow = DispatchQueue(label: "rust-slow", qos: .userInitiated, attributes: .concurrent)

    /// On a thread of its own; nil when it failed.
    static func later<T: Decodable>(_ name: String, _ args: JSON = nil, as type: T.Type) async -> T? {
        await withCheckedContinuation { done in
            slow.async {
                do {
                    done.resume(returning: try call(name, args, as: type))
                } catch {
                    NSLog("\(name): \(error.localizedDescription)")
                    done.resume(returning: nil)
                }
            }
        }
    }
}

/// The app's state: a view of each of the core's models, refreshed when the
/// core says it changed.
@MainActor
final class Core: ObservableObject {
    static let shared = Core()

    enum Field: String, CaseIterable {
        case ctx, board, search, library, discover, player
        case continueWatching = "continue_watching_preview"
        case details = "meta_details"
        case server = "streaming_server"
        case link = "auth_link"
        case addons = "installed_addons"
        case remoteAddons = "remote_addons"
        case addonDetails = "addon_details"
    }

    @Published private(set) var started = false
    @Published private(set) var failure: String?
    @Published private(set) var profile: Profile?
    @Published private(set) var board: Catalogs?
    @Published private(set) var search: Catalogs?
    @Published private(set) var library: Library?
    @Published private(set) var discover: Discover?
    @Published private(set) var player: PlayerState?
    @Published private(set) var continueWatching: ContinueWatching?
    @Published private(set) var details: Details?
    @Published private(set) var server: Server?
    @Published private(set) var link: Link?
    @Published private(set) var addons: Addons?
    @Published private(set) var remoteAddons: RemoteAddons?
    @Published private(set) var addonDetails: AddonDetails?
    @Published private(set) var failing: Set<String> = []
    /// What the core could not do (a wrong password), once each.
    @Published var problem: String?

    /// Actions and views, one after another.
    private let queue = DispatchQueue(label: "core", qos: .userInitiated)
    private var waiting: Set<Field> = []

    /// Events of the film being played, for the player.
    var onFilm: ((String, JSON) -> Void)?

    func start() {
        guard !started else { return }
        let files = FileManager.default
        let data = files.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        let cache = files.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("stremio")
        sf_listen { text in
            guard let text else { return }
            let data = Data(bytes: text, count: strlen(text))
            DispatchQueue.main.async { MainActor.assumeIsolated { Core.shared.received(data) } }
        }
        let disabled = DisabledAddons.urls
        let companion = Preferences.companion
        queue.async {
            var failure: String?
            do {
                try Rust.run("disable_addons", ["urls": .strings(disabled)])
                try Rust.run("companion", ["url": .string(companion)])
                try Rust.run("start", ["data": .string(data.path), "cache": .string(cache.path)])
            } catch {
                failure = error.localizedDescription
            }
            DispatchQueue.main.async {
                self.failure = failure
                self.started = failure == nil
                for field in Field.allCases { self.refresh(field) }
            }
        }
    }

    /// Back from the background: iOS may have taken the torrent server's sockets.
    func revive() {
        guard started else { return }
        queue.async { try? Rust.run("revive") }
    }

    func send(_ action: JSON, _ field: Field? = nil) {
        queue.async {
            do {
                try Rust.run("dispatch", ["field": .optional(field?.rawValue), "action": action])
            } catch {
                NSLog("dispatch: \(error.localizedDescription)")
            }
        }
    }

    /// A call that goes in turn with the actions; the reason when it fails.
    func ask(_ name: String, _ args: JSON = nil) async -> String? {
        await withCheckedContinuation { done in
            queue.async {
                do {
                    try Rust.run(name, args)
                    done.resume(returning: nil)
                } catch {
                    done.resume(returning: error.localizedDescription)
                }
            }
        }
    }

    // MARK: Events

    private struct Event: Decodable {
        let name: String
        let args: JSON?
    }

    private func received(_ data: Data) {
        guard let event = try? JSONDecoder().decode(Event.self, from: data) else { return }
        let args = event.args ?? .null
        switch event.name {
        case "NewState":
            guard case .array(let names) = args else { return }
            var fields = Set(names.compactMap { $0.string }.compactMap(Field.init))
            // Their views read the account too.
            if fields.contains(.ctx) { fields.formUnion([.continueWatching, .addons, .remoteAddons, .library]) }
            for field in fields { refresh(field) }
        case "CoreEvent":
            if args["event"]?.string == "Error", let text = args["args"]?["error"]?["message"]?.string {
                problem = text
            }
        default:
            onFilm?(event.name, args)
        }
    }

    private func refresh(_ field: Field) {
        guard waiting.insert(field).inserted else { return }
        queue.async {
            // Changed again from here on: read again.
            DispatchQueue.main.async { self.waiting.remove(field) }
            switch field {
            case .ctx: self.read(field, Profile.self) { $0.profile = $1 }
            case .board: self.read(field, Catalogs.self) { $0.board = $1 }
            case .search: self.read(field, Catalogs.self) { $0.search = $1 }
            case .library: self.read(field, Library.self) { $0.library = $1 }
            case .discover: self.read(field, Discover.self) { $0.discover = $1 }
            case .player: self.read(field, PlayerState.self) { $0.player = $1 }
            case .continueWatching: self.read(field, ContinueWatching.self) { $0.continueWatching = $1 }
            case .details: self.read(field, Details.self) { $0.details = $1 }
            case .server: self.read(field, Server.self) { $0.server = $1 }
            case .link: self.read(field, Link.self) { $0.link = $1 }
            case .addons:
                self.read(field, Addons.self) { $0.addons = $1 }
                let failing = (try? Rust.call("failing_addons", as: [String].self)) ?? nil
                DispatchQueue.main.async { self.failing = Set(failing ?? []) }
            case .remoteAddons: self.read(field, RemoteAddons.self) { $0.remoteAddons = $1 }
            case .addonDetails: self.read(field, AddonDetails.self) { $0.addonDetails = $1 }
            }
        }
    }

    private nonisolated func read<T: Decodable>(_ field: Field, _ type: T.Type, _ set: @escaping @MainActor (Core, T?) -> Void) {
        do {
            let value = try Rust.call("state", ["field": .string(field.rawValue)], as: type)
            DispatchQueue.main.async { MainActor.assumeIsolated { set(self, value) } }
        } catch {
            NSLog("state \(field.rawValue): \(error)")
        }
    }

    /// The addons that did not answer the last time the app asked them something.
    func refreshFailing() { refresh(.addons) }

    /// Changes one of the account's settings.
    func setSetting(_ name: String, _ value: JSON) {
        guard let all = profile?.settingsAll else { return }
        send(["action": "Ctx", "args": ["action": "UpdateSettings", "args": all.with(name, value)]])
    }
}

/// The messages stremio-core takes.
enum Action {
    private static func path(_ resource: String, _ type: String, _ id: String) -> JSON {
        ["resource": .string(resource), "type": .string(type), "id": .string(id), "extra": []]
    }

    private static func load(_ model: String, _ args: JSON) -> JSON {
        ["action": "Load", "args": ["model": .string(model), "args": args]]
    }

    private static func ctx(_ action: String, _ args: JSON) -> JSON {
        ["action": "Ctx", "args": ["action": .string(action), "args": args]]
    }

    static let board = load("CatalogsWithExtra", ["type": nil, "extra": []])
    static let live = load("CatalogsWithExtra", ["type": "tv", "extra": []])
    static let library = load("LibraryWithFilters", ["request": ["type": nil, "sort": "lastwatched", "page": 1]])
    static let link: JSON = ["action": "Load", "args": ["model": "Link"]]
    static let readLink: JSON = ["action": "Link", "args": ["action": "ReadData"]]
    static let logout: JSON = ["action": "Ctx", "args": ["action": "Logout"]]
    static let nextPage: JSON = ["action": "CatalogWithFilters", "args": ["action": "LoadNextPage"]]
    static let reloadServer: JSON = ["action": "StreamingServer", "args": ["action": "Reload"]]
    static let ended: JSON = ["action": "Player", "args": ["action": "Ended"]]
    static let unload: JSON = ["action": "Unload"]

    static func search(_ text: String) -> JSON {
        load("CatalogsWithExtra", ["type": nil, "extra": [["search", .string(text)]]])
    }

    /// The core only fetches the rows asked for.
    static func range(_ start: Int, _ end: Int) -> JSON {
        ["action": "CatalogsWithExtra", "args": ["action": "LoadRange", "args": ["start": .int(Int64(start)), "end": .int(Int64(end))]]]
    }

    /// A title; with `video`, its sources too (a film: its own id).
    static func details(_ type: String, _ id: String, video: String?) -> JSON {
        load("MetaDetails", [
            "metaPath": path("meta", type, id),
            "streamPath": video.map { path("stream", type, $0) } ?? .null,
            "guessStream": false,
        ])
    }

    static func login(_ email: String, _ password: String) -> JSON {
        ctx("Authenticate", ["type": "Login", "email": .string(email), "password": .string(password), "facebook": false])
    }

    static func login(token: String) -> JSON {
        ctx("Authenticate", ["type": "LoginWithToken", "token": .string(token)])
    }

    static func discover(_ request: JSON?) -> JSON {
        load("CatalogWithFilters", request.map { ["request": $0] } ?? .null)
    }

    static func remoteAddons(_ request: JSON?) -> JSON {
        load("CatalogWithFilters", ["request": request ?? [
            "base": "https://v3-cinemeta.strem.io/manifest.json",
            "path": path("addon_catalog", "all", "community"),
        ]])
    }

    static func addon(_ url: String) -> JSON { load("AddonDetails", ["transportUrl": .string(url)]) }

    static func cache(_ settings: JSON, bytes: Int64) -> JSON {
        ["action": "StreamingServer", "args": ["action": "UpdateSettings", "args": settings.with("cacheSize", .int(bytes))]]
    }

    static func time(_ seconds: Double, of duration: Double) -> JSON {
        ["action": "Player", "args": ["action": "TimeChanged", "args": [
            "time": .int(Int64(seconds * 1000)), "duration": .int(Int64(duration * 1000)), "device": "ios",
        ]]]
    }

    static func paused(_ paused: Bool) -> JSON {
        ["action": "Player", "args": ["action": "PausedChanged", "args": ["paused": .bool(paused)]]]
    }
}
