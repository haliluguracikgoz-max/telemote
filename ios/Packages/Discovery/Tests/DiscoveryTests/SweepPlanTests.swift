import Foundation
import Testing

@testable import Discovery

/// The order in which a sweep asks the hosts of a subnet (issue #28).
@Suite("Sweep plan")
struct SweepPlanTests {
    /// The hosts around `address`, the likely ones first.
    private static func hosts(around address: String, netmask: String = "255.255.255.0") -> [String] {
        let interface = NetworkInterface(name: "en0", address: address, netmask: netmask)
        return SweepPlan.likelyFirst(SubnetPlanner.sweepHosts(around: interface), around: address)
    }

    private static func requests(for hosts: [String], seed: UInt64 = 1) -> [String] {
        var generator = SeededGenerator(seed: seed)
        return SweepPlan.requests(for: hosts, using: &generator)
    }

    /// The lowest addresses, where many routers start, and the nearest ones take turns.
    @Test func theLikelyAddressesComeFirst() {
        let hosts = Self.hosts(around: "192.168.1.50")
        let likeliest = [
            "192.168.1.1", "192.168.1.49", "192.168.1.2", "192.168.1.51",
            "192.168.1.3", "192.168.1.48", "192.168.1.4", "192.168.1.52",
        ]
        #expect(Array(hosts.prefix(8)) == likeliest)
        #expect(hosts.count == 253)
        #expect(Set(hosts).count == 253)
    }

    /// On a wider subnet the lowest addresses are those of the phone's own /24, and nobody is left out.
    @Test func aWideSubnetStartsWithThePhonesOwnAddresses() {
        let hosts = Self.hosts(around: "10.0.1.50", netmask: "255.255.252.0")
        #expect(Array(hosts.prefix(4)) == ["10.0.1.0", "10.0.1.49", "10.0.1.1", "10.0.1.51"])
        #expect(hosts.count == 1_021)
        #expect(Set(hosts).count == 1_021)
    }

    /// The likely hosts, then the others by turns with the likely ones once more, then everybody.
    @Test func nobodyIsAskedOnlyOnce() {
        let hosts = Self.hosts(around: "192.168.1.50")
        let requests = Self.requests(for: hosts)
        #expect(Array(requests.prefix(64)) == Array(hosts.prefix(64)))
        #expect(Array(requests[64..<68]) == [hosts[64], hosts[0], hosts[65], hosts[1]])
        #expect(Set(requests.prefix(64 + 253)).count == 253)
        let times = Dictionary(grouping: requests, by: { $0 }).mapValues(\.count)
        #expect(hosts.prefix(64).allSatisfy { times[$0] == 3 })
        #expect(hosts.dropFirst(64).allSatisfy { times[$0] == 2 })
        #expect(requests.count == 64 + 2 * 253)
    }

    /// The second pass asks in another order every time, the likely hosts first again.
    @Test func theSecondPassIsNeverTheSame() {
        let hosts = Self.hosts(around: "192.168.1.50")
        let passes = [UInt64(1), 2].map { Array(Self.requests(for: hosts, seed: $0).suffix(253)) }
        #expect(passes[0] != passes[1])
        #expect(passes.allSatisfy { $0 != hosts && Set($0) == Set(hosts) })
        #expect(passes.allSatisfy { Set($0.prefix(64)) == Set(hosts.prefix(64)) })
    }

    /// Every host of a small subnet is likely. A phone alone on its network asks nobody.
    @Test func aSmallSubnetIsAskedThreeTimes() {
        let hosts = Self.hosts(around: "192.168.1.10", netmask: "255.255.255.240")
        let requests = Self.requests(for: hosts)
        #expect(hosts.count == 13)
        #expect(Array(requests.prefix(26)) == hosts + hosts)
        #expect(requests.count == 39)
        #expect(Set(requests.suffix(13)) == Set(hosts))
        #expect(Self.requests(for: []).isEmpty)
    }
}
