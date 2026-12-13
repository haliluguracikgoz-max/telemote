import Foundation

/// A TV the user saved (or the virtual Demo TV). Secrets never live here: they are in the
/// `CredentialStore`. Names come from the TV itself (data, not localized text).
public struct TVDevice: Identifiable, Hashable, Codable, Sendable {
    public var id: DeviceID
    public var tvProtocol: TVProtocol
    /// Manufacturer as reported by the TV (for example "Sony" for a Google TV set), plain text.
    public var manufacturer: String?
    public var model: String?
    /// Friendly name reported by the TV.
    public var name: String
    /// The user's own name for this TV, if they renamed it.
    public var customName: String?
    /// IPv4 or IPv6 literal (preferred) or host name.
    public var host: String
    /// A non-default control port, when discovery found one.
    public var port: Int?
    public var macAddress: MACAddress?
    public var room: String?
    /// Capabilities seen at the last successful connection (the live ones come from the controller).
    public var capabilities: Set<Capability>
    /// Keys the TV reported at the last successful connection (the live set is
    /// `ControllerState.supportedKeys`).
    public var supportedKeys: Set<RemoteKey>
    public var lastSeen: Date?
    /// Hardware identifiers (UPnP UUID, serial) used only to de-duplicate discovery results.
    public var hardwareIDs: Set<String>

    public init(
        id: DeviceID = .random(),
        tvProtocol: TVProtocol,
        manufacturer: String? = nil,
        model: String? = nil,
        name: String,
        customName: String? = nil,
        host: String,
        port: Int? = nil,
        macAddress: MACAddress? = nil,
        room: String? = nil,
        capabilities: Set<Capability> = [],
        supportedKeys: Set<RemoteKey> = [],
        lastSeen: Date? = nil,
        hardwareIDs: Set<String> = []
    ) {
        self.id = id
        self.tvProtocol = tvProtocol
        self.manufacturer = manufacturer
        self.model = model
        self.name = name
        self.customName = customName
        self.host = host
        self.port = port
        self.macAddress = macAddress
        self.room = room
        self.capabilities = capabilities
        self.supportedKeys = supportedKeys
        self.lastSeen = lastSeen
        self.hardwareIDs = hardwareIDs
    }

    /// The name to show: the user's own name, else the TV's.
    public var displayName: String { customName ?? name }
}

extension TVDevice {
    /// Decodes like the synthesized conformance, except `supportedKeys`: when it is missing (a TV
    /// saved before the field existed) or damaged it decodes as no keys, and keys this version
    /// does not know are dropped, so the saved TV is never lost over them.
    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        id = try container.decode(DeviceID.self, forKey: .id)
        tvProtocol = try container.decode(TVProtocol.self, forKey: .tvProtocol)
        manufacturer = try container.decodeIfPresent(String.self, forKey: .manufacturer)
        model = try container.decodeIfPresent(String.self, forKey: .model)
        name = try container.decode(String.self, forKey: .name)
        customName = try container.decodeIfPresent(String.self, forKey: .customName)
        host = try container.decode(String.self, forKey: .host)
        port = try container.decodeIfPresent(Int.self, forKey: .port)
        macAddress = try container.decodeIfPresent(MACAddress.self, forKey: .macAddress)
        room = try container.decodeIfPresent(String.self, forKey: .room)
        capabilities = try container.decode(Set<Capability>.self, forKey: .capabilities)
        let keys = (try? container.decodeIfPresent([StoredKey].self, forKey: .supportedKeys)) ?? []
        supportedKeys = Set(keys.compactMap(\.key))
        lastSeen = try container.decodeIfPresent(Date.self, forKey: .lastSeen)
        hardwareIDs = try container.decode(Set<String>.self, forKey: .hardwareIDs)
    }
}

/// A saved key: nil instead of an error when this version does not know it.
private struct StoredKey: Decodable {
    let key: RemoteKey?

    init(from decoder: any Decoder) {
        key = try? RemoteKey(from: decoder)
    }
}

/// A feature a connected TV supports. The UI shows a control only when the active TV reports the
/// capability it needs: never a disabled or broken control (capability-driven UI).
public enum Capability: String, Codable, Sendable, CaseIterable {
    case dpad
    /// Relative volume up and down.
    case volume
    /// Setting a volume level from 0 to 100.
    case absoluteVolume
    case mute
    case channel
    /// Power off (or toggle, where the TV supports it).
    case power
    /// Power on through Wake-on-LAN or a protocol command.
    case powerOn
    case numberPad
    case mediaTransport
    case colorKeys
    /// Text input into the TV's focused field.
    case keyboard
    /// Swipe gestures mapped to the d-pad.
    case touchpad
    /// A relative pointer (LG Magic Remote style).
    case pointer
    case voiceSearch
    case appList
    case appLaunch
    case appIcons
    case deepLink
    case channelList
    case inputList
    case inputSwitch
    case screenOff
    case casting
    case mirroring
    case gamepad
}

/// An app installed on the TV.
public struct TVApp: Identifiable, Hashable, Codable, Sendable {
    public var id: String
    public var name: String
    public var iconURL: URL?

    public init(id: String, name: String, iconURL: URL? = nil) {
        self.id = id
        self.name = name
        self.iconURL = iconURL
    }
}

/// A TV input (HDMI, tuner...). The user may rename inputs in the app ("PlayStation").
public struct TVInput: Identifiable, Hashable, Codable, Sendable {
    public var id: String
    public var name: String

    public init(id: String, name: String) {
        self.id = id
        self.name = name
    }
}

/// A broadcast channel.
public struct TVChannel: Identifiable, Hashable, Codable, Sendable {
    public var id: String
    public var number: String?
    public var name: String?

    public init(id: String, number: String? = nil, name: String? = nil) {
        self.id = id
        self.number = number
        self.name = name
    }
}
