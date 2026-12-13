import Foundation
import ProtocolSupport
import RemoteCore

/// An app as listed by `ed.installedApp.get`.
struct SamsungApp: Hashable, Sendable {
    var id: String
    var name: String
    var launchType: SamsungLaunchType
}

/// A message from the TV (docs/protocols/samsung.md §4.5), decoded by the "Decoder rules" in
/// `shared/protocol-fixtures/samsung/README.md`. Whether an event matters depends on the context
/// (handshake or session); `SamsungHandshake` and the controller apply it.
enum SamsungEvent: Hashable, Sendable {
    /// `ms.channel.connect`, with the normalised token when the TV sent a usable one.
    case connected(token: String?)
    /// `ms.channel.unauthorized`: denied now or earlier, or the port refuses this client.
    case unauthorized
    /// `ms.channel.timeOut`: the prompt timed out, or the TV refused without a prompt.
    case pairingTimedOut
    /// `ms.error`, with `data.message` when it is a string.
    case error(message: String?)
    case installedApps([SamsungApp])
    /// `ed.installedApp.get` whose `data.data` is not an array.
    case invalidInstalledApps
    /// `ed.apps.launch`: true only for `200` or `"200"`.
    case launchResult(Bool)
    case textInputStarted
    case textInputEnded
    /// `ms.remote.imeUpdate`: the focused field's current text.
    case textInputUpdated(String)
    case touchEnabled
    case touchDisabled
    /// `ed.edenTV.update`: the installed apps changed.
    case appsChanged
    /// Anything else, including `ms.remote.imeUpdate` with data that is not base64 UTF-8.
    case ignored
}

extension SamsungEvent {
    /// Larger messages are rejected (the transport closes with 1009).
    static let maximumMessageBytes = 1_048_576
    static let maximumTokenLength = 256
    static let maximumAppIDLength = 128
    static let maximumAppNameLength = 256
    /// The error for a message over `maximumMessageBytes` (the fixtures' `reject-oversized`).
    static let messageTooLarge = TVError.protocolViolation("Message too large")
    /// Reply keys for `PendingReplies`: the event name the TV answers with.
    static let installedAppsEvent = "ed.installedApp.get"
    static let launchEvent = "ed.apps.launch"
    private static let limits = JSONLimits(maximumBytes: maximumMessageBytes, maximumDepth: 32)

    /// Decodes one text frame. Throws `messageTooLarge` for a message over `maximumMessageBytes`
    /// UTF-8 bytes, and another `TVError.protocolViolation` for text that is not a JSON object or an
    /// object without a string `event`.
    static func decode(_ text: String) throws(TVError) -> SamsungEvent {
        guard text.utf8.count <= maximumMessageBytes else { throw messageTooLarge }
        let message = try JSONValue.parse(text, limits: limits)
        guard case .object(let members) = message, let event = members["event"]?.stringValue else {
            throw .protocolViolation("Not an event")
        }
        let data = members["data"]
        switch event {
        case "ms.channel.connect":
            return .connected(token: connectToken(data))
        case "ms.channel.unauthorized":
            return .unauthorized
        case "ms.channel.timeOut":
            return .pairingTimedOut
        case "ms.error":
            return .error(message: data?["message"]?.stringValue)
        case Self.installedAppsEvent:
            return decodeInstalledApps(data)
        case Self.launchEvent:
            return .launchResult(data == .number(200) || data == .string("200"))
        case "ms.remote.imeUpdate":
            guard let text = decodeBase64UTF8(data?.stringValue) else { return .ignored }
            return .textInputUpdated(text)
        default:
            return simpleEvents[event] ?? .ignored
        }
    }

    private static let simpleEvents: [String: SamsungEvent] = [
        "ms.remote.imeStart": .textInputStarted,
        "ms.remote.imeEnd": .textInputEnded,
        "ms.remote.touchEnable": .touchEnabled,
        "ms.remote.touchDisable": .touchDisabled,
        "ed.edenTV.update": .appsChanged,
    ]

    /// `data.token` when present and not null; else `attributes.token` of our own entry in
    /// `data.clients` (the one whose `id` equals `data.id`); else nil. A reconnect with a valid
    /// token may carry no `data.token` (docs §4.2).
    static func connectToken(_ data: JSONValue?) -> String? {
        guard case .object(let members)? = data else { return nil }
        if let token = members["token"], token != .null {
            return normalizedToken(token)
        }
        guard case .array(let clients)? = members["clients"], let ownID = members["id"] else { return nil }
        for client in clients {
            guard case .object(let entry) = client, entry["id"] == ownID else { continue }
            guard case .object(let attributes)? = entry["attributes"] else { return nil }
            return normalizedToken(attributes["token"])
        }
        return nil
    }

    /// A token is 1 to 256 printable ASCII characters, or a safe non-negative integer kept as its
    /// decimal string. Anything else counts as no token.
    static func normalizedToken(_ value: JSONValue?) -> String? {
        switch value {
        case .string(let text)?:
            let bytes = Array(text.utf8)
            guard (1...maximumTokenLength).contains(bytes.count), bytes.allSatisfy({ (0x21...0x7E).contains($0) })
            else { return nil }
            return text
        case .number(let number)?:
            guard number >= 0, number <= 9_007_199_254_740_991, let integer = Int(exactly: number) else { return nil }
            return String(integer)
        default:
            return nil
        }
    }

    /// Keeps entries whose `appId` has 1 to 128 and whose `name` has 1 to 256 UTF-16 code units.
    /// The name is shown, so it is cleaned like the TV's own name (`SamsungDeviceInfo.displayText`)
    /// and an entry whose name is left empty is skipped. `app_type` 4 (a number or a digit string)
    /// launches with `NATIVE_LAUNCH`, anything else with `DEEP_LINK`.
    static func decodeInstalledApps(_ data: JSONValue?) -> SamsungEvent {
        guard case .array(let entries)? = data?["data"] else { return .invalidInstalledApps }
        var apps: [SamsungApp] = []
        for entry in entries {
            guard case .object(let fields) = entry,
                let id = fields["appId"]?.stringValue, (1...maximumAppIDLength).contains(id.utf16.count),
                let raw = fields["name"]?.stringValue, (1...maximumAppNameLength).contains(raw.utf16.count),
                let name = SamsungDeviceInfo.displayText(raw, maximumLength: maximumAppNameLength)
            else { continue }
            let native = appType(fields["app_type"]) == 4
            apps.append(SamsungApp(id: id, name: name, launchType: native ? .nativeLaunch : .deepLink))
        }
        return .installedApps(apps)
    }

    private static func appType(_ value: JSONValue?) -> Double? {
        switch value {
        case .number(let number)?:
            return number
        case .string(let text)?:
            guard !text.isEmpty, text.utf8.allSatisfy({ (0x30...0x39).contains($0) }) else { return nil }
            return Double(text)
        default:
            return nil
        }
    }

    /// Strict, canonical base64 (standard alphabet, padded) holding valid UTF-8; nil for anything else.
    static func decodeBase64UTF8(_ text: String?) -> String? {
        guard let text else { return nil }
        let bytes = Array(text.utf8)
        guard bytes.count.isMultiple(of: 4) else { return nil }
        if bytes.isEmpty {
            return ""
        }
        var padding = 0
        for (index, byte) in bytes.enumerated() {
            if byte == UInt8(ascii: "=") {
                guard index >= bytes.count - 2 else { return nil }
                padding += 1
            } else if padding > 0 || !isBase64Character(byte) {
                return nil
            }
        }
        // The standard library's UTF-8 check keeps a leading U+FEFF and refuses invalid UTF-8 alike on
        // every platform. Re-encoding must give the same text, so set unused bits in the last group
        // (non-canonical base64 some decoders tolerate and others refuse) are refused everywhere.
        guard let data = Data(base64Encoded: text), let decoded = String(validating: data, as: UTF8.self),
            Data(decoded.utf8).base64EncodedString() == text
        else { return nil }
        return decoded
    }

    private static func isBase64Character(_ byte: UInt8) -> Bool {
        switch byte {
        case UInt8(ascii: "A")...UInt8(ascii: "Z"), UInt8(ascii: "a")...UInt8(ascii: "z"),
            UInt8(ascii: "0")...UInt8(ascii: "9"), UInt8(ascii: "+"), UInt8(ascii: "/"):
            true
        default:
            false
        }
    }
}
