import Foundation
import RemoteCore

/// What a Samsung TV tells everyone on the network about its multiscreen service, every 2 s while it is
/// on (samsung.md §2). It goes on when no device can reach the TV any more (#28).
struct SamsungAnnouncement: Hashable, Sendable {
    static let multicastAddress = "224.0.0.7"
    static let port: UInt16 = 8001
    /// Samsung's own clients read no more.
    static let maximumDatagramBytes = 2_000

    /// The sender's address.
    let host: String
    /// The UUID in the TV's device info as well, lower-cased.
    let uuid: String
    /// The TV says that its service ends.
    let isGoodbye: Bool

    /// Nil for anything else, such as the search of another app, for a sender outside the network of
    /// `interface`, and for a message that points at another device than its sender.
    init?(_ datagram: ReceivedDatagram, on interface: NetworkInterface) {
        let limit = Self.maximumDatagramBytes
        guard SubnetPlanner.isOnSubnet(IPv4Host(datagram.host), of: [interface]),
            let message = JSONValue.decode(datagram.payload, maximumBytes: limit, maximumDepth: 8),
            let uuid = HardwareID.uuidValue(message["sid"]?.stringValue)
        else { return nil }
        switch message["type"]?.stringValue {
        case "alive", "up":
            isGoodbye = false
        case "down":
            isGoodbye = true
        default:
            return nil
        }
        if let location = message["data"]?["v2"]?["uri"]?.stringValue {
            guard LocalHTTPLocation(location, sender: datagram.host) != nil else { return nil }
        } else if !isGoodbye {
            return nil
        }
        host = datagram.host
        self.uuid = uuid
    }

    /// Receives the announcements on the network of `interface`.
    static func channel(on interface: NetworkInterface) throws -> any DatagramChannel {
        try POSIXDatagramChannel(group: multicastAddress, port: port, interfaceAddress: interface.address)
    }
}

extension TVDevice {
    /// Whether the TV that announces itself as `uuid` at `host` is this saved one. A TV that was saved
    /// without a UUID is known by its address.
    func isAnnounced(as uuid: String, at host: String) -> Bool {
        guard tvProtocol == .samsungTizen else { return false }
        let hasUUID = hardwareIDs.contains { HardwareID.isUUID($0) }
        return hasUUID ? hardwareIDs.contains(HardwareID.uuid(uuid)) : self.host == host
    }
}
