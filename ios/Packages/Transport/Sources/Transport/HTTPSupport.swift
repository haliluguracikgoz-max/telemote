import Foundation

/// HTTP header rules shared by the HTTP and WebSocket clients. Foundation only, tested on Linux.
public enum HTTPHeaderRules {
    /// Header names lower-cased. Values of names that differ only in case are joined with ", " in the
    /// sorted order of the original names, so the result is deterministic.
    public static func normalized(_ fields: [String: String]) -> [String: String] {
        var result: [String: String] = [:]
        for name in fields.keys.sorted() {
            guard let value = fields[name] else { continue }
            let key = name.lowercased()
            if let existing = result[key] {
                result[key] = existing + ", " + value
            } else {
                result[key] = value
            }
        }
        return result
    }

    /// True for an RFC 9110 field name: one or more token characters.
    public static func isValidName(_ name: String) -> Bool {
        !name.isEmpty && name.utf8.allSatisfy(isTokenCharacter)
    }

    /// True when `value` cannot break the request framing: no CR, LF, NUL or other control
    /// characters except horizontal tab.
    public static func isValidValue(_ value: String) -> Bool {
        value.utf8.allSatisfy { $0 == 0x09 || ($0 >= 0x20 && $0 != 0x7F) }
    }

    /// Throws `TransportError.invalidURL` (the request cannot be sent as given) when a header could
    /// inject another header or break the request.
    public static func validate(_ headers: [String: String]) throws {
        for (name, value) in headers where !isValidName(name) || !isValidValue(value) {
            throw TransportError.invalidURL
        }
    }

    private static func isTokenCharacter(_ byte: UInt8) -> Bool {
        switch byte {
        case 0x30...0x39, 0x41...0x5A, 0x61...0x7A:  // 0-9, A-Z, a-z
            return true
        default:
            return "!#$%&'*+-.^_`|~".utf8.contains(byte)
        }
    }
}

/// Collects a response body up to a byte limit, so a misbehaving TV cannot make us buffer more
/// (`HTTPRequest.maximumResponseBytes`).
public struct ResponseBodyAccumulator: Sendable {
    public let limit: Int
    public private(set) var body = Data()

    public init(limit: Int) {
        self.limit = max(0, limit)
    }

    /// Throws `TransportError.responseTooLarge` before any byte is read when the declared
    /// Content-Length is over the limit (-1, unknown, passes).
    public func checkDeclaredLength(_ length: Int64) throws {
        guard length <= Int64(limit) else { throw TransportError.responseTooLarge }
    }

    /// Appends `chunk`. Throws `TransportError.responseTooLarge`, and keeps nothing of `chunk`, when
    /// the body would pass the limit.
    public mutating func append(_ chunk: Data) throws {
        guard chunk.count <= limit - body.count else { throw TransportError.responseTooLarge }
        body.append(chunk)
    }

    /// Appends one byte, with the same limit.
    public mutating func append(byte: UInt8) throws {
        guard body.count < limit else { throw TransportError.responseTooLarge }
        body.append(byte)
    }
}
