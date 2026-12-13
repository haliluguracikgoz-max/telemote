import Foundation
import RemoteCore

/// What a Samsung TV reports at `GET /api/v2/` on port 8001 (or 8002 over TLS), per
/// docs/protocols/samsung.md §3. Flags are the strings "true"/"false"; a missing key means unknown.
/// The SSID, IP and other personal fields are never read.
struct SamsungDeviceInfo: Hashable, Sendable {
    var name: String?
    /// Retail model, for example `QE55Q80TATXXU`.
    var modelName: String?
    /// Internal model code, for example `20_NIKEM_UHD`: its first two digits are the model year.
    var modelCode: String?
    var modelYear: Int?
    /// Lower-cased UUID from `device.id`, `duid` or `udn`.
    var deviceUUID: String?
    var wifiMAC: MACAddress?
    var supportsTokenAuth: Bool
    var powerState: String?
    var isFrameTV: Bool?
    /// `remote_touchPad` from `isSupport` (a JSON document inside a string); nil when absent.
    var hasTouchPad: Bool?

    init?(json data: Data) {
        guard let root = JSONValue.decode(data), root.isObject else { return nil }
        let device = root["device"] ?? .null
        guard (device["type"] ?? root["type"])?.stringValue == "Samsung SmartTV" else { return nil }
        name = DisplayText.clean(device["name"]?.stringValue ?? root["name"]?.stringValue)
        modelName = DisplayText.clean(device["modelName"]?.stringValue, maximumLength: 40)
        modelCode = DisplayText.clean(device["model"]?.stringValue, maximumLength: 40)
        modelYear = Self.year(fromModelCode: modelCode)
        deviceUUID =
            [device["id"], device["duid"], device["udn"], root["id"]]
            .lazy.compactMap { HardwareID.uuidValue($0?.stringValue) }.first
        let wifiMACText = device["wifiMac"]?.stringValue
        wifiMAC = wifiMACText.flatMap { MACAddress($0) }
        supportsTokenAuth = device["TokenAuthSupport"]?.flag ?? false
        powerState = DisplayText.clean(device["PowerState"]?.stringValue, maximumLength: 20)
        isFrameTV = device["FrameTVSupport"]?.flag
        let isSupportText = root["isSupport"]?.stringValue
        let isSupport = isSupportText.flatMap { JSONValue.decode($0) }
        hasTouchPad = isSupport?["remote_touchPad"]?.flag
    }

    /// 2014-2015 sets and other H and J series models only pair through encrypted PIN pairing,
    /// which Telemote does not support (spec §6.1).
    var needsEncryptedPairing: Bool {
        if let modelYear, modelYear < 2016 {
            return true
        }
        guard let modelName, modelName.count >= 5 else { return false }
        let fifth = modelName[modelName.index(modelName.startIndex, offsetBy: 4)]
        return fifth == "H" || fifth == "J"
    }

    /// `15_HAWKM_UHD_2D` is a 2015 model.
    static func year(fromModelCode code: String?) -> Int? {
        guard let code else { return nil }
        let prefix = Array(code.prefix(3))
        guard prefix.count == 3, prefix[2] == "_", let year = Int(String(prefix[0...1])), year >= 10 else {
            return nil
        }
        return 2000 + year
    }
}
