import Foundation

/// Any JSON: what the app passes on without looking inside (the core's
/// actions, a catalog's request, the account's settings).
enum JSON: Codable, Equatable {
    case null
    case bool(Bool)
    case int(Int64)
    case double(Double)
    case string(String)
    case array([JSON])
    case object([String: JSON])

    init(from decoder: Decoder) throws {
        let value = try decoder.singleValueContainer()
        if value.decodeNil() {
            self = .null
        } else if let v = try? value.decode(Bool.self) {
            self = .bool(v)
        } else if let v = try? value.decode(Int64.self) {
            self = .int(v)
        } else if let v = try? value.decode(Double.self) {
            self = .double(v)
        } else if let v = try? value.decode(String.self) {
            self = .string(v)
        } else if let v = try? value.decode([JSON].self) {
            self = .array(v)
        } else {
            self = .object(try value.decode([String: JSON].self))
        }
    }

    func encode(to encoder: Encoder) throws {
        var out = encoder.singleValueContainer()
        switch self {
        case .null: try out.encodeNil()
        case .bool(let v): try out.encode(v)
        case .int(let v): try out.encode(v)
        case .double(let v): try out.encode(v)
        case .string(let v): try out.encode(v)
        case .array(let v): try out.encode(v)
        case .object(let v): try out.encode(v)
        }
    }

    subscript(_ key: String) -> JSON? {
        if case .object(let v) = self { return v[key] }
        return nil
    }

    var string: String? {
        if case .string(let v) = self { return v }
        return nil
    }

    var number: Double? {
        switch self {
        case .int(let v): return Double(v)
        case .double(let v): return v
        default: return nil
        }
    }

    /// The same object with `key` changed.
    func with(_ key: String, _ value: JSON) -> JSON {
        guard case .object(var v) = self else { return self }
        v[key] = value
        return .object(v)
    }

    static func strings(_ values: [String]) -> JSON { .array(values.map { .string($0) }) }

    static func optional(_ value: String?) -> JSON { value.map { .string($0) } ?? .null }
}

extension JSON: ExpressibleByStringLiteral, ExpressibleByIntegerLiteral, ExpressibleByFloatLiteral,
    ExpressibleByBooleanLiteral, ExpressibleByNilLiteral, ExpressibleByArrayLiteral, ExpressibleByDictionaryLiteral {
    init(stringLiteral value: String) { self = .string(value) }
    init(integerLiteral value: Int64) { self = .int(value) }
    init(floatLiteral value: Double) { self = .double(value) }
    init(booleanLiteral value: Bool) { self = .bool(value) }
    init(nilLiteral: ()) { self = .null }
    init(arrayLiteral elements: JSON...) { self = .array(elements) }
    init(dictionaryLiteral elements: (String, JSON)...) {
        self = .object(Dictionary(elements, uniquingKeysWith: { _, last in last }))
    }
}
