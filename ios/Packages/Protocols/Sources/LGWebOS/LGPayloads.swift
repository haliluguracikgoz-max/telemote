import Foundation
import ProtocolSupport
import RemoteCore
import Transport

// Decoders for SSAP payloads (docs/protocols/lg.md sections 5 and 7). Pure and defensive: a field
// with the wrong type or out of range is left out, never trusted.

/// Text from the TV: display names are cleaned, identifiers that go back to the TV are checked.
enum LGText {
    /// Display names are cut to this many characters.
    static let maximumNameLength = 128
    /// Identifiers (app, input, channel ids) longer than this are rejected.
    static let maximumIdentifierBytes = 512

    /// A name to show: control characters, bidirectional controls and line separators removed,
    /// whitespace trimmed, cut to `maximumNameLength`. Nil when nothing is left.
    static func displayName(_ raw: String?) -> String? {
        guard let raw else { return nil }
        var scalars = String.UnicodeScalarView()
        for scalar in raw.unicodeScalars.prefix(maximumNameLength * 4) where isDisplayable(scalar) {
            scalars.append(scalar)
        }
        let trimmed = String(scalars).trimmingCharacters(in: .whitespacesAndNewlines)
        let name = String(trimmed.prefix(maximumNameLength))
        return name.isEmpty ? nil : name
    }

    /// An identifier the TV gave and gets back unchanged: nil when empty, too long or containing
    /// control characters.
    static func identifier(_ raw: String?) -> String? {
        guard let raw, !raw.isEmpty, raw.utf8.count <= maximumIdentifierBytes,
            !raw.unicodeScalars.contains(where: isControl)
        else { return nil }
        return raw
    }

    private static func isControl(_ scalar: Unicode.Scalar) -> Bool {
        scalar.properties.generalCategory == .control
    }

    private static func isDisplayable(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x200E, 0x200F, 0x202A...0x202E, 0x2066...0x2069:
            return false  // bidirectional marks, embeddings, overrides and isolates
        default:
            break
        }
        switch scalar.properties.generalCategory {
        case .control, .surrogate, .lineSeparator, .paragraphSeparator:
            return false
        default:
            return true
        }
    }
}

/// Host comparisons for URLs the TV reports.
enum LGHost {
    /// True when `host` is the same address as `tvHost` (brackets, zone and case ignored).
    static func isSame(_ host: String, as tvHost: String) -> Bool {
        if let lhs = HostAddress.ipv4Octets(host), let rhs = HostAddress.ipv4Octets(tvHost) {
            return lhs == rhs
        }
        if let lhs = HostAddress.ipv6Bytes(host), let rhs = HostAddress.ipv6Bytes(tvHost) {
            return lhs == rhs
        }
        return !host.isEmpty && host.lowercased() == tvHost.lowercased()
    }
}

/// Icon URLs the app may load: http or https on the TV itself (icons are served on port 3000).
enum LGIcons {
    static func url(_ raw: String?, tvHost: String) -> URL? {
        guard let raw, raw.utf8.count <= 2_048, let components = URLComponents(string: raw),
            let scheme = components.scheme?.lowercased(), scheme == "http" || scheme == "https",
            let host = components.host, LGHost.isSame(host, as: tvHost),
            components.user == nil, components.password == nil
        else { return nil }
        return components.url
    }
}

/// What `hello` says about the TV (docs/protocols/lg.md section 5.1).
struct LGHelloInfo: Hashable, Sendable {
    /// The TV's stable identity: the stored key belongs to it. A device identifier: never logged.
    var deviceUUID: String?
    /// The major number of `deviceOSReleaseVersion` (11 on webOS 26-generation firmware).
    var releaseMajor: Int?

    init(payload: [String: JSONValue]) {
        deviceUUID = LGText.identifier(payload["deviceUUID"]?.stringValue)
        if let version = payload["deviceOSReleaseVersion"]?.stringValue {
            releaseMajor = Self.majorVersion(version)
        }
    }

    /// `"11.2.0"` gives 11; nil for anything that does not start with a small number.
    static func majorVersion(_ text: String) -> Int? {
        guard let first = text.split(separator: ".", maxSplits: 1).first, first.count <= 3,
            let major = Int(first), major >= 0
        else { return nil }
        return major
    }
}

/// The client key in a `registered` payload (docs/protocols/lg.md section 5.3).
enum LGClientKey {
    /// Keys are 32 hex characters in practice; treat them as opaque up to this length.
    static let maximumLength = 256

    /// The new key; nil when the TV sent none (keep the stored one). A key that is not a short,
    /// printable ASCII string fails the registration.
    static func parse(_ payload: [String: JSONValue]) throws(TVError) -> String? {
        switch payload["client-key"] {
        case nil, .null?:
            return nil
        case .string(let key)?:
            guard isUsable(key) else {
                throw .protocolViolation("Unusable client key")
            }
            return key
        default:
            throw .protocolViolation("Client key is not a string")
        }
    }

    static func isUsable(_ key: String) -> Bool {
        guard !key.isEmpty, key.utf8.count <= maximumLength else { return false }
        return key.unicodeScalars.allSatisfy { (0x21...0x7E).contains($0.value) }
    }
}

/// The volume as the TV reports it (docs/protocols/lg.md section 7.1): the `volumeStatus` shape of
/// webOS 5 and later, or the flat shape of webOS 3.5.
struct LGVolumeStatus: Hashable, Sendable {
    /// 0...100; nil when the TV reports none (-1 while the sound goes to an ARC soundbar).
    var level: Int?
    var isMuted: Bool?
    /// `setVolume` works: false for external speakers that only step.
    var acceptsLevel: Bool

    /// Nil when the payload has neither a usable level nor a mute state.
    init?(payload: [String: JSONValue]) {
        let level: Int?
        let isMuted: Bool?
        let adjustable: Bool
        if case .object(let status)? = payload["volumeStatus"] {
            level = Self.parseLevel(status["volume"], maximum: status["maxVolume"])
            isMuted = status["muteStatus"]?.boolValue
            adjustable = status["adjustVolume"]?.boolValue ?? true
        } else {
            level = Self.parseLevel(payload["volume"], maximum: payload["volumeMax"])
            isMuted = payload["muted"]?.boolValue ?? payload["mute"]?.boolValue
            adjustable = true
        }
        guard level != nil || isMuted != nil else { return nil }
        self.level = level
        self.isMuted = isMuted
        self.acceptsLevel = level != nil && adjustable
    }

    /// A whole number in 0...100, not above the reported maximum (`-0.0e0` is not a level).
    private static func parseLevel(_ value: JSONValue?, maximum: JSONValue?) -> Int? {
        guard let number = value?.doubleValue, number.sign == .plus, let volume = value?.intValue,
            (0...100).contains(volume)
        else { return nil }
        if let maximum = maximum?.intValue, maximum > 0, volume > maximum {
            return nil
        }
        return volume
    }
}

/// The TV's power state (docs/protocols/lg.md section 7.4).
struct LGPowerState: Hashable, Sendable {
    var state: String
    var processing: String?

    init?(payload: [String: JSONValue]) {
        guard let state = payload["state"]?.stringValue, state.utf8.count <= 64 else { return nil }
        self.state = state
        if let processing = payload["processing"]?.stringValue {
            self.processing = String(processing.prefix(64))
        }
    }

    /// The screen is off while the TV stays on (`turnOffScreen`).
    var isScreenOff: Bool { state == "Screen Off" }

    /// Off or shutting down, by aiowebostv's rule.
    var isTurningOff: Bool {
        if ["Power Off", "Suspend", "Active Standby"].contains(state) {
            return true
        }
        guard let processing = processing?.lowercased() else { return false }
        return ["power off", "active standby", "suspend"].contains { processing.contains($0) }
    }
}

/// The app in front (`getForegroundAppInfo`).
enum LGForegroundApp {
    static let liveTV = "com.webos.app.livetv"

    /// The app id; nil on the home screen (some firmware sends an empty id).
    static func appID(from payload: [String: JSONValue]) -> String? {
        LGText.identifier(payload["appId"]?.stringValue)
    }
}

/// Service names from `api/getServiceList`.
enum LGServices {
    static func names(from payload: [String: JSONValue]) -> Set<String> {
        let services = payload["services"]?.arrayValue ?? []
        return Set(services.prefix(256).compactMap { $0["name"]?.stringValue })
    }
}

/// MAC addresses from `connectionmanager/getinfo` (docs/protocols/lg.md section 11).
enum LGNetworkInfo {
    /// The wired and Wi-Fi addresses, in that order (Wi-Fi Direct cannot wake the TV).
    static func macAddresses(from payload: [String: JSONValue]) -> [MACAddress] {
        var result: [MACAddress] = []
        for key in ["wiredInfo", "wifiInfo"] {
            guard let text = payload[key]?["macAddress"]?.stringValue, text.utf8.count <= 32,
                let mac = MACAddress(text), isUsable(mac), !result.contains(mac)
            else { continue }
            result.append(mac)
        }
        return result
    }

    /// All zeros, broadcast and multicast addresses cannot wake anything.
    private static func isUsable(_ mac: MACAddress) -> Bool {
        mac.bytes.contains { $0 != 0 } && mac.bytes[0] & 0x01 == 0
    }
}

/// Text field focus from `registerRemoteKeyboard` updates (docs/protocols/lg.md section 7.5).
enum LGKeyboard {
    /// Nil when the update says nothing about focus.
    static func isFocused(_ payload: [String: JSONValue]) -> Bool? {
        payload["currentWidget"]?["focus"]?.boolValue
    }
}
