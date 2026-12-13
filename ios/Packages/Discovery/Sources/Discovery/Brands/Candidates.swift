import Foundation
import RemoteCore
import Transport

/// One finding about a TV from one strategy, before merging.
struct DeviceCandidate: Hashable, Sendable {
    var tvProtocol: TVProtocol
    var host: String
    var port: Int?
    var name: RankedName?
    var manufacturer: String?
    var model: String?
    var macAddress: MACAddress?
    var hardwareIDs: Set<String> = []
    var room: String?
    var capabilities: Set<Capability>
    /// Nil when this finding says nothing about support; the latest non-nil value wins.
    var support: TVSupport?
    var source: DiscoverySource
}

/// A first guess at what a TV supports, from its protocol and what discovery learned. The live
/// capabilities come from the controller once connected.
enum CapabilityGuess {
    static func samsung(hasTouchPad: Bool?, hasMAC: Bool) -> Set<Capability> {
        var capabilities: Set<Capability> = [
            .dpad, .volume, .mute, .channel, .power, .numberPad, .mediaTransport, .colorKeys, .keyboard, .appList,
            .appLaunch,
        ]
        if hasTouchPad == true {
            capabilities.insert(.touchpad)
        }
        if hasMAC {
            capabilities.insert(.powerOn)
        }
        return capabilities
    }

    static func lg(hasMAC: Bool) -> Set<Capability> {
        var capabilities: Set<Capability> = [
            .dpad, .volume, .absoluteVolume, .mute, .channel, .power, .numberPad, .mediaTransport, .colorKeys,
            .keyboard, .pointer, .appList, .appLaunch, .inputList, .inputSwitch, .channelList,
        ]
        if hasMAC {
            capabilities.insert(.powerOn)
        }
        return capabilities
    }

    static func roku(isTV: Bool) -> Set<Capability> {
        var capabilities: Set<Capability> = [
            .dpad, .mediaTransport, .keyboard, .appList, .appLaunch, .appIcons, .deepLink,
        ]
        if isTV {
            capabilities.formUnion([.volume, .mute, .power, .powerOn, .channel, .inputSwitch])
        }
        return capabilities
    }

    static let androidTV: Set<Capability> = [
        .dpad, .volume, .mute, .power, .mediaTransport, .numberPad, .keyboard, .deepLink, .channel,
    ]
}

/// Builds candidates from what each strategy learned.
enum CandidateFactory {
    static func samsung(_ info: SamsungDeviceInfo, host: String) -> DeviceCandidate {
        var candidate = DeviceCandidate(
            tvProtocol: .samsungTizen,
            host: host,
            name: RankedName(info.name, rank: .deviceAPI) ?? RankedName(info.modelName, rank: .model),
            manufacturer: "Samsung",
            model: info.modelName,
            macAddress: info.wifiMAC,
            capabilities: CapabilityGuess.samsung(hasTouchPad: info.hasTouchPad, hasMAC: info.wifiMAC != nil),
            support: info.needsEncryptedPairing ? .unsupported(.encryptedPairing) : .supported,
            source: .unicastProbe
        )
        if let uuid = info.deviceUUID {
            candidate.hardwareIDs.insert(HardwareID.uuid(uuid))
        }
        return candidate
    }

    static func roku(_ info: RokuDeviceInfo, host: String) -> DeviceCandidate {
        var candidate = DeviceCandidate(
            tvProtocol: .rokuECP,
            host: host,
            name: RankedName(info.displayName, rank: .deviceAPI),
            manufacturer: info.vendorName,
            model: info.modelName,
            macAddress: info.wakeMAC,
            room: info.userDeviceLocation,
            capabilities: CapabilityGuess.roku(isTV: info.isTV),
            support: .supported,
            source: .unicastProbe
        )
        if let serial = info.serialNumber {
            candidate.hardwareIDs.insert(HardwareID.serial(serial))
        }
        if let udn = HardwareID.uuidValue(info.udn) {
            candidate.hardwareIDs.insert(HardwareID.uuid(udn))
        }
        for mac in [info.wifiMAC, info.ethernetMAC].compactMap({ $0 }) {
            candidate.hardwareIDs.insert(HardwareID.mac(mac))
        }
        return candidate
    }

    /// A Roku identified by its HTTP server but without device details (ECP disabled or refused).
    static func roku(host: String, support: TVSupport?) -> DeviceCandidate {
        DeviceCandidate(
            tvProtocol: .rokuECP,
            host: host,
            capabilities: CapabilityGuess.roku(isTV: false),
            support: support,
            source: .unicastProbe
        )
    }

    /// A Roku that answered `ST: roku:ecp`. Whether it is a TV is only known from device-info.
    static func roku(_ advertisement: SSDPAdvertisement) -> DeviceCandidate {
        var candidate = DeviceCandidate(
            tvProtocol: .rokuECP,
            host: advertisement.host,
            macAddress: advertisement.wakeup?.macAddress,
            capabilities: CapabilityGuess.roku(isTV: false),
            source: .ssdp
        )
        if let serial = advertisement.rokuSerial {
            candidate.hardwareIDs.insert(HardwareID.serial(serial))
        }
        if let mac = advertisement.wakeup?.macAddress {
            candidate.hardwareIDs.insert(HardwareID.mac(mac))
        }
        return candidate
    }

    static func lg(_ hello: LGHandshake.Hello, modelName: String?, host: String) -> DeviceCandidate {
        var candidate = DeviceCandidate(
            tvProtocol: .lgWebOS,
            host: host,
            name: RankedName(modelName, rank: .model),
            manufacturer: "LG",
            model: modelName,
            capabilities: CapabilityGuess.lg(hasMAC: false),
            support: .supported,
            source: .unicastProbe
        )
        if let uuid = hello.deviceUUID {
            candidate.hardwareIDs.insert(HardwareID.uuid(uuid))
        }
        return candidate
    }

    /// An LG TV that answered the second-screen search target.
    static func lg(_ advertisement: SSDPAdvertisement) -> DeviceCandidate {
        var candidate = DeviceCandidate(
            tvProtocol: .lgWebOS,
            host: advertisement.host,
            name: RankedName(advertisement.lgDeviceName, rank: .announced),
            manufacturer: "LG",
            capabilities: CapabilityGuess.lg(hasMAC: false),
            source: .ssdp
        )
        if let uuid = advertisement.deviceUUID {
            candidate.hardwareIDs.insert(HardwareID.uuid(uuid))
        }
        return candidate
    }

    static func androidTV(
        host: String,
        name: RankedName?,
        bluetoothMAC: MACAddress?,
        source: DiscoverySource
    ) -> DeviceCandidate {
        var candidate = DeviceCandidate(
            tvProtocol: .androidTVRemote,
            host: host,
            name: name,
            capabilities: CapabilityGuess.androidTV,
            source: source
        )
        if let bluetoothMAC {
            candidate.hardwareIDs.insert(HardwareID.bluetooth(bluetoothMAC))
        }
        return candidate
    }
}
