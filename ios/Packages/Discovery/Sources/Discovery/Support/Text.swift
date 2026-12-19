import Foundation
import RemoteCore

/// Byte values the parsers look for.
enum ASCIIByte {
    static let tab: UInt8 = 0x09
    static let lineFeed: UInt8 = 0x0A
    static let carriageReturn: UInt8 = 0x0D
    static let space: UInt8 = 0x20
    static let delete: UInt8 = 0x7F

    /// True for printable ASCII and every byte of a multi-byte UTF-8 sequence, plus tab, CR and LF.
    static func isTextByte(_ byte: UInt8) -> Bool {
        if byte == tab || byte == lineFeed || byte == carriageReturn {
            return true
        }
        return byte >= space && byte != delete
    }
}

/// Text that TVs report about themselves (names, models), made safe to store and show.
enum DisplayText {
    /// Control characters become spaces, bidi embedding, override, isolate and mark characters are
    /// dropped (they could disguise a name), the ends are trimmed and the length is capped. Nil when
    /// nothing is left.
    static func clean(_ text: String?, maximumLength: Int = 100) -> String? {
        guard let text else { return nil }
        var scalars = String.UnicodeScalarView()
        for scalar in text.unicodeScalars.prefix(maximumLength * 4) where !isBidiControl(scalar) {
            scalars.append(scalar.properties.generalCategory == .control ? " " : scalar)
        }
        let trimmed = String(scalars).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        return String(trimmed.prefix(maximumLength))
    }

    private static func isBidiControl(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x061C, 0x200E, 0x200F, 0x202A...0x202E, 0x2066...0x2069:
            return true
        default:
            return false
        }
    }
}

/// Identifiers that de-duplicate discovery results (`TVDevice.hardwareIDs`). Each kind has a
/// prefix so values of different kinds never collide; values are lower-cased.
enum HardwareID {
    private static let uuidPrefix = "uuid:"

    static func uuid(_ value: String) -> String {
        uuidPrefix + value.lowercased()
    }

    static func isUUID(_ id: String) -> Bool {
        id.hasPrefix(uuidPrefix)
    }

    static func serial(_ value: String) -> String {
        "serial:" + value.lowercased()
    }

    static func mac(_ value: MACAddress) -> String {
        "mac:" + value.description.lowercased()
    }

    /// A Bluetooth address (Android TV's `bt` TXT key): a match hint only, never used for Wake-on-LAN.
    static func bluetooth(_ value: MACAddress) -> String {
        "bt:" + value.description.lowercased()
    }

    /// The UUID of `uuid:<uuid>`, `uuid:<uuid>::<type>` or a bare UUID, lower-cased; nil when the
    /// value is not a plain hexadecimal UUID (Roku's `uuid:roku:ecp:<serial>`, for example).
    static func uuidValue(_ text: String?) -> String? {
        guard let text else { return nil }
        var body = Substring(text.trimmingCharacters(in: .whitespaces))
        if body.lowercased().hasPrefix(uuidPrefix) {
            body = body.dropFirst(uuidPrefix.count)
        }
        if let separator = body.range(of: "::") {
            body = body[..<separator.lowerBound]
        }
        guard (8...64).contains(body.count), body.allSatisfy({ $0.isASCII && ($0.isHexDigit || $0 == "-") }) else {
            return nil
        }
        return body.lowercased()
    }
}

/// URLs for a host literal: IPv6 literals get brackets and an escaped zone.
enum URLBuilder {
    static func url(scheme: String, host: String, port: Int, path: String) -> URL? {
        let authority: String
        if host.contains(":") {
            authority = "[" + host.replacingOccurrences(of: "%", with: "%25") + "]"
        } else {
            authority = host
        }
        return URL(string: "\(scheme)://\(authority):\(port)\(path)")
    }
}
