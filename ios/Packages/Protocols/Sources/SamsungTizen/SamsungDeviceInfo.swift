import Foundation
import ProtocolSupport
import RemoteCore

/// The answer of `GET http://<ip>:8001/api/v2/` (docs/protocols/samsung.md §3), decoded by the
/// rules in `shared/protocol-fixtures/samsung/README.md`. Every flag is a string on the wire; a
/// missing flag means "unknown", never "false".
///
/// Privacy: `name`, `deviceID` and `wakeOnLANAddress` identify the TV or the home network. They stay
/// on the device and never reach analytics, diagnostics or logs.
public struct SamsungDeviceInfo: Hashable, Sendable {
    public enum PowerState: String, Hashable, Sendable {
        case on
        case standby
    }

    /// Why a Samsung TV cannot be driven by this adapter.
    public enum UnsupportedReason: String, Hashable, Sendable {
        /// 2014-2015 H/J series: encrypted PIN pairing on port 8000 (spec §6.1).
        case encryptedPairing = "encrypted-pairing"
    }

    /// The largest info body accepted. Real bodies are about 2 KB.
    public static let maximumBodyBytes = 256 * 1_024

    /// Model year from the `NN_` prefix of `device.model`, for example 2020.
    public var modelYear: Int?
    /// Retail model code (`device.modelName`), data from the TV.
    public var modelName: String?
    /// The TV's own name (`device.name`), data from the TV, not localized text.
    public var name: String?
    /// `device.id` (`uuid:...`).
    public var deviceID: String?
    /// `device.TokenAuthSupport` is "true": the token flow on port 8002 exists.
    public var supportsTokenAuth: Bool
    /// nil when the TV does not report it (2016 and 2017 sets).
    public var powerState: PowerState?
    /// `device.FrameTVSupport`; nil when absent.
    public var isFrameTV: Bool?
    /// `isSupport.remote_touchPad`; nil when unknown.
    public var supportsTouchPad: Bool?
    /// `device.wifiMac`, used for Wake-on-LAN.
    public var wakeOnLANAddress: MACAddress?
    /// The `isSupport` object (JSON encoded inside a string), when it decodes.
    public var isSupport: [String: JSONValue]?
    public var unsupportedReason: UnsupportedReason?

    public init(
        modelYear: Int? = nil,
        modelName: String? = nil,
        name: String? = nil,
        deviceID: String? = nil,
        supportsTokenAuth: Bool = false,
        powerState: PowerState? = nil,
        isFrameTV: Bool? = nil,
        supportsTouchPad: Bool? = nil,
        wakeOnLANAddress: MACAddress? = nil,
        isSupport: [String: JSONValue]? = nil,
        unsupportedReason: UnsupportedReason? = nil
    ) {
        self.modelYear = modelYear
        self.modelName = modelName
        self.name = name
        self.deviceID = deviceID
        self.supportsTokenAuth = supportsTokenAuth
        self.powerState = powerState
        self.isFrameTV = isFrameTV
        self.supportsTouchPad = supportsTouchPad
        self.wakeOnLANAddress = wakeOnLANAddress
        self.isSupport = isSupport
        self.unsupportedReason = unsupportedReason
    }

    /// False for sets that need a pairing flow this adapter does not implement.
    public var isSupported: Bool { unsupportedReason == nil }
}

extension SamsungDeviceInfo {
    /// Decodes an info body. Throws `TVError.protocolViolation` when it is not JSON, too large, or
    /// not from a Samsung TV.
    public static func parse(_ body: Data) throws(TVError) -> SamsungDeviceInfo {
        let limits = JSONLimits(maximumBytes: maximumBodyBytes, maximumDepth: 16)
        let root = try JSONValue.parse(body, limits: limits)
        guard case .object(let members) = root, case .object(let device)? = members["device"] else {
            throw .protocolViolation("Not a Samsung TV")
        }
        let smartTV = "Samsung SmartTV"
        guard members["type"]?.stringValue == smartTV || device["type"]?.stringValue == smartTV else {
            throw .protocolViolation("Not a Samsung TV")
        }
        let modelName = device["modelName"]?.stringValue
        var isSupport: [String: JSONValue]?
        if let text = members["isSupport"]?.stringValue,
            let inner = try? JSONValue.parse(text, limits: limits),
            case .object(let object) = inner
        {
            isSupport = object
        }
        let power = device["PowerState"]?.stringValue?.lowercased()
        return SamsungDeviceInfo(
            modelYear: modelYear(fromModel: device["model"]?.stringValue),
            modelName: modelName,
            name: device["name"]?.stringValue,
            deviceID: device["id"]?.stringValue,
            supportsTokenAuth: flag(device["TokenAuthSupport"]) == true,
            powerState: power.flatMap(PowerState.init(rawValue:)),
            isFrameTV: flag(device["FrameTVSupport"]),
            supportsTouchPad: isSupport.flatMap { flag($0["remote_touchPad"]) },
            wakeOnLANAddress: device["wifiMac"]?.stringValue.flatMap(SamsungWakeOnLAN.parseMAC),
            isSupport: isSupport,
            unsupportedReason: needsEncryptedPairing(modelName) ? .encryptedPairing : nil
        )
    }

    /// A string flag: "true" (any case) is true, any other string false, anything else unknown.
    static func flag(_ value: JSONValue?) -> Bool? {
        guard let text = value?.stringValue else { return nil }
        return text.lowercased() == "true"
    }

    /// `16_JAZZL_UHD_BASIC` is 2016: the two ASCII digits before the first underscore.
    static func modelYear(fromModel model: String?) -> Int? {
        guard let model else { return nil }
        let bytes = Array(model.utf8.prefix(3))
        guard bytes.count == 3, bytes[2] == UInt8(ascii: "_"), let tens = digit(bytes[0]), let ones = digit(bytes[1])
        else { return nil }
        return 2_000 + tens * 10 + ones
    }

    /// 2014-2015 sets have `H` or `J` as the fifth character of the model code (`UE48JU6400`).
    static func needsEncryptedPairing(_ modelName: String?) -> Bool {
        guard let modelName else { return false }
        let units = Array(modelName.utf16.prefix(5))
        guard units.count == 5 else { return false }
        return units[4] == UInt16(UInt8(ascii: "H")) || units[4] == UInt16(UInt8(ascii: "J"))
    }

    private static func digit(_ byte: UInt8) -> Int? {
        (UInt8(ascii: "0")...UInt8(ascii: "9")).contains(byte) ? Int(byte - UInt8(ascii: "0")) : nil
    }
}

// Text and identifiers for `TVDevice`, by the rules discovery applies to the same answer.
extension SamsungDeviceInfo {
    /// Text from the TV, safe to show: control characters become spaces, bidi controls are dropped
    /// (they could disguise a name), the ends are trimmed and the length is capped. Nil when
    /// nothing is left.
    static func displayText(_ text: String?, maximumLength: Int) -> String? {
        guard let text else { return nil }
        var scalars = String.UnicodeScalarView()
        for scalar in text.unicodeScalars.prefix(maximumLength * 4) where !isBidiControl(scalar) {
            scalars.append(scalar.properties.generalCategory == .control ? " " : scalar)
        }
        let trimmed = String(scalars).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        return String(trimmed.prefix(maximumLength))
    }

    /// The lower-cased UUID of `uuid:<uuid>` or a bare UUID (`device.id`), as discovery records it
    /// in `TVDevice.hardwareIDs` (with the `uuid:` prefix); nil for anything else.
    static func uuid(_ text: String?) -> String? {
        guard let text else { return nil }
        var body = Substring(text.trimmingCharacters(in: .whitespaces))
        if body.lowercased().hasPrefix("uuid:") {
            body = body.dropFirst(5)
        }
        guard (8...64).contains(body.count), body.allSatisfy({ $0.isASCII && ($0.isHexDigit || $0 == "-") }) else {
            return nil
        }
        return body.lowercased()
    }

    private static func isBidiControl(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x061C, 0x200E, 0x200F, 0x202A...0x202E, 0x2066...0x2069:
            true
        default:
            false
        }
    }
}
