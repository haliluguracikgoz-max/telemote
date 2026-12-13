import Foundation
import RemoteCore
import Transport

/// One launch parameter (`contentId`, `mediaType`, `ch`...).
struct ECPParameter: Hashable, Sendable {
    var name: String
    var value: String
}

/// ECP request targets (path and query), percent-encoded exactly as the fixtures' `encoding`
/// cases expect (docs/protocols/roku.md sections 5.10, 5.11 and 6).
enum ECPTarget {
    static let deviceInfo = "/query/device-info"
    static let apps = "/query/apps"
    static let activeApp = "/query/active-app"
    static let mediaPlayer = "/query/media-player"
    static let tvChannels = "/query/tv-channels"
    static let audioDevice = "/query/audio-device"

    /// `/keypress/Home` for a tap, `/keydown/Right` and `/keyup/Right` for a hold.
    static func key(_ name: String, _ action: KeyAction) -> String {
        "/\(command(for: action))/\(percentEncoded(name))"
    }

    static func command(for action: KeyAction) -> String {
        switch action {
        case .tap:
            return "keypress"
        case .down:
            return "keydown"
        case .up:
            return "keyup"
        }
    }

    /// One `/keypress/Lit_<character>` per Unicode scalar of the NFC form of `text`, in order;
    /// control characters (C0, DEL, C1) are dropped: "é€" -> `Lit_%C3%A9`, `Lit_%E2%82%AC`.
    static func literals(_ text: String) -> [String] {
        text.precomposedStringWithCanonicalMapping.unicodeScalars
            .filter { !isControl($0) }
            .map { "/keypress/Lit_" + percentEncoded(scalar: $0) }
    }

    /// `/launch/<appId>`, with `?name=value&...` when there are parameters.
    static func launch(_ appID: String, parameters: [ECPParameter] = []) -> String {
        let path = "/launch/" + percentEncoded(appID)
        guard !parameters.isEmpty else {
            return path
        }
        let query = parameters.map { percentEncoded($0.name) + "=" + percentEncoded($0.value) }
        return path + "?" + query.joined(separator: "&")
    }

    static func icon(_ appID: String) -> String {
        "/query/icon/" + percentEncoded(appID)
    }

    /// The launch parameters for `Command.launchApp`'s deep link: query-style pairs
    /// (`contentId=abc&mediaType=episode`; values may be percent-encoded, a leading `?` is
    /// ignored) or, without any `=`, a bare content id. Nil when the link is too long, has an
    /// empty name or more than 16 parameters.
    static func launchParameters(deepLink: String?) -> [ECPParameter]? {
        guard let deepLink else {
            return []
        }
        guard deepLink.count <= Command.Limits.maximumIdentifierLength else {
            return nil
        }
        let link = deepLink.hasPrefix("?") ? String(deepLink.dropFirst()) : deepLink
        guard !link.isEmpty else {
            return []
        }
        guard link.contains("=") else {
            return [ECPParameter(name: "contentId", value: link)]
        }
        var parameters: [ECPParameter] = []
        for pair in link.split(separator: "&") {
            let parts = pair.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
            let name = decoded(parts[0])
            guard !name.isEmpty else {
                return nil
            }
            parameters.append(ECPParameter(name: name, value: parts.count > 1 ? decoded(parts[1]) : ""))
        }
        return (1...16).contains(parameters.count) ? parameters : nil
    }

    /// Percent-encodes every UTF-8 byte except ASCII letters, digits and `- . _ ~`, with uppercase
    /// hexadecimal digits (a space is `%20`, never `+`).
    static func percentEncoded(_ value: String) -> String {
        value.unicodeScalars.map { percentEncoded(scalar: $0) }.joined()
    }

    static func percentEncoded(scalar: Unicode.Scalar) -> String {
        let text = String(Character(scalar))
        guard !isUnreserved(scalar) else {
            return text
        }
        return text.utf8.map { "%" + hexByte($0) }.joined()
    }

    private static let hexDigits = Array("0123456789ABCDEF")

    private static func hexByte(_ byte: UInt8) -> String {
        String([hexDigits[Int(byte >> 4)], hexDigits[Int(byte & 0x0F)]])
    }

    private static func isUnreserved(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x30...0x39, 0x41...0x5A, 0x61...0x7A, 0x2D, 0x2E, 0x5F, 0x7E:
            return true
        default:
            return false
        }
    }

    /// C0 controls, DEL and C1 controls: nothing an on-screen keyboard can type.
    private static func isControl(_ scalar: Unicode.Scalar) -> Bool {
        scalar.value <= 0x1F || (0x7F...0x9F).contains(scalar.value)
    }

    private static func decoded(_ component: Substring) -> String {
        let text = String(component)
        return text.removingPercentEncoding ?? text
    }
}

/// Request timeouts and answer size limits (docs/protocols/roku.md section 3).
enum ECPTiming {
    static let command: Duration = .seconds(2)
    static let query: Duration = .seconds(3)
    static let icon: Duration = .seconds(5)
    /// Command answers are empty; the Limited refusal is 40 bytes.
    static let commandResponseLimit = 65_536
    static let iconResponseLimit = 2_097_152

    /// The timeout and answer size limit of a request: commands, icons, other queries.
    static func budget(_ method: HTTPRequest.Method, _ target: String) -> (timeout: Duration, limit: Int) {
        if method == .post {
            return (command, commandResponseLimit)
        }
        if target.hasPrefix("/query/icon/") {
            return (icon, iconResponseLimit)
        }
        return (query, ECPXML.maximumBytes)
    }
}

/// How the adapter classifies an ECP answer: the contract of docs/protocols/roku.md section 9.1
/// and of the fixtures' `expect.outcome`. The first matching rule wins.
enum ECPOutcome: String, Hashable, Sendable, CaseIterable {
    case ok
    case limitedMode
    case controlDisabled
    case forbidden
    case notFound
    case badRequest
    case otherError
    /// No HTTP answer at all; the transport reports it, `classify` never returns it.
    case unreachable

    private static let limitedModeMarker = Array("limited mode".utf8)

    static func classify(status: Int, body: Data) -> ECPOutcome {
        switch status {
        case 200...299:
            return .ok
        case 403:
            return containsLimitedModeMarker(body) ? .limitedMode : .forbidden
        case 401:
            return .controlDisabled
        case 404:
            return .notFound
        case 400:
            return .badRequest
        default:
            return .otherError
        }
    }

    /// The error the adapter throws for this outcome; nil for `ok`. Disabled and a bare 403 need
    /// the same fix as Limited (set "Control by mobile apps" to Enabled, then check the network),
    /// so they share `TVError.limitedMode` and its guide; `RokuECPController.controlMode` tells
    /// them apart.
    var error: TVError? {
        switch self {
        case .ok:
            return nil
        case .limitedMode, .controlDisabled, .forbidden:
            return .limitedMode
        case .notFound:
            return .unsupported
        case .badRequest:
            return .protocolViolation("ECP request refused as malformed")
        case .otherError:
            return .protocolViolation("Unexpected ECP status")
        case .unreachable:
            return .unreachable
        }
    }

    /// The body contains `limited mode` in any ASCII case.
    private static func containsLimitedModeMarker(_ body: Data) -> Bool {
        let bytes = Array(body)
        let marker = limitedModeMarker
        guard bytes.count >= marker.count else {
            return false
        }
        return (0...(bytes.count - marker.count)).contains { start in
            marker.indices.allSatisfy { offset in
                let byte = bytes[start + offset]
                let lowercased = (0x41...0x5A).contains(byte) ? byte + 0x20 : byte
                return lowercased == marker[offset]
            }
        }
    }
}

/// Image signatures for app icons: decode by content, not by `Content-Type`.
enum ECPImage {
    static func isImage(_ data: Data) -> Bool {
        let bytes = Array(data.prefix(12))
        let isPNG = bytes.starts(with: [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A])
        let isJPEG = bytes.starts(with: [0xFF, 0xD8, 0xFF])
        let isGIF = bytes.starts(with: [0x47, 0x49, 0x46, 0x38])
        let isRIFF = bytes.starts(with: [0x52, 0x49, 0x46, 0x46])
        let isWebP = isRIFF && bytes.count == 12 && bytes[8...].elementsEqual([0x57, 0x45, 0x42, 0x50])
        return isPNG || isJPEG || isGIF || isWebP
    }
}
