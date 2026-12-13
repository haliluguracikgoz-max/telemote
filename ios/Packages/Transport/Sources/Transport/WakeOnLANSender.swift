import Foundation
import RemoteCore

/// A datagram sender that can also reach every host of a local subnet with a directed broadcast
/// (for example 192.168.1.255). Only Wake-on-LAN uses it, and only when the app holds the
/// multicast networking entitlement.
public protocol DirectedBroadcastSending: DatagramSending {
    /// The directed broadcast address of the local subnet that contains `host`, or nil when
    /// broadcasting is not allowed or no local interface is on that subnet.
    func directedBroadcastAddress(for host: String) -> String?
    /// Sends one datagram to a directed broadcast address.
    func sendBroadcast(_ payload: Data, to address: String, port: UInt16) async throws
}

/// Wakes a TV with Wake-on-LAN magic packets.
public struct WakeOnLANSender: Sendable {
    public let datagrams: any DatagramSending
    /// How many times each packet goes out (Wi-Fi drops single datagrams).
    public let rounds: Int
    /// The pause between rounds (homebridge and Samsung's guidance: 3 rounds, 100 ms apart).
    public let interval: Duration
    private let pause: @Sendable (Duration) async throws -> Void

    /// `pause` waits between rounds; tests pass one that returns at once.
    public init(
        datagrams: any DatagramSending,
        rounds: Int = 3,
        interval: Duration = .milliseconds(100),
        pause: @escaping @Sendable (Duration) async throws -> Void = { try await Task.sleep(for: $0) }
    ) {
        self.datagrams = datagrams
        self.rounds = max(1, rounds)
        self.interval = max(.zero, interval)
        self.pause = pause
    }

    /// Sends the magic packet for `mac` to `lastKnownIP` on ports 9 and 7, and to the directed
    /// broadcast address of its subnet when the sender allows it, `rounds` times with `interval`
    /// between rounds. Returns how many datagrams went out; throws the first error only when none
    /// did, and `CancellationError` when cancelled during a pause.
    @discardableResult
    public func wake(_ mac: MACAddress, lastKnownIP: String) async throws -> Int {
        let packet = WakeOnLAN.magicPacket(for: mac)
        let broadcaster = datagrams as? any DirectedBroadcastSending
        let broadcastAddress = broadcaster?.directedBroadcastAddress(for: lastKnownIP)
        var sent = 0
        var firstError: (any Error)?
        for round in 0..<rounds {
            if round > 0, interval > .zero {
                try await pause(interval)
            }
            for port in WakeOnLAN.ports {
                do {
                    try await datagrams.send(packet, to: lastKnownIP, port: port)
                    sent += 1
                } catch {
                    firstError = firstError ?? error
                }
                guard let broadcaster, let broadcastAddress else { continue }
                do {
                    try await broadcaster.sendBroadcast(packet, to: broadcastAddress, port: port)
                    sent += 1
                } catch {
                    firstError = firstError ?? error
                }
            }
        }
        if sent == 0 {
            throw firstError ?? TransportError.connectionFailed
        }
        return sent
    }
}

/// An IPv4 interface address and its netmask, as `getifaddrs` reports them.
public struct IPv4InterfaceAddress: Hashable, Sendable {
    public let address: UInt32
    public let netmask: UInt32

    public init(address: UInt32, netmask: UInt32) {
        self.address = address
        self.netmask = netmask
    }

    /// Parses dotted-quad strings.
    public init?(address: String, netmask: String) {
        guard let address = IPv4Math.value(address), let netmask = IPv4Math.value(netmask) else { return nil }
        self.init(address: address, netmask: netmask)
    }

    /// The directed broadcast address, or nil for a non-contiguous netmask or a prefix outside
    /// /8 to /30 (no broadcast on /31 and /32, and never a whole /0 to /7).
    public var broadcastAddress: String? {
        let prefix = netmask.nonzeroBitCount
        guard (8...30).contains(prefix), netmask == IPv4Math.mask(prefix: prefix) else { return nil }
        return IPv4Math.text(address | ~netmask)
    }

    /// True when `host` is an IPv4 literal on this interface's subnet.
    public func contains(_ host: String) -> Bool {
        guard let value = IPv4Math.value(host) else { return false }
        return value & netmask == address & netmask
    }
}

/// Picks the directed broadcast address for Wake-on-LAN.
public enum DirectedBroadcast {
    /// The broadcast address of the interface subnet that contains `host`. Only for private,
    /// non-loopback IPv4 literals: a broadcast never leaves the local network.
    public static func address(for host: String, interfaces: [IPv4InterfaceAddress]) -> String? {
        guard let octets = HostAddress.ipv4Octets(host), octets[0] != 127, HostAddress.isPrivateLiteral(host)
        else { return nil }
        let subnet = interfaces.first { $0.contains(host) && $0.broadcastAddress != nil }
        return subnet?.broadcastAddress
    }
}

/// IPv4 dotted-quad conversions.
enum IPv4Math {
    static func value(_ text: String) -> UInt32? {
        guard let octets = HostAddress.ipv4Octets(text) else { return nil }
        return octets.reduce(UInt32(0)) { ($0 << 8) | UInt32($1) }
    }

    static func text(_ value: UInt32) -> String {
        [24, 16, 8, 0].map { String((value >> UInt32($0)) & 0xFF) }.joined(separator: ".")
    }

    /// The netmask with `prefix` leading one bits.
    static func mask(prefix: Int) -> UInt32 {
        guard prefix > 0 else { return 0 }
        guard prefix < 32 else { return .max }
        return UInt32.max << UInt32(32 - prefix)
    }
}
