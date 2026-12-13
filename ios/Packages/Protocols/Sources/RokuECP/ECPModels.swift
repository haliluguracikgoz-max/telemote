import Foundation
import RemoteCore

/// The fields of `GET /query/device-info` the adapter uses (docs/protocols/roku.md section 5.2).
/// The identifiers (serial number, device id, UDN, MAC addresses, names, location) never leave
/// the phone: `description` and the mirror redact them.
public struct RokuDeviceInfo: Hashable, Sendable, Codable {
    public var serialNumber: String?
    public var deviceId: String?
    public var udn: String?
    public var vendorName: String?
    public var modelName: String?
    public var modelNumber: String?
    /// The first non-empty of `user-device-name`, `friendly-device-name`, `default-device-name`,
    /// `friendly-model-name` and `model-name`, else "Roku".
    public var displayName: String
    public var userDeviceLocation: String?
    public var isTV: Bool
    public var softwareVersion: String?
    public var softwareBuild: String?
    public var networkType: String?
    /// Lowercase `aa:bb:cc:dd:ee:ff`.
    public var wifiMAC: String?
    /// Lowercase `aa:bb:cc:dd:ee:ff`.
    public var ethernetMAC: String?
    /// As sent: `PowerOn`, `Ready` (standby with the network up), `PowerOff`; anything other than
    /// `PowerOn` means the TV is not on.
    public var powerMode: String?
    public var isPoweredOn: Bool
    /// `ecp-setting-mode`, lowercased; nil on firmware without the field (Roku OS 14.1.4).
    public var ecpSettingMode: String?
    public var supportsWakeOnWLAN: Bool
    public var supportsFindRemote: Bool
    /// Roku OS 15.0+ streaming players: TV power control over HDMI-CEC is on. Nil when absent.
    public var supportsTVPowerControl: Bool?
    /// Roku OS 15.0+ streaming players: TV volume control over HDMI-CEC is on. Nil when absent.
    public var supportsAudioVolumeControl: Bool?
}

extension RokuDeviceInfo {
    /// The "Control by mobile apps" mode device-info reports (`.unknown` without the field).
    public var controlMode: RokuControlMode {
        RokuControlMode(settingValue: ecpSettingMode)
    }

    /// The MAC address of the interface the device uses now (Wake-on-LAN), else the other one.
    public var activeMACAddress: MACAddress? {
        let candidates = networkType?.lowercased() == "ethernet" ? [ethernetMAC, wifiMAC] : [wifiMAC, ethernetMAC]
        return candidates.compactMap { $0 }.lazy.compactMap { MACAddress($0) }.first
    }

    /// True when `software-version` is at least `major.minor`.
    func isSoftwareVersion(atLeast major: Int, _ minor: Int) -> Bool {
        let parts = (softwareVersion ?? "").split(separator: ".").map { Int($0) ?? 0 }
        guard let first = parts.first else {
            return false
        }
        let second = parts.count > 1 ? parts[1] : 0
        return (first, second) >= (major, minor)
    }
}

extension RokuDeviceInfo: CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public var description: String {
        "RokuDeviceInfo(model: \(modelName ?? "nil"), software: \(softwareVersion ?? "nil"), isTV: \(isTV), "
            + "power: \(powerMode ?? "nil"), mode: \(ecpSettingMode ?? "nil"), identifiers: <redacted>)"
    }

    public var debugDescription: String { description }

    public var customMirror: Mirror {
        Mirror(self, children: ["redacted": description], displayStyle: .struct)
    }
}

/// Roku OS 14.1+ "Control by mobile apps" (docs/protocols/roku.md section 4).
public enum RokuControlMode: String, Hashable, Sendable, CaseIterable {
    /// Not reported by the firmware and not settled by a probe or a refusal yet.
    case unknown
    case enabled
    /// Like Enabled, and also accepts requests from outside the local network.
    case permissive
    /// The default since Roku OS 14.1: only device-info and active-app answer (observed).
    case limited
    /// Every ECP request answers 401.
    case disabled

    /// The mode for an `ecp-setting-mode` value. `default` was never observed and counts as
    /// Enabled; values this version does not know are `.unknown`, so the adapter probes.
    init(settingValue: String?) {
        switch (settingValue ?? "").lowercased() {
        case "enabled", "default":
            self = .enabled
        case "permissive":
            self = .permissive
        case "limited":
            self = .limited
        case "disabled":
            self = .disabled
        default:
            self = .unknown
        }
    }

    /// Keys, text entry, icons and the app list are refused.
    public var refusesControl: Bool {
        self == .limited || self == .disabled
    }
}

/// An entry of `GET /query/apps`: an app (`type` `appl`) or, on Roku TVs, an input (`tvin`).
struct RokuApp: Hashable, Sendable, Codable {
    var id: String
    var name: String
    var type: String?

    /// A Roku TV input (`tvinput.hdmi1`, `tvinput.dtv`...), listed together with the apps.
    var isInput: Bool { type == "tvin" }
}

/// `GET /query/active-app`. The home screen is an app element without an id.
public struct RokuActiveApp: Hashable, Sendable, Codable {
    public var appId: String?
    public var name: String?
    public var type: String?
    public var isHome: Bool
    public var screensaverActive: Bool
}

/// `GET /query/media-player`: what the foreground app is playing.
public struct RokuMediaPlayer: Hashable, Sendable, Codable {
    public enum State: String, Hashable, Sendable, Codable, CaseIterable {
        /// No media player (`none`).
        case inactive = "none"
        case close
        case open
        case startup
        case buffer
        case play
        case pause
        case stop
        case finished
        case error
        /// A state this version does not know.
        case unknown
    }

    public var state: State
    public var error: Bool
    public var appId: String?
    public var positionMs: Int?
    public var durationMs: Int?
    public var isLive: Bool
}

/// A channel of `GET /query/tv-channels` (Roku TVs).
struct RokuTVChannel: Hashable, Sendable, Codable {
    var number: String
    var name: String?
    var userHidden: Bool
}

/// `GET /query/tv-active-channel` (Roku TVs).
struct RokuTVActiveChannel: Hashable, Sendable, Codable {
    var number: String
    var name: String?
    var activeInput: Bool
    var programTitle: String?
}

/// `GET /query/audio-device` (Roku OS 16.1+): the device-wide level and mute.
struct RokuAudioDevice: Hashable, Sendable, Codable {
    var volume: Int?
    var muted: Bool?
}

/// `GET /`: the UPnP root description at the SSDP `LOCATION`.
struct RokuRootDescription: Hashable, Sendable, Codable {
    var isRokuECP: Bool
    var friendlyName: String?
    var manufacturer: String?
    var modelName: String?
    var serialNumber: String?
    var udn: String?
}
