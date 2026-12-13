import Foundation
import RemoteCore

/// Parsers for ECP answers (docs/protocols/roku.md sections 5 and 9.3). Each one takes the raw
/// body, applies the XML rules of `ECPXML`, checks the root element and returns the fields the
/// adapter uses; anything malformed throws `TVError.protocolViolation`. The outputs match the
/// `expect` blocks of `shared/protocol-fixtures/roku/manifest.json` field for field.
enum ECPParser {
    /// Where the display name comes from, in this order.
    private static let nameSources = [
        "user-device-name", "friendly-device-name", "default-device-name", "friendly-model-name", "model-name",
    ]

    static func deviceInfo(_ data: Data) throws -> RokuDeviceInfo {
        let root = try document(data, root: "device-info")
        func text(_ name: String) -> String? {
            ECPText.nonEmpty(root.childText(name))
        }
        let powerMode = text("power-mode")
        return RokuDeviceInfo(
            serialNumber: text("serial-number"),
            deviceId: text("device-id"),
            udn: text("udn"),
            vendorName: text("vendor-name"),
            modelName: text("model-name"),
            modelNumber: text("model-number"),
            displayName: nameSources.lazy.compactMap { text($0) }.first ?? "Roku",
            userDeviceLocation: text("user-device-location"),
            isTV: ECPValue.bool(text("is-tv")) ?? false,
            softwareVersion: text("software-version"),
            softwareBuild: text("software-build"),
            networkType: text("network-type"),
            wifiMAC: ECPValue.mac(text("wifi-mac")),
            ethernetMAC: ECPValue.mac(text("ethernet-mac")),
            powerMode: powerMode,
            isPoweredOn: powerMode == "PowerOn",
            ecpSettingMode: text("ecp-setting-mode")?.lowercased(),
            supportsWakeOnWLAN: ECPValue.bool(text("supports-wake-on-wlan")) ?? false,
            supportsFindRemote: ECPValue.bool(text("supports-find-remote")) ?? false,
            supportsTVPowerControl: ECPValue.bool(text("supports-tv-power-control")),
            supportsAudioVolumeControl: ECPValue.bool(text("supports-audio-volume-control"))
        )
    }

    /// `<app id type>name</app>` entries; entries without an id are dropped and a repeated id
    /// keeps its first entry.
    static func apps(_ data: Data) throws -> [RokuApp] {
        let root = try document(data, root: "apps")
        var seen: Set<String> = []
        var apps: [RokuApp] = []
        for element in root.children where element.name == "app" {
            let fields = appFields(element)
            guard let id = fields.id, !seen.contains(id) else {
                continue
            }
            seen.insert(id)
            apps.append(RokuApp(id: id, name: fields.name, type: fields.type))
        }
        return apps
    }

    static func activeApp(_ data: Data) throws -> RokuActiveApp {
        let root = try document(data, root: "active-app")
        let app = root.child("app").map(appFields)
        return RokuActiveApp(
            appId: app?.id,
            name: ECPText.nonEmpty(app?.name),
            type: app?.type,
            isHome: app?.id == nil,
            screensaverActive: root.child("screensaver") != nil
        )
    }

    static func mediaPlayer(_ data: Data) throws -> RokuMediaPlayer {
        let root = try document(data, root: "player")
        let state = root.attribute("state").flatMap { RokuMediaPlayer.State(rawValue: $0.lowercased()) }
        return RokuMediaPlayer(
            state: state ?? .unknown,
            error: ECPValue.bool(root.attributes["error"]) ?? false,
            appId: ECPText.nonEmpty(root.child("plugin")?.attribute("id")),
            positionMs: ECPValue.milliseconds(root.childText("position")),
            durationMs: ECPValue.milliseconds(root.childText("duration")),
            isLive: ECPValue.bool(root.childText("is_live")) ?? false
        )
    }

    /// Channels without a number are dropped.
    static func tvChannels(_ data: Data) throws -> [RokuTVChannel] {
        let root = try document(data, root: "tv-channels")
        var channels: [RokuTVChannel] = []
        for element in root.children where element.name == "channel" {
            guard let number = ECPText.nonEmpty(element.childText("number")) else {
                continue
            }
            channels.append(
                RokuTVChannel(
                    number: number,
                    name: ECPText.nonEmpty(element.childText("name")),
                    userHidden: ECPValue.bool(element.childText("user-hidden")) ?? false
                )
            )
        }
        return channels
    }

    /// Nil when there is no channel with a number.
    static func tvActiveChannel(_ data: Data) throws -> RokuTVActiveChannel? {
        let root = try document(data, root: "tv-channel")
        guard let channel = root.child("channel"), let number = ECPText.nonEmpty(channel.childText("number")) else {
            return nil
        }
        return RokuTVActiveChannel(
            number: number,
            name: ECPText.nonEmpty(channel.childText("name")),
            activeInput: ECPValue.bool(channel.childText("active-input")) ?? false,
            programTitle: ECPText.nonEmpty(channel.childText("program-title"))
        )
    }

    /// The `global` level and mute; a level outside 0...100 is nil.
    static func audioDevice(_ data: Data) throws -> RokuAudioDevice {
        let root = try document(data, root: "audio-device")
        let global = root.child("global")
        let volume = ECPValue.integer(global?.childText("volume"))
        return RokuAudioDevice(
            volume: volume.flatMap { (0...100).contains($0) ? $0 : nil },
            muted: ECPValue.bool(global?.childText("muted"))
        )
    }

    static func rootDescription(_ data: Data) throws -> RokuRootDescription {
        let root = try document(data, root: "root")
        guard let device = root.child("device") else {
            throw TVError.protocolViolation("No device in the root description")
        }
        func text(_ name: String) -> String? {
            ECPText.nonEmpty(device.childText(name))
        }
        return RokuRootDescription(
            isRokuECP: text("deviceType") == "urn:roku-com:device:player:1-0",
            friendlyName: text("friendlyName"),
            manufacturer: text("manufacturer"),
            modelName: text("modelName"),
            serialNumber: text("serialNumber"),
            udn: text("UDN")
        )
    }

    private static func document(_ data: Data, root name: String) throws -> ECPXMLElement {
        let root = try ECPXML.parse(data)
        guard root.name == name else {
            throw TVError.protocolViolation("Unexpected XML root element")
        }
        return root
    }

    /// An `<app>` element's id and type (trimmed, nil when empty) and name (trimmed text).
    private static func appFields(_ element: ECPXMLElement) -> AppFields {
        AppFields(
            id: ECPText.nonEmpty(element.attribute("id")),
            name: ECPText.trimmed(element.text),
            type: ECPText.nonEmpty(element.attribute("type"))
        )
    }

    private struct AppFields {
        var id: String?
        var name: String
        var type: String?
    }
}

/// Value rules shared by the parsers, as in the reference client.
enum ECPValue {
    /// `true` or `false` in any case; anything else, empty or missing is nil.
    static func bool(_ text: String?) -> Bool? {
        guard let text else {
            return nil
        }
        switch ECPText.trimmed(text).lowercased() {
        case "true":
            return true
        case "false":
            return false
        default:
            return nil
        }
    }

    /// An optionally negative decimal integer of 1 to 15 ASCII digits.
    static func integer(_ text: String?) -> Int? {
        guard let text else {
            return nil
        }
        let value = ECPText.trimmed(text)
        let scalars = value.unicodeScalars
        let digits = scalars.first == "-" ? scalars.dropFirst() : scalars[...]
        guard (1...15).contains(digits.count), digits.allSatisfy(ECPText.isASCIIDigit) else {
            return nil
        }
        return Int(value)
    }

    /// `"6916 ms"` or `"6916"`: 1 to 15 ASCII digits, optionally followed by `ms` in any case.
    static func milliseconds(_ text: String?) -> Int? {
        guard let text else {
            return nil
        }
        let scalars = Array(ECPText.trimmed(text).unicodeScalars)
        let digitCount = scalars.prefix(while: ECPText.isASCIIDigit).count
        guard (1...15).contains(digitCount) else {
            return nil
        }
        let unit = ECPText.string(scalars[digitCount...].drop(while: ECPText.isWhitespace))
        guard unit.isEmpty || unit.lowercased() == "ms" else {
            return nil
        }
        return Int(ECPText.string(scalars[..<digitCount]))
    }

    /// Six two-digit hexadecimal groups with one kind of separator (`:` or `-`), normalized to
    /// lowercase `aa:bb:cc:dd:ee:ff`.
    static func mac(_ text: String?) -> String? {
        guard let text else {
            return nil
        }
        let scalars = Array(ECPText.trimmed(text).unicodeScalars)
        guard scalars.count == 17, scalars[2] == ":" || scalars[2] == "-" else {
            return nil
        }
        let separator = scalars[2]
        let isWellFormed = scalars.indices.allSatisfy { offset in
            offset % 3 == 2 ? scalars[offset] == separator : ECPText.isASCIIHexDigit(scalars[offset])
        }
        guard isWellFormed else {
            return nil
        }
        let normalized = scalars.map { $0 == "-" ? ":" : $0 }
        return ECPText.string(normalized[...]).lowercased()
    }
}
