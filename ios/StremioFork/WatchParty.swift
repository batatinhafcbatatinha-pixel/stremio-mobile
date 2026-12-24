import Foundation

/// Watch together, as on Android and web (WatchParty.kt): a room on the
/// person's service, whose players follow each other. Whoever acts last leads
/// and keeps the room's clock; a remote state is followed when over 2 s off.
@MainActor
final class WatchParty: ObservableObject {
    static let shared = WatchParty()

    enum Status { case off, connecting, on, failed }

    struct Person: Identifiable {
        let id: Int
        let name: String
    }

    struct Emote: Identifiable {
        let id = UUID()
        let from: Int
        let name: String
        let emote: String
    }

    static let emotes = [
        ("funny", "😂"), ("love", "😍"), ("wow", "😮"), ("scared", "😱"), ("sad", "😢"), ("angry", "😠"), ("bored", "🥱"), ("clap", "👏"),
    ]

    @Published private(set) var status = Status.off
    @Published private(set) var room: String?
    @Published private(set) var people: [Person] = []
    @Published private(set) var emotes: [Emote] = []

    private struct Moment {
        let paused: Bool
        let time: Double
        let at: Date
        /// Where it is now: it went on playing since.
        func now(_ date: Date) -> Double { paused ? time : time + max(0, date.timeIntervalSince(at)) }
    }

    private var socket: URLSessionWebSocketTask?
    private var loop: Task<Void, Never>?
    private var leader = false
    private var applyingUntil = Date.distantPast
    private var last: Moment?
    private var lastBeat = Date.distantPast

    static func newCode() -> String { String((0..<6).map { _ in "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".randomElement()! }) }
    static func valid(_ code: String) -> Bool { code.has("^[A-Za-z0-9-]{3,32}$") }

    /// A link that opens the title in the room on a PC or TV.
    static func invite(_ service: String, _ meta: Meta, video: String?, code: String) -> String {
        let path = (["detail", meta.type, meta.id] + [video].compactMap { $0 }).map(\.escaped).joined(separator: "/")
        return "\(service)/app/#/\(path)?party=\(code)&partyServer=\(service.escaped)"
    }

    func join(_ service: String, _ code: String, name: String, media: String) {
        leave()
        let address = service.trimmingCharacters(in: CharacterSet(charactersIn: "/ ")) + "/party/" + code.uppercased()
        guard address.hasPrefix("http"), let url = URL(string: "ws" + address.dropFirst(4)) else { return }
        room = code.uppercased()
        status = .connecting
        let socket = URLSession.shared.webSocketTask(with: url)
        self.socket = socket
        socket.resume()
        send(["type": "join", "name": .string(name), "media": .string(media)])
        loop = Task {
            await withTaskGroup(of: Void.self) { group in
                group.addTask { await self.listen(socket) }
                group.addTask { await self.watch() }
            }
        }
    }

    func leave() {
        loop?.cancel()
        loop = nil
        socket?.cancel(with: .normalClosure, reason: nil)
        socket = nil
        leader = false
        last = nil
        room = nil
        people = []
        emotes = []
        status = .off
    }

    func react(_ emote: String) { send(["type": "emote", "emote": .string(emote)]) }

    private func send(_ message: JSON) {
        guard let data = try? JSONEncoder().encode(message), let text = String(data: data, encoding: .utf8) else { return }
        socket?.send(.string(text)) { _ in }
    }

    private struct Message: Decodable {
        struct Someone: Decodable {
            let id: Int
            let name: String
        }
        struct State: Decodable {
            let paused: Bool
            let time: Double
            let at: Double?
        }
        let type: String
        let state: State?
        let paused: Bool?
        let time: Double?
        let at: Double?
        let people: [Someone]?
        let members: [String]?
        let id: Int?
        let name: String?
        let emote: String?
    }

    private func listen(_ socket: URLSessionWebSocketTask) async {
        while !Task.isCancelled {
            do {
                guard case .string(let text) = try await socket.receive() else { continue }
                if let message = try? JSONDecoder().decode(Message.self, from: Data(text.utf8)) { received(message) }
            } catch {
                if socket === self.socket { status = .failed }
                return
            }
        }
    }

    private func received(_ message: Message) {
        switch message.type {
        case "welcome":
            status = .on
            if let state = message.state { follow(state) } else { sendState() }
        case "members":
            people = message.people?.map { Person(id: $0.id, name: $0.name) }
                ?? (message.members ?? []).enumerated().map { Person(id: -1 - $0.offset, name: $0.element) }
        case "state":
            if let paused = message.paused, let time = message.time { follow(.init(paused: paused, time: time, at: message.at)) }
        case "emote":
            let emote = Emote(from: message.id ?? 0, name: message.name ?? "", emote: message.emote ?? "")
            emotes = emotes.filter { $0.from != emote.from } + [emote]
            Task {
                try? await Task.sleep(nanoseconds: 3_500_000_000)
                emotes.removeAll { $0.id == emote.id }
            }
        default: break
        }
    }

    private var here: Moment { Moment(paused: Player.shared.paused, time: Player.shared.exactPosition, at: Date()) }

    private func sendState() {
        guard Player.shared.duration > 0 else { return }
        leader = true
        let now = here
        send(["type": "state", "paused": .bool(now.paused), "time": .int(Int64(now.time * 1000))])
    }

    private func follow(_ state: Message.State) {
        leader = false
        let date = Date()
        let sent = state.at.map { Date(timeIntervalSince1970: $0 / 1000) } ?? date
        let target = Moment(paused: state.paused, time: state.time / 1000, at: sent).now(date)
        let local = here
        last = Moment(paused: state.paused, time: target, at: date)
        let far = abs(local.time - target) > 2, other = local.paused != state.paused
        guard far || other else { return }
        applyingUntil = date.addingTimeInterval(1.5)
        if far { Player.shared.seek(to: target) }
        if other { Player.shared.setPaused(state.paused) }
    }

    /// Play, pause and seeks done here go to the room, not the echo of its own.
    private func watch() async {
        while !Task.isCancelled {
            try? await Task.sleep(nanoseconds: 300_000_000)
            guard status == .on, Player.shared.duration > 0 else { continue }
            let now = here, before = last
            last = now
            if now.at >= applyingUntil, let before, before.paused != now.paused || abs(now.time - before.now(now.at)) > 2 {
                sendState()
                lastBeat = now.at
            } else if leader, !now.paused, now.at.timeIntervalSince(lastBeat) >= 5 {
                sendState()
                lastBeat = now.at
            }
        }
    }
}
