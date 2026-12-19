import Dispatch
import Foundation
import Testing

@testable import Discovery

#if canImport(Darwin)
import Darwin
#elseif canImport(Glibc)
import Glibc
#endif

@Suite("Concurrency helpers")
struct ConcurrencyTests {
    @Test func returnsTheValueInTime() async {
        let value = await withDeadline(.seconds(5)) { 42 }
        #expect(value == 42)
    }

    @Test func aThrowingOperationGivesNil() async {
        let value: Int? = await withDeadline(.seconds(5)) { throw CancellationError() }
        #expect(value == nil)
    }

    /// The deadline holds even for work that never checks for cancellation.
    @Test func returnsAtTheDeadlineForUncancellableWork() async {
        let clock = ContinuousClock()
        let started = clock.now
        let value: Int? = await withDeadline(.milliseconds(100)) {
            await withCheckedContinuation { continuation in
                DispatchQueue.global().asyncAfter(deadline: .now() + 10) {
                    continuation.resume(returning: 1)
                }
            }
        }
        #expect(value == nil)
        #expect(clock.now - started < .seconds(5))
    }

    @Test func returnsAtOnceWhenTheCallerIsCancelled() async {
        let clock = ContinuousClock()
        let started = clock.now
        let caller = Task {
            await withDeadline(.seconds(30)) {
                try await Task.sleep(for: .seconds(30))
                return 1
            }
        }
        try? await Task.sleep(for: .milliseconds(50))
        caller.cancel()
        let value = await caller.value
        #expect(value == nil)
        #expect(clock.now - started < .seconds(5))
    }
}

@Suite("Platform networking")
struct PlatformNetworkingTests {
    /// A datagram sent to the channel's own port on the loopback interface comes back with its sender.
    @Test func roundTripsADatagramOverLoopback() async throws {
        let channel = try POSIXDatagramChannel()
        defer { channel.close() }
        let port = try #require(channel.localPort)
        let payload = Data("M-SEARCH * HTTP/1.1\r\n\r\n".utf8)
        try await channel.send(payload, to: "127.0.0.1", port: port)
        let received = await withDeadline(.seconds(5)) {
            var iterator = channel.datagrams.makeAsyncIterator()
            return await iterator.next()
        }
        let datagram = try #require(received.flatMap { $0 })
        #expect(datagram.payload == payload)
        #expect(datagram.host == "127.0.0.1")
        #expect(datagram.port == port)
    }

    @Test func refusesInvalidDestinationsAndSendingAfterClose() async throws {
        let channel = try POSIXDatagramChannel()
        let payload = Data("x".utf8)
        await #expect(throws: DatagramChannelError.invalidAddress) {
            try await channel.send(payload, to: "fe80::1", port: 1900)
        }
        await #expect(throws: DatagramChannelError.invalidAddress) {
            try await channel.send(payload, to: "127.0.0.1", port: 0)
        }
        channel.close()
        channel.close()
        await #expect(throws: DatagramChannelError.closed) {
            try await channel.send(payload, to: "127.0.0.1", port: 1900)
        }
    }

    /// The loopback interface plays the network here: both listeners on one port get what a TV sends to
    /// the group.
    @Test func everyListenerHearsWhatIsSentToTheGroup() async throws {
        let group = SamsungAnnouncement.multicastAddress
        let port: UInt16 = 28_001
        let first = try POSIXDatagramChannel(group: group, port: port, interfaceAddress: "127.0.0.1")
        defer { first.close() }
        let second = try POSIXDatagramChannel(group: group, port: port, interfaceAddress: "127.0.0.1")
        defer { second.close() }
        let payload = Announcement.samsung().payload
        try Self.sendOverLoopback(payload, to: group, port: port)
        for channel in [first, second] {
            let received = await withDeadline(.seconds(5)) {
                var iterator = channel.datagrams.makeAsyncIterator()
                return await iterator.next()
            }
            let datagram = try #require(received.flatMap { $0 })
            #expect(datagram.payload == payload)
            #expect(datagram.host == "127.0.0.1")
        }
    }

    @Test func joinsOnlyMulticastGroupsOnItsOwnInterfaces() {
        #expect(throws: DatagramChannelError.invalidAddress) {
            try POSIXDatagramChannel(group: "somewhere", port: 28_002, interfaceAddress: "127.0.0.1")
        }
        // Not a group, and an address that no interface has (RFC 5737).
        #expect(throws: DatagramChannelError.socketUnavailable) {
            try POSIXDatagramChannel(group: "127.0.0.1", port: 28_002, interfaceAddress: "127.0.0.1")
        }
        #expect(throws: DatagramChannelError.socketUnavailable) {
            let group = SamsungAnnouncement.multicastAddress
            return try POSIXDatagramChannel(group: group, port: 28_002, interfaceAddress: "192.0.2.1")
        }
    }

    /// Sends `payload` to a multicast group through the loopback interface.
    private static func sendOverLoopback(_ payload: Data, to group: String, port: UInt16) throws {
        #if canImport(Glibc)
        let type = Int32(SOCK_DGRAM.rawValue)
        #else
        let type = SOCK_DGRAM
        #endif
        let descriptor = socket(AF_INET, type, 0)
        try #require(descriptor >= 0)
        defer { close(descriptor) }
        var loopback = in_addr(s_addr: inet_addr("127.0.0.1"))
        let length = socklen_t(MemoryLayout<in_addr>.size)
        let result = setsockopt(descriptor, Int32(IPPROTO_IP), IP_MULTICAST_IF, &loopback, length)
        try #require(result == 0)
        var destination = sockaddr_in()
        #if canImport(Darwin)
        destination.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        #endif
        destination.sin_family = sa_family_t(AF_INET)
        destination.sin_port = port.bigEndian
        destination.sin_addr = in_addr(s_addr: inet_addr(group))
        let sent = payload.withUnsafeBytes { buffer in
            withUnsafePointer(to: destination) { pointer in
                pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) { address in
                    let addressLength = socklen_t(MemoryLayout<sockaddr_in>.size)
                    return sendto(descriptor, buffer.baseAddress, buffer.count, 0, address, addressLength)
                }
            }
        }
        #expect(sent == payload.count)
    }

    @Test func readsTheLoopbackInterface() {
        let interfaces = SystemNetworkInterfaces().currentInterfaces()
        let loopback = interfaces.first { $0.address == "127.0.0.1" }
        #expect(loopback?.isLoopback == true)
        #expect(loopback?.netmask == "255.0.0.0")
        #expect(SubnetPlanner.preferredInterface(among: interfaces.filter(\.isLoopback)) == nil)
    }
}
