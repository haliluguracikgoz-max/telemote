import Foundation

/// A UDP datagram that arrived on a `DatagramChannel`.
public struct ReceivedDatagram: Hashable, Sendable {
    public var payload: Data
    /// The sender's IPv4 literal.
    public var host: String
    public var port: UInt16

    public init(payload: Data, host: String, port: UInt16) {
        self.payload = payload
        self.host = host
        self.port = port
    }
}

/// An unconnected UDP socket that sends to any host and receives every answer, whatever port it
/// comes from (SSDP devices answer from their own port). Transport's `DatagramSending` cannot
/// receive, so discovery owns this one.
public protocol DatagramChannel: Sendable {
    /// Incoming datagrams (single consumer). Finishes when the channel closes.
    var datagrams: AsyncStream<ReceivedDatagram> { get }
    /// Sends one datagram to an IPv4 literal. Sending to the SSDP multicast group needs the multicast
    /// entitlement on iOS; without it the send fails.
    func send(_ payload: Data, to host: String, port: UInt16) async throws
    func close()
}

/// A network interface with an IPv4 address.
public struct NetworkInterface: Hashable, Sendable {
    /// For example `en0`.
    public var name: String
    public var address: String
    public var netmask: String
    public var isUp: Bool
    public var isLoopback: Bool

    public init(name: String, address: String, netmask: String, isUp: Bool = true, isLoopback: Bool = false) {
        self.name = name
        self.address = address
        self.netmask = netmask
        self.isUp = isUp
        self.isLoopback = isLoopback
    }
}

public protocol NetworkInterfaceProviding: Sendable {
    /// The IPv4 interfaces of the device right now.
    func currentInterfaces() -> [NetworkInterface]
}
