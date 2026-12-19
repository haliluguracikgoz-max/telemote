import Dispatch
import Foundation
import Synchronization

#if canImport(Darwin)
import Darwin
#elseif canImport(Glibc)
import Glibc
#elseif canImport(Musl)
import Musl
#endif

#if canImport(Glibc)
private let datagramSocketType = Int32(SOCK_DGRAM.rawValue)
#else
private let datagramSocketType = SOCK_DGRAM
#endif

enum DatagramChannelError: Error, Hashable, Sendable {
    case socketUnavailable
    case invalidAddress
    case closed
    /// `sendto` failed with this `errno`; `EHOSTUNREACH` for multicast without the entitlement.
    case sendFailed(Int32)
}

/// An unconnected UDP socket. With the multicast entitlement iOS lets a BSD socket send to the SSDP
/// group and receive what is sent to a group. Without it sending there fails, nothing arrives from a
/// group, and unicast keeps working.
final class POSIXDatagramChannel: DatagramChannel, @unchecked Sendable {
    // Safety: every stored property is immutable, `isClosed` is a Mutex, the descriptor is only
    // closed by the read source's cancel handler, and the source and continuation are thread-safe.
    static let receiveBufferSize = 9000

    let datagrams: AsyncStream<ReceivedDatagram>
    private let descriptor: Int32
    private let source: any DispatchSourceRead
    private let continuation: AsyncStream<ReceivedDatagram>.Continuation
    private let isClosed = Mutex(false)

    /// Sends to any host and receives the answers: bound to a free port on every interface.
    convenience init() throws {
        try self.init(preparing: { bindSocket($0, to: IPv4Host(value: 0), port: 0) })
    }

    /// Receives what the devices on the network of the interface with `interfaceAddress` send to the
    /// multicast group `group` on `port`. Bound to the group, it receives nothing else, and other
    /// sockets may do the same at the same time: those of other apps, or a second one of this app.
    convenience init(group: String, port: UInt16, interfaceAddress: String) throws {
        guard let group = IPv4Host(group), let interface = IPv4Host(interfaceAddress) else {
            throw DatagramChannelError.invalidAddress
        }
        try self.init(preparing: { descriptor in
            allowPortSharing(descriptor) && bindSocket(descriptor, to: group, port: port)
                && joinGroup(descriptor, group: group, interface: interface)
        })
    }

    /// `prepare` binds the socket, and returns false when that fails.
    private init(preparing prepare: (Int32) -> Bool) throws {
        let descriptor = socket(AF_INET, datagramSocketType, 0)
        guard descriptor >= 0 else { throw DatagramChannelError.socketUnavailable }
        let flags = fcntl(descriptor, F_GETFL, 0)
        guard flags >= 0, fcntl(descriptor, F_SETFL, flags | O_NONBLOCK) == 0, prepare(descriptor) else {
            closeDescriptor(descriptor)
            throw DatagramChannelError.socketUnavailable
        }
        let (stream, continuation) = AsyncStream.makeStream(
            of: ReceivedDatagram.self,
            bufferingPolicy: .bufferingNewest(256)
        )
        let source = DispatchSource.makeReadSource(
            fileDescriptor: descriptor,
            queue: DispatchQueue(label: "app.telemote.discovery.udp")
        )
        source.setEventHandler {
            // A bounded batch per event: Dispatch calls again while datagrams are waiting.
            for _ in 0..<64 {
                guard let datagram = receiveDatagram(on: descriptor) else { break }
                continuation.yield(datagram)
            }
        }
        source.setCancelHandler {
            closeDescriptor(descriptor)
        }
        self.descriptor = descriptor
        self.source = source
        self.continuation = continuation
        self.datagrams = stream
        source.resume()
    }

    deinit {
        close()
    }

    /// The bound port, for tests that send to the channel itself.
    var localPort: UInt16? {
        var address = sockaddr_in()
        var length = socklen_t(MemoryLayout<sockaddr_in>.size)
        let result = withUnsafeMutablePointer(to: &address) { pointer in
            pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) { getsockname(descriptor, $0, &length) }
        }
        guard result == 0 else { return nil }
        return UInt16(bigEndian: address.sin_port)
    }

    func send(_ payload: Data, to host: String, port: UInt16) async throws {
        guard let address = IPv4Host(host), port != 0, payload.count <= 65_507 else {
            throw DatagramChannelError.invalidAddress
        }
        let destination = makeSocketAddress(address: address.value, port: port)
        let result: Int = try isClosed.withLock { closed in
            guard !closed else { throw DatagramChannelError.closed }
            return payload.withUnsafeBytes { buffer in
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
        }
        guard result == payload.count else { throw DatagramChannelError.sendFailed(errno) }
    }

    func close() {
        let wasClosed = isClosed.withLock { closed in
            defer { closed = true }
            return closed
        }
        guard !wasClosed else { return }
        source.cancel()
        continuation.finish()
    }
}

/// A zeroed `sockaddr_in` for an IPv4 address and port in host byte order.
private func makeSocketAddress(address: UInt32, port: UInt16) -> sockaddr_in {
    var socketAddress = sockaddr_in()
    #if canImport(Darwin)
    socketAddress.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
    #endif
    socketAddress.sin_family = sa_family_t(AF_INET)
    socketAddress.sin_port = port.bigEndian
    socketAddress.sin_addr = in_addr(s_addr: address.bigEndian)
    return socketAddress
}

/// Address 0 is every interface, and port 0 a free port.
private func bindSocket(_ descriptor: Int32, to host: IPv4Host, port: UInt16) -> Bool {
    let address = makeSocketAddress(address: host.value, port: port)
    let result = withUnsafePointer(to: address) { pointer in
        pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) {
            bind(descriptor, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
        }
    }
    return result == 0
}

private func allowPortSharing(_ descriptor: Int32) -> Bool {
    for option in [SO_REUSEADDR, SO_REUSEPORT] {
        var enable: Int32 = 1
        let size = socklen_t(MemoryLayout<Int32>.size)
        guard setsockopt(descriptor, SOL_SOCKET, option, &enable, size) == 0 else { return false }
    }
    return true
}

private func joinGroup(_ descriptor: Int32, group: IPv4Host, interface: IPv4Host) -> Bool {
    var membership = ip_mreq(
        imr_multiaddr: in_addr(s_addr: group.value.bigEndian),
        imr_interface: in_addr(s_addr: interface.value.bigEndian)
    )
    let size = socklen_t(MemoryLayout<ip_mreq>.size)
    return setsockopt(descriptor, Int32(IPPROTO_IP), IP_ADD_MEMBERSHIP, &membership, size) == 0
}

/// Reads the next waiting IPv4 datagram; nil when none is waiting (or on an error).
private func receiveDatagram(on descriptor: Int32) -> ReceivedDatagram? {
    var buffer = [UInt8](repeating: 0, count: POSIXDatagramChannel.receiveBufferSize)
    for _ in 0..<8 {
        var sender = sockaddr_in()
        var length = socklen_t(MemoryLayout<sockaddr_in>.size)
        let count = buffer.withUnsafeMutableBytes { bytes in
            withUnsafeMutablePointer(to: &sender) { pointer in
                pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                    recvfrom(descriptor, bytes.baseAddress, bytes.count, 0, $0, &length)
                }
            }
        }
        guard count >= 0 else { return nil }
        guard Int32(sender.sin_family) == AF_INET else { continue }
        return ReceivedDatagram(
            payload: Data(buffer.prefix(count)),
            host: IPv4Host(value: UInt32(bigEndian: sender.sin_addr.s_addr)).description,
            port: UInt16(bigEndian: sender.sin_port)
        )
    }
    return nil
}

private func closeDescriptor(_ descriptor: Int32) {
    _ = close(descriptor)
}
