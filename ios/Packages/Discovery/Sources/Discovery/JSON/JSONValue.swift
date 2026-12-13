import Foundation

/// A JSON value read by shape rather than by a fixed schema: TV answers mix types and change
/// between firmware versions.
enum JSONValue: Hashable, Sendable {
    case null
    case bool(Bool)
    case number(Double)
    case string(String)
    case array([JSONValue])
    case object([String: JSONValue])

    /// Decodes `data` when it is at most `maximumBytes` long and nests at most `maximumDepth` deep.
    /// The depth is checked before decoding, so hostile input cannot exhaust the stack.
    static func decode(_ data: Data, maximumBytes: Int = 262_144, maximumDepth: Int = 32) -> JSONValue? {
        guard data.count <= maximumBytes, nestingDepth(of: data) <= maximumDepth else { return nil }
        return try? JSONDecoder().decode(JSONValue.self, from: data)
    }

    static func decode(_ text: String) -> JSONValue? {
        decode(Data(text.utf8))
    }

    /// The deepest array or object nesting in `data`, not counting brackets inside strings.
    static func nestingDepth(of data: Data) -> Int {
        var depth = 0
        var deepest = 0
        var isInString = false
        var isEscaped = false
        for byte in data {
            if isInString {
                if isEscaped {
                    isEscaped = false
                } else if byte == UInt8(ascii: "\\") {
                    isEscaped = true
                } else if byte == UInt8(ascii: "\"") {
                    isInString = false
                }
                continue
            }
            switch byte {
            case UInt8(ascii: "\""):
                isInString = true
            case UInt8(ascii: "["), UInt8(ascii: "{"):
                depth += 1
                deepest = max(deepest, depth)
            case UInt8(ascii: "]"), UInt8(ascii: "}"):
                depth -= 1
            default:
                break
            }
        }
        return deepest
    }

    subscript(key: String) -> JSONValue? {
        guard case .object(let object) = self else { return nil }
        return object[key]
    }

    var stringValue: String? {
        guard case .string(let value) = self else { return nil }
        return value
    }

    var isObject: Bool {
        guard case .object = self else { return false }
        return true
    }

    /// `"true"` and `"false"` (any case) or a JSON boolean; nil for anything else. Samsung reports
    /// its flags as strings.
    var flag: Bool? {
        switch self {
        case .bool(let value):
            return value
        case .string(let text):
            switch text.lowercased() {
            case "true":
                return true
            case "false":
                return false
            default:
                return nil
            }
        default:
            return nil
        }
    }
}

extension JSONValue: Decodable {
    init(from decoder: any Decoder) throws {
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
        } else {
            let object = try container.decode([String: JSONValue].self)
            self = .object(object)
        }
    }
}
