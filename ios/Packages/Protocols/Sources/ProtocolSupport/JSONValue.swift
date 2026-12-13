import Foundation
import RemoteCore

/// A parsed JSON value, for loosely structured TV messages (SSAP payloads, Samsung events) and for
/// building outgoing frames with literals:
/// `let frame: JSONValue = ["type": "request", "id": .string(id), "uri": "ssap://audio/volumeUp"]`.
///
/// Numbers are `Double`, so integers above 2^53 lose precision. Parse untrusted input with
/// `JSONValue.parse(_:limits:)`, which enforces size and depth limits first.
public enum JSONValue: Hashable, Sendable {
    case null
    case bool(Bool)
    case number(Double)
    case string(String)
    case array([JSONValue])
    case object([String: JSONValue])

    /// The member `key` of an object; nil for other values or a missing key.
    public subscript(key: String) -> JSONValue? {
        if case .object(let members) = self {
            return members[key]
        }
        return nil
    }

    /// The element at `index` of an array; nil for other values or an index out of range.
    public subscript(index: Int) -> JSONValue? {
        if case .array(let elements) = self, elements.indices.contains(index) {
            return elements[index]
        }
        return nil
    }

    public var stringValue: String? {
        if case .string(let value) = self {
            return value
        }
        return nil
    }

    public var doubleValue: Double? {
        if case .number(let value) = self {
            return value
        }
        return nil
    }

    /// The number when it is a whole number that fits in `Int`.
    public var intValue: Int? {
        if case .number(let value) = self {
            return Int(exactly: value)
        }
        return nil
    }

    public var boolValue: Bool? {
        if case .bool(let value) = self {
            return value
        }
        return nil
    }

    public var arrayValue: [JSONValue]? {
        if case .array(let value) = self {
            return value
        }
        return nil
    }

    public var objectValue: [String: JSONValue]? {
        if case .object(let value) = self {
            return value
        }
        return nil
    }

    public var isNull: Bool { self == .null }
}

extension JSONValue {
    /// Parses untrusted JSON after checking `limits`.
    public static func parse(_ data: Data, limits: JSONLimits = .message) throws(TVError) -> JSONValue {
        try BoundedJSON.decode(JSONValue.self, from: data, limits: limits)
    }

    /// Parses an untrusted UTF-8 JSON text (a WebSocket text frame) after checking `limits`.
    public static func parse(_ text: String, limits: JSONLimits = .message) throws(TVError) -> JSONValue {
        try BoundedJSON.decode(JSONValue.self, from: text, limits: limits)
    }

    /// Compact JSON with sorted keys, so frames are deterministic in tests and fixtures.
    public func jsonData() throws(TVError) -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        do {
            return try encoder.encode(self)
        } catch {
            throw .protocolViolation("Unencodable JSON")
        }
    }

    /// `jsonData()` as a string, for WebSocket text frames.
    public func jsonString() throws(TVError) -> String {
        let data = try jsonData()
        guard let text = String(bytes: data, encoding: .utf8) else {
            throw .protocolViolation("Unencodable JSON")
        }
        return text
    }
}

extension JSONValue: Codable {
    public init(from decoder: any Decoder) throws {
        let container = try decoder.singleValueContainer()
        if container.decodeNil() {
            self = .null
        } else if let value = try? container.decode(Bool.self) {
            self = .bool(value)
        } else if let value = try? container.decode(Double.self) {
            self = .number(value)
        } else if let value = try? container.decode(String.self) {
            self = .string(value)
        } else if let value = try? container.decode([JSONValue].self) {
            self = .array(value)
        } else if let value = try? container.decode([String: JSONValue].self) {
            self = .object(value)
        } else {
            throw DecodingError.dataCorruptedError(in: container, debugDescription: "Not a JSON value")
        }
    }

    public func encode(to encoder: any Encoder) throws {
        var container = encoder.singleValueContainer()
        switch self {
        case .null:
            try container.encodeNil()
        case .bool(let value):
            try container.encode(value)
        case .number(let value):
            // Whole numbers go out without a fraction ("5", not "5.0"): some TVs reject "5.0".
            if abs(value) <= 9_007_199_254_740_992, let whole = Int64(exactly: value) {
                try container.encode(whole)
            } else {
                try container.encode(value)
            }
        case .string(let value):
            try container.encode(value)
        case .array(let value):
            try container.encode(value)
        case .object(let value):
            try container.encode(value)
        }
    }
}

extension JSONValue: ExpressibleByNilLiteral {
    public init(nilLiteral: ()) {
        self = .null
    }
}

extension JSONValue: ExpressibleByBooleanLiteral {
    public init(booleanLiteral value: Bool) {
        self = .bool(value)
    }
}

extension JSONValue: ExpressibleByIntegerLiteral {
    public init(integerLiteral value: Int) {
        self = .number(Double(value))
    }
}

extension JSONValue: ExpressibleByFloatLiteral {
    public init(floatLiteral value: Double) {
        self = .number(value)
    }
}

extension JSONValue: ExpressibleByStringLiteral {
    public init(stringLiteral value: String) {
        self = .string(value)
    }
}

extension JSONValue: ExpressibleByArrayLiteral {
    public init(arrayLiteral elements: JSONValue...) {
        self = .array(elements)
    }
}

extension JSONValue: ExpressibleByDictionaryLiteral {
    public init(dictionaryLiteral elements: (String, JSONValue)...) {
        self = .object(Dictionary(elements) { _, last in last })
    }
}
