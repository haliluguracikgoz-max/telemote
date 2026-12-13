import Foundation

/// A JSON value for fixtures and scripted conversations. Equality is semantic: object key order,
/// whitespace and number spelling (`1` and `1.0`) do not matter. Numbers are Doubles, exact for
/// integers up to 2^53. A separate type from ProtocolSupport's `JSONValue`, so a test can import
/// both modules.
public enum FixtureJSON: Hashable, Sendable {
    case null
    case bool(Bool)
    case number(Double)
    case string(String)
    case array([FixtureJSON])
    case object([String: FixtureJSON])

    /// Parses JSON text (any value, not only objects and arrays). Nil when it is not valid JSON.
    public init?(parsing text: String) {
        self.init(parsing: Data(text.utf8))
    }

    /// Parses UTF-8 JSON. Nil when it is not valid JSON.
    public init?(parsing data: Data) {
        guard let value = try? JSONDecoder().decode(FixtureJSON.self, from: data) else { return nil }
        self = value
    }

    /// Compact JSON with sorted object keys: the same text for semantically equal values.
    public var jsonText: String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        guard let data = try? encoder.encode(self), let text = String(data: data, encoding: .utf8) else {
            return "null"
        }
        return text
    }

    /// True when every key and value of `pattern` appears here: objects may have extra keys,
    /// arrays must have the same length and match element by element, scalars must be equal.
    public func contains(_ pattern: FixtureJSON) -> Bool {
        switch (self, pattern) {
        case (.object(let fields), .object(let patternFields)):
            return patternFields.allSatisfy { key, value in fields[key]?.contains(value) ?? false }
        case (.array(let elements), .array(let patternElements)):
            return elements.count == patternElements.count
                && zip(elements, patternElements).allSatisfy { $0.contains($1) }
        default:
            return self == pattern
        }
    }

    public subscript(key: String) -> FixtureJSON? {
        guard case .object(let fields) = self else { return nil }
        return fields[key]
    }

    public subscript(index: Int) -> FixtureJSON? {
        guard case .array(let elements) = self, elements.indices.contains(index) else { return nil }
        return elements[index]
    }

    public var stringValue: String? {
        guard case .string(let value) = self else { return nil }
        return value
    }

    public var doubleValue: Double? {
        guard case .number(let value) = self else { return nil }
        return value
    }

    /// The number as an Int when it is integral and in range.
    public var intValue: Int? {
        guard case .number(let value) = self, value.rounded() == value, let integer = Int(exactly: value) else {
            return nil
        }
        return integer
    }

    public var boolValue: Bool? {
        guard case .bool(let value) = self else { return nil }
        return value
    }

    public var arrayValue: [FixtureJSON]? {
        guard case .array(let value) = self else { return nil }
        return value
    }

    public var objectValue: [String: FixtureJSON]? {
        guard case .object(let value) = self else { return nil }
        return value
    }

    /// Re-decodes this value as `type` (for example a fixture section into a test struct).
    public func decode<T: Decodable>(_ type: T.Type) throws -> T {
        try JSONDecoder().decode(type, from: Data(jsonText.utf8))
    }
}

extension FixtureJSON: Codable {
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
        } else if let value = try? container.decode([FixtureJSON].self) {
            self = .array(value)
        } else if let value = try? container.decode([String: FixtureJSON].self) {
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
            // Whole numbers stay integers (`1`, not `1.0`) on every platform, as a TV sends them.
            if value.rounded() == value, abs(value) <= 9_007_199_254_740_992 {
                try container.encode(Int64(value))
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

extension FixtureJSON: CustomStringConvertible {
    public var description: String { jsonText }
}

extension FixtureJSON: ExpressibleByNilLiteral, ExpressibleByBooleanLiteral, ExpressibleByIntegerLiteral,
    ExpressibleByFloatLiteral, ExpressibleByStringLiteral, ExpressibleByArrayLiteral,
    ExpressibleByDictionaryLiteral
{
    public init(nilLiteral: ()) {
        self = .null
    }

    public init(booleanLiteral value: Bool) {
        self = .bool(value)
    }

    public init(integerLiteral value: Int) {
        self = .number(Double(value))
    }

    public init(floatLiteral value: Double) {
        self = .number(value)
    }

    public init(stringLiteral value: String) {
        self = .string(value)
    }

    public init(arrayLiteral elements: FixtureJSON...) {
        self = .array(elements)
    }

    public init(dictionaryLiteral elements: (String, FixtureJSON)...) {
        self = .object(Dictionary(elements, uniquingKeysWith: { _, last in last }))
    }
}
