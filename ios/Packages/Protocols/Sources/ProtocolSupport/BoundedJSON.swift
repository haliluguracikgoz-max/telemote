import Foundation
import RemoteCore

/// Size and nesting limits for JSON from a TV. Input over a limit is rejected before parsing, so a
/// broken or hostile TV cannot exhaust memory or the stack.
public struct JSONLimits: Hashable, Sendable {
    public var maximumBytes: Int
    /// Deepest allowed nesting of arrays and objects.
    public var maximumDepth: Int

    public init(maximumBytes: Int, maximumDepth: Int) {
        self.maximumBytes = maximumBytes
        self.maximumDepth = maximumDepth
    }

    /// One control message: a WebSocket frame or a small HTTP body.
    public static let message = JSONLimits(maximumBytes: 256 * 1_024, maximumDepth: 32)
    /// A bulk document: an app list with icon URLs, a channel list.
    public static let document = JSONLimits(maximumBytes: 4 * 1_024 * 1_024, maximumDepth: 48)
}

/// Defensive JSON decoding for adapters. Every failure is a `TVError.protocolViolation` with a
/// static description (never the payload).
public enum BoundedJSON {
    /// Checks `data` against `limits` without building anything: the size, then the nesting depth
    /// (brackets outside strings) and bracket balance. It does not check full JSON syntax.
    public static func validate(_ data: Data, limits: JSONLimits) throws(TVError) {
        guard data.count <= limits.maximumBytes else {
            throw .protocolViolation("JSON too large")
        }
        let problem = data.withUnsafeBytes { buffer in
            scan(buffer, maximumDepth: limits.maximumDepth)
        }
        if let problem {
            throw .protocolViolation(problem)
        }
    }

    /// Decodes `type` from `data` after `validate(_:limits:)`.
    public static func decode<T: Decodable>(
        _ type: T.Type,
        from data: Data,
        limits: JSONLimits = .message,
        decoder: JSONDecoder = JSONDecoder()
    ) throws(TVError) -> T {
        try validate(data, limits: limits)
        do {
            return try decoder.decode(type, from: data)
        } catch {
            throw .protocolViolation("Undecodable JSON")
        }
    }

    /// Decodes `type` from UTF-8 `text` (a WebSocket text frame).
    public static func decode<T: Decodable>(
        _ type: T.Type,
        from text: String,
        limits: JSONLimits = .message,
        decoder: JSONDecoder = JSONDecoder()
    ) throws(TVError) -> T {
        guard text.utf8.count <= limits.maximumBytes else {
            throw .protocolViolation("JSON too large")
        }
        return try decode(type, from: Data(text.utf8), limits: limits, decoder: decoder)
    }

    private static func scan(_ bytes: UnsafeRawBufferPointer, maximumDepth: Int) -> String? {
        var depth = 0
        var inString = false
        var escaped = false
        for byte in bytes {
            if inString {
                if escaped {
                    escaped = false
                } else if byte == UInt8(ascii: "\\") {
                    escaped = true
                } else if byte == UInt8(ascii: "\"") {
                    inString = false
                }
                continue
            }
            switch byte {
            case UInt8(ascii: "\""):
                inString = true
            case UInt8(ascii: "["), UInt8(ascii: "{"):
                depth += 1
                if depth > maximumDepth {
                    return "JSON nested too deeply"
                }
            case UInt8(ascii: "]"), UInt8(ascii: "}"):
                depth -= 1
                if depth < 0 {
                    return "Unbalanced JSON"
                }
            default:
                break
            }
        }
        return depth == 0 && !inString ? nil : "Truncated JSON"
    }
}
