import Foundation
import ProtocolSupport
import RemoteCore
import Transport

/// Where the main socket is: the scheme and port the TV answered on.
struct LGEndpoint: Hashable, Sendable {
    var usesTLS: Bool
    var port: Int
}

/// One connection to the TV: the main socket and what the controller learned on it.
struct LGLink: Sendable {
    /// Waiter keys of the handshake. Request ids are numbers, so they never collide with these.
    static let helloID = "hello"
    static let registerID = "register_0"
    /// The final frame of registration (`registered` or an error), after a PROMPT acknowledgement.
    static let registerResultKey = "register_0/result"

    let id: Int
    let connection: any WebSocketConnection
    let endpoint: LGEndpoint
    let replies: PendingReplies<String, SSAPInbound>
    var receiveTask: Task<Void, Never>?
    var keepAlive: KeepAliveSupervisor?
    /// What the store holds for this TV, kept current as the controller saves.
    var credentials = DeviceCredentials()
    var hello = LGHelloInfo(payload: [:])
    var services: Set<String> = []
    /// Subscription ids and what each follows.
    var subscriptions: [String: LGSubscription] = [:]
    var observesKeyboard = false
    var pointer: (any WebSocketConnection)?
    var pointerTask: Task<Void, Never>?
    /// Counts pointer sockets, so the end of a closed one never clears its replacement.
    var pointerGeneration = 0
    /// A pointer socket opened on this connection: buttons and the pointer work, and the socket is
    /// reopened on demand after a close.
    var pointerAvailable = false
    /// The TV refused the pointer socket (a permission the manifest lacks): not asked again.
    var pointerRefused = false
    var pointerRemainder = LGPointerRemainder()
    var powerState: LGPowerState?
    var volume: LGVolumeStatus?
    var foregroundAppID: String?
    var isTextInputFocused = false
    var apps: [TVApp]?
    var inputs: [TVInput]?
    /// Wake-on-LAN addresses: the stored ones, then what `getinfo` reports.
    var macAddresses: [MACAddress] = []
    /// The model name from `getSystemInfo`, for the device record.
    var model: String?
    /// The screen was turned off through this connection (webOS 4.x reports no power state).
    var screenTurnedOff = false
    /// webOS 4.x: the screen service is `com.webos.service.tv.power`.
    var usesLegacyScreenService = false

    init(id: Int, connection: any WebSocketConnection, endpoint: LGEndpoint, clock: any Clock<Duration>) {
        self.id = id
        self.connection = connection
        self.endpoint = endpoint
        replies = PendingReplies(clock: clock)
    }
}

extension LGLink {
    /// How `key` reaches this TV; nil when it cannot.
    func route(for key: RemoteKey) -> LGKeyRoute? {
        LGKeyMap.route(for: key, pointer: pointerAvailable, services: services, releaseMajor: hello.releaseMajor)
    }
}

/// Capabilities and keys from what the TV answered (capability-driven UI: nothing is reported
/// that the TV did not confirm).
enum LGCapabilities {
    static func capabilities(of link: LGLink, device: TVDevice) -> Set<Capability> {
        var result: Set<Capability> = [.volume, .mute, .power, .keyboard]
        result.formUnion(keyCapabilities(of: link))
        result.formUnion(contentCapabilities(of: link))
        if link.volume?.acceptsLevel == true {
            result.insert(.absoluteVolume)
        }
        if (link.hello.releaseMajor ?? 0) >= 4 {
            result.insert(.screenOff)
        }
        // The session manager wakes a sleeping TV with `device.macAddress` only.
        if device.macAddress != nil {
            result.insert(.powerOn)
        }
        return result
    }

    /// Keys the TV accepts. None is holdable: SSAP has no press-and-hold.
    static func keys(of link: LGLink, capabilities: Set<Capability>) -> Set<RemoteKey> {
        var keys: Set<RemoteKey> = []
        for key in RemoteKey.allCases where link.route(for: key) != nil {
            keys.insert(key)
        }
        if !capabilities.contains(.powerOn) {
            keys.remove(.powerOn)
        }
        return keys
    }

    private static func keyCapabilities(of link: LGLink) -> Set<Capability> {
        if link.pointerAvailable {
            return [.dpad, .numberPad, .mediaTransport, .colorKeys, .channel, .pointer, .touchpad]
        }
        var result: Set<Capability> = []
        if link.services.contains("tv") {
            result.insert(.channel)
        }
        if link.services.contains("media.controls") {
            result.insert(.mediaTransport)
        }
        return result
    }

    private static func contentCapabilities(of link: LGLink) -> Set<Capability> {
        var result: Set<Capability> = []
        if let apps = link.apps {
            result.formUnion([.appList, .appLaunch, .deepLink])
            if apps.contains(where: { $0.iconURL != nil }) {
                result.insert(.appIcons)
            }
        }
        if link.inputs != nil {
            result.formUnion([.inputList, .inputSwitch])
        }
        // getChannelList closes the socket on a TV without tuned channels: only in Live TV.
        if link.foregroundAppID == LGForegroundApp.liveTV, link.services.contains("tv") {
            result.insert(.channelList)
        }
        return result
    }
}
