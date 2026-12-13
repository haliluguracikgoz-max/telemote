import Foundation
import RemoteCore
import Testing
import TransportTesting

@testable import Transport

@Suite("Wake-on-LAN sender")
struct WakeOnLANSenderTests {
    func testMAC() throws -> MACAddress {
        try #require(MACAddress("AA:BB:CC:DD:EE:FF"))
    }

    @Test func unicastsToEveryPortEachRound() async throws {
        let mac = try testMAC()
        let datagrams = FakeDatagramSender()
        let sender = WakeOnLANSender(datagrams: datagrams) { _ in }
        let sent = try await sender.wake(mac, lastKnownIP: "192.168.1.20")
        #expect(sent == 6)
        #expect(datagrams.sent.map(\.port) == [9, 7, 9, 7, 9, 7])
        let packet = WakeOnLAN.magicPacket(for: mac)
        #expect(datagrams.sent.allSatisfy { $0.host == "192.168.1.20" && $0.payload == packet })
        #expect(datagrams.broadcasts.isEmpty)
    }

    @Test func alsoBroadcastsWhenTheSenderMay() async throws {
        let mac = try testMAC()
        let datagrams = FakeDatagramSender(broadcastAddresses: ["192.168.1.20": "192.168.1.255"])
        let sent = try await WakeOnLANSender(datagrams: datagrams, rounds: 1).wake(mac, lastKnownIP: "192.168.1.20")
        #expect(sent == 4)
        #expect(datagrams.sent.map(\.port) == [9, 7])
        #expect(datagrams.broadcasts.map(\.host) == ["192.168.1.255", "192.168.1.255"])
        #expect(datagrams.broadcasts.map(\.port) == [9, 7])
    }

    @Test func failsOnlyWhenNothingWentOut() async throws {
        let mac = try testMAC()
        let datagrams = FakeDatagramSender(failure: TransportError.connectionFailed)
        let sender = WakeOnLANSender(datagrams: datagrams) { _ in }
        await #expect(throws: TransportError.connectionFailed) {
            try await sender.wake(mac, lastKnownIP: "192.168.1.20")
        }
        #expect(WakeOnLANSender(datagrams: datagrams, rounds: 0).rounds == 1)
        #expect(WakeOnLANSender(datagrams: datagrams, interval: .seconds(-1)).interval == .zero)
    }

    @Test func pausesBetweenRounds() async throws {
        let mac = try testMAC()
        let pauses = Locked<[Duration]>([])
        let sender = WakeOnLANSender(datagrams: FakeDatagramSender(), rounds: 3) { duration in
            pauses.withLock { $0.append(duration) }
        }
        try await sender.wake(mac, lastKnownIP: "192.168.1.20")
        #expect(pauses.value == [.milliseconds(100), .milliseconds(100)])
    }

    @Test func aCancelledPauseStopsTheWake() async throws {
        let mac = try testMAC()
        let datagrams = FakeDatagramSender()
        let sender = WakeOnLANSender(datagrams: datagrams) { _ in throw CancellationError() }
        await #expect(throws: CancellationError.self) {
            try await sender.wake(mac, lastKnownIP: "192.168.1.20")
        }
        #expect(datagrams.sent.count == 2)
    }
}

@Suite("Directed broadcast")
struct DirectedBroadcastTests {
    @Test(arguments: [
        (IPv4InterfaceAddress(address: "192.168.1.10", netmask: "255.255.255.0"), "192.168.1.255"),
        (IPv4InterfaceAddress(address: "10.1.2.3", netmask: "255.0.0.0"), "10.255.255.255"),
        (IPv4InterfaceAddress(address: "172.16.5.9", netmask: "255.255.240.0"), "172.16.15.255"),
        (IPv4InterfaceAddress(address: "192.168.1.9", netmask: "255.255.255.252"), "192.168.1.11"),
    ])
    func broadcastAddresses(_ parsed: IPv4InterfaceAddress?, _ broadcast: String) throws {
        let interface = try #require(parsed)
        #expect(interface.broadcastAddress == broadcast)
        #expect(interface.contains(IPv4Math.text(interface.address)))
        #expect(interface.contains(broadcast))
    }

    @Test(arguments: ["255.255.255.254", "255.255.255.255", "254.0.0.0", "255.0.255.0", "0.0.0.0"])
    func netmasksWithoutABroadcast(_ netmask: String) throws {
        let interface = try #require(IPv4InterfaceAddress(address: "192.168.1.10", netmask: netmask))
        #expect(interface.broadcastAddress == nil)
    }

    @Test func picksTheSubnetOfTheTV() throws {
        let interfaces = try [
            #require(IPv4InterfaceAddress(address: "192.168.1.10", netmask: "255.255.255.0")),
            #require(IPv4InterfaceAddress(address: "10.0.0.5", netmask: "255.0.0.0")),
            #require(IPv4InterfaceAddress(address: "8.8.8.1", netmask: "255.255.255.0")),
            #require(IPv4InterfaceAddress(address: "127.0.0.1", netmask: "255.0.0.0")),
        ]
        #expect(DirectedBroadcast.address(for: "192.168.1.20", interfaces: interfaces) == "192.168.1.255")
        #expect(DirectedBroadcast.address(for: "10.20.30.40", interfaces: interfaces) == "10.255.255.255")
        #expect(DirectedBroadcast.address(for: "172.16.0.5", interfaces: interfaces) == nil)
        #expect(DirectedBroadcast.address(for: "8.8.8.8", interfaces: interfaces) == nil)
        #expect(DirectedBroadcast.address(for: "127.0.0.2", interfaces: interfaces) == nil)
        #expect(DirectedBroadcast.address(for: "fe80::1", interfaces: interfaces) == nil)
        #expect(DirectedBroadcast.address(for: "samsung.local", interfaces: interfaces) == nil)
    }

    @Test func dottedQuadConversions() {
        #expect(IPv4Math.value("192.168.1.255") == 0xC0A8_01FF)
        #expect(IPv4Math.text(0xC0A8_01FF) == "192.168.1.255")
        #expect(IPv4Math.value("192.168.1") == nil)
        #expect(IPv4Math.mask(prefix: 0) == 0)
        #expect(IPv4Math.mask(prefix: 24) == 0xFFFF_FF00)
        #expect(IPv4Math.mask(prefix: 32) == 0xFFFF_FFFF)
        #expect(IPv4InterfaceAddress(address: "192.168.1.300", netmask: "255.255.255.0") == nil)
    }
}
