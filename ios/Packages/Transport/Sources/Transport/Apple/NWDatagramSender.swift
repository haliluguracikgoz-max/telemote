#if canImport(Network) && canImport(Security) && canImport(Darwin)
import Darwin
import Foundation
import Network

/// Unicast UDP on Network.framework, plus directed broadcast for Wake-on-LAN through a BSD socket
/// (Network.framework does not send broadcasts). Broadcasting needs the multicast networking
/// entitlement, so it stays off unless `directedBroadcastAllowed` says the app holds it.
public struct NWDatagramSender: DirectedBroadcastSending {
    /// The largest UDP payload over IPv4.
    public static let maximumPayloadSize = 65_507

    public let directedBroadcastAllowed: Bool
    public let timeout: Duration

    public init(directedBroadcastAllowed: Bool = false, timeout: Duration = .seconds(2)) {
        self.directedBroadcastAllowed = directedBroadcastAllowed
        self.timeout = timeout
    }

    public func send(_ payload: Data, to host: String, port: UInt16) async throws {
        guard !host.isEmpty, payload.count <= Self.maximumPayloadSize else { throw TransportError.invalidURL }
        let endpointPort = try Endpoints.port(port)
        let connection = NWConnection(host: Endpoints.host(host), port: endpointPort, using: .udp)
        let driver = NWConnectionDriver(
            connection: connection,
            handshake: TLSHandshakeRecord(),
            queue: DispatchQueue(label: "app.telemote.transport.datagram")
        )
        defer { driver.terminate(with: nil) }
        try await driver.open(timeout: timeout)
        try await driver.send(payload, as: .bytes)
    }

    public func directedBroadcastAddress(for host: String) -> String? {
        guard directedBroadcastAllowed else { return nil }
        return DirectedBroadcast.address(for: host, interfaces: LocalInterfaces.ipv4())
    }

    public func sendBroadcast(_ payload: Data, to address: String, port: UInt16) async throws {
        guard directedBroadcastAllowed else { throw TransportError.unsupportedOnThisPlatform }
        guard let destination = IPv4Math.value(address), port != 0, payload.count <= Self.maximumPayloadSize else {
            throw TransportError.invalidURL
        }
        try BroadcastSocket.send(payload, to: destination, port: port)
    }
}

/// The IPv4 addresses of the up, non-loopback, broadcast-capable interfaces.
enum LocalInterfaces {
    static func ipv4() -> [IPv4InterfaceAddress] {
        var head: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&head) == 0 else { return [] }
        defer { freeifaddrs(head) }
        var result: [IPv4InterfaceAddress] = []
        var cursor = head
        while let current = cursor {
            cursor = current.pointee.ifa_next
            let flags = Int32(truncatingIfNeeded: current.pointee.ifa_flags)
            guard flags & IFF_UP != 0, flags & IFF_LOOPBACK == 0, flags & IFF_BROADCAST != 0,
                let address = current.pointee.ifa_addr, let netmask = current.pointee.ifa_netmask,
                address.pointee.sa_family == sa_family_t(AF_INET)
            else { continue }
            result.append(IPv4InterfaceAddress(address: ipv4Value(address), netmask: ipv4Value(netmask)))
        }
        return result
    }

    private static func ipv4Value(_ pointer: UnsafeMutablePointer<sockaddr>) -> UInt32 {
        pointer.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { UInt32(bigEndian: $0.pointee.sin_addr.s_addr) }
    }
}

/// One datagram to a directed broadcast address through a BSD socket with `SO_BROADCAST`.
enum BroadcastSocket {
    static func send(_ payload: Data, to address: UInt32, port: UInt16) throws {
        let descriptor = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)
        guard descriptor >= 0 else { throw TransportError.connectionFailed }
        defer { _ = Darwin.close(descriptor) }
        var enable: Int32 = 1
        let size = socklen_t(MemoryLayout<Int32>.size)
        guard setsockopt(descriptor, SOL_SOCKET, SO_BROADCAST, &enable, size) == 0 else {
            throw TransportError.connectionFailed
        }
        var destination = sockaddr_in()
        destination.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        destination.sin_family = sa_family_t(AF_INET)
        destination.sin_port = port.bigEndian
        destination.sin_addr = in_addr(s_addr: address.bigEndian)
        let sent = payload.withUnsafeBytes { buffer in
            withUnsafePointer(to: destination) { pointer in
                pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) { socketAddress in
                    sendto(
                        descriptor,
                        buffer.baseAddress,
                        buffer.count,
                        0,
                        socketAddress,
                        socklen_t(MemoryLayout<sockaddr_in>.size)
                    )
                }
            }
        }
        guard sent == payload.count else { throw TransportError.connectionFailed }
    }
}
#endif
