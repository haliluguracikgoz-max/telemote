#if canImport(Network) && canImport(Security) && canImport(Darwin)
import Darwin
import Foundation
import Network

/// Unicast UDP on Network.framework, plus directed broadcast for Wake-on-LAN through a BSD socket
/// with `SO_BROADCAST`, bound to the interface of the subnet (Network.framework broadcasts are not
/// usable in practice). Broadcasting needs local network access and the multicast networking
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
        return DirectedBroadcast.address(for: host, interfaces: LocalInterfaces.ipv4().map(\.address))
    }

    public func sendBroadcast(_ payload: Data, to address: String, port: UInt16) async throws {
        guard directedBroadcastAllowed else { throw TransportError.unsupportedOnThisPlatform }
        guard let destination = IPv4Math.value(address), port != 0, payload.count <= Self.maximumPayloadSize else {
            throw TransportError.invalidURL
        }
        let interface = LocalInterfaces.ipv4().first { $0.address.broadcastAddress == address }
        let interfaceIndex = interface.map { if_nametoindex($0.name) } ?? 0
        try BroadcastSocket.send(payload, to: destination, port: port, interfaceIndex: interfaceIndex)
    }
}

/// An up, non-loopback, broadcast-capable IPv4 interface.
struct LocalInterface: Sendable {
    let name: String
    let address: IPv4InterfaceAddress
}

/// The up, non-loopback, broadcast-capable IPv4 interfaces.
enum LocalInterfaces {
    static func ipv4() -> [LocalInterface] {
        var head: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&head) == 0 else { return [] }
        defer { freeifaddrs(head) }
        var result: [LocalInterface] = []
        var cursor = head
        while let current = cursor {
            cursor = current.pointee.ifa_next
            let flags = Int32(truncatingIfNeeded: current.pointee.ifa_flags)
            guard flags & IFF_UP != 0, flags & IFF_LOOPBACK == 0, flags & IFF_BROADCAST != 0,
                let name = current.pointee.ifa_name,
                let address = current.pointee.ifa_addr, let netmask = current.pointee.ifa_netmask,
                address.pointee.sa_family == sa_family_t(AF_INET)
            else { continue }
            let value = IPv4InterfaceAddress(address: ipv4Value(address), netmask: ipv4Value(netmask))
            result.append(LocalInterface(name: String(cString: name), address: value))
        }
        return result
    }

    private static func ipv4Value(_ pointer: UnsafeMutablePointer<sockaddr>) -> UInt32 {
        pointer.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { UInt32(bigEndian: $0.pointee.sin_addr.s_addr) }
    }
}

/// One datagram to a directed broadcast address through a BSD socket with `SO_BROADCAST`, bound
/// with `IP_BOUND_IF` to the interface `interfaceIndex` (0: let the system route it).
enum BroadcastSocket {
    static func send(_ payload: Data, to address: UInt32, port: UInt16, interfaceIndex: UInt32) throws {
        let descriptor = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)
        guard descriptor >= 0 else { throw TransportError.connectionFailed }
        defer { _ = Darwin.close(descriptor) }
        var enable: Int32 = 1
        let enableSize = socklen_t(MemoryLayout<Int32>.size)
        guard setsockopt(descriptor, SOL_SOCKET, SO_BROADCAST, &enable, enableSize) == 0 else {
            throw TransportError.connectionFailed
        }
        if interfaceIndex != 0 {
            var index = interfaceIndex
            let indexSize = socklen_t(MemoryLayout<UInt32>.size)
            guard setsockopt(descriptor, IPPROTO_IP, IP_BOUND_IF, &index, indexSize) == 0 else {
                throw TransportError.connectionFailed
            }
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
