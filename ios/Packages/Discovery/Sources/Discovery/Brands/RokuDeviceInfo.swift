import Foundation
import RemoteCore

/// What a Roku device reports at `GET /query/device-info` on port 8060 (docs/protocols/roku.md).
/// Text is trimmed and empty means missing, the first of a repeated element wins, unknown elements
/// are ignored and booleans are `true`/`false` in any case.
struct RokuDeviceInfo: Hashable, Sendable {
    var serialNumber: String?
    var deviceID: String?
    var udn: String?
    var vendorName: String?
    var modelName: String?
    var modelNumber: String?
    /// The first non-empty of user-device-name, friendly-device-name, default-device-name,
    /// friendly-model-name and model-name, else "Roku".
    var displayName: String
    /// The room the user set on the device.
    var userDeviceLocation: String?
    var isTV: Bool
    var softwareVersion: String?
    var networkType: String?
    var wifiMAC: MACAddress?
    var ethernetMAC: MACAddress?
    var powerMode: String?
    /// `enabled`, `limited`, `permissive` or `default`, lower-cased.
    var ecpSettingMode: String?
    var supportsWakeOnWLAN: Bool
    var supportsTVPowerControl: Bool?

    private static let nameElements = [
        "user-device-name", "friendly-device-name", "default-device-name", "friendly-model-name", "model-name",
    ]

    init?(xml data: Data) {
        guard let root = try? XMLTree.parse(data), root.name == "device-info" else { return nil }
        serialNumber = DisplayText.clean(root.value("serial-number"), maximumLength: 64)
        deviceID = DisplayText.clean(root.value("device-id"), maximumLength: 64)
        udn = DisplayText.clean(root.value("udn"), maximumLength: 64)
        vendorName = DisplayText.clean(root.value("vendor-name"))
        modelName = DisplayText.clean(root.value("model-name"))
        modelNumber = DisplayText.clean(root.value("model-number"), maximumLength: 64)
        displayName = Self.nameElements.lazy.compactMap { DisplayText.clean(root.value($0)) }.first ?? "Roku"
        userDeviceLocation = DisplayText.clean(root.value("user-device-location"))
        isTV = Self.flag(root.value("is-tv")) ?? false
        softwareVersion = DisplayText.clean(root.value("software-version"), maximumLength: 64)
        networkType = DisplayText.clean(root.value("network-type"), maximumLength: 64)
        wifiMAC = root.value("wifi-mac").flatMap { MACAddress($0) }
        ethernetMAC = root.value("ethernet-mac").flatMap { MACAddress($0) }
        powerMode = DisplayText.clean(root.value("power-mode"), maximumLength: 64)
        ecpSettingMode = DisplayText.clean(root.value("ecp-setting-mode"), maximumLength: 64)?.lowercased()
        supportsWakeOnWLAN = Self.flag(root.value("supports-wake-on-wlan")) ?? false
        supportsTVPowerControl = Self.flag(root.value("supports-tv-power-control"))
    }

    var isPoweredOn: Bool {
        powerMode == "PowerOn"
    }

    /// The MAC address to wake the device with: Ethernet when it is wired, else Wi-Fi.
    var wakeMAC: MACAddress? {
        networkType?.lowercased() == "ethernet" ? ethernetMAC ?? wifiMAC : wifiMAC ?? ethernetMAC
    }

    static func flag(_ text: String?) -> Bool? {
        switch text?.lowercased() {
        case "true":
            return true
        case "false":
            return false
        default:
            return nil
        }
    }
}
