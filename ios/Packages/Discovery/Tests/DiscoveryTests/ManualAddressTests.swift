import Foundation
import Testing

@testable import Discovery

@Suite("Manual address")
struct ManualAddressTests {
    @Test(
        arguments: [
            ("192.168.1.20", "192.168.1.20"), (" 10.0.0.5\n", "10.0.0.5"), ("172.16.0.1", "172.16.0.1"),
            ("172.31.255.254", "172.31.255.254"), ("169.254.10.20", "169.254.10.20"),
            ("١٩٢٫١٦٨٫١٫٢٠", "192.168.1.20"), ("192,168,1,20", "192.168.1.20"),
            ("::ffff:192.168.1.20", "192.168.1.20"),
            ("[::ffff:10.1.2.3]", "10.1.2.3"),
        ] as [(String, String)])
    func acceptsLocalIPv4(_ input: String, _ host: String) throws {
        let address = try ManualAddress(input)
        #expect(address.host == host)
        #expect(!address.isIPv6)
    }

    @Test(
        arguments: [
            ("fe80::1%en0", "fe80::1%en0"), ("[FE80::ABCD]", "fe80::abcd"), ("fd12:3456:789a::1", "fd12:3456:789a::1"),
            ("fc00::5", "fc00::5"), ("[fe80::1%en0]", "fe80::1%en0"),
        ] as [(String, String)])
    func acceptsLinkLocalAndUniqueLocalIPv6(_ input: String, _ host: String) throws {
        let address = try ManualAddress(input)
        #expect(address.host == host)
        #expect(address.isIPv6)
    }

    @Test(
        arguments: [
            ("", ManualAddressError.empty), ("   ", .empty), ("tv.local", .invalidFormat),
            ("192.168.1", .invalidFormat),
            ("192.168.01.20", .invalidFormat), ("192.168.1.256", .invalidFormat),
            ("http://192.168.1.20", .invalidFormat),
            ("192.168.1.20:8001", .invalidFormat), ("fe80::1%", .invalidFormat), ("fe80::1%en!0", .invalidFormat),
            ("fe80::1%e/n", .invalidFormat), ("fe80::1%en0]", .invalidFormat), ("fe80::1%]en0", .invalidFormat),
            ("8.8.8.8", .notLocal), ("100.64.0.1", .notLocal), ("2001:db8::1", .notLocal),
            ("0.0.0.0", .reserved), ("255.255.255.255", .reserved), ("224.0.0.251", .reserved),
            ("127.0.0.1", .reserved),
            ("::", .reserved), ("::1", .reserved), ("ff02::1", .reserved), ("::ffff:8.8.8.8", .notLocal),
            (String(repeating: "1", count: 101), .invalidFormat),
        ] as [(String, ManualAddressError)])
    func refusesOtherInput(_ input: String, _ error: ManualAddressError) {
        #expect(throws: error) {
            try ManualAddress(input)
        }
    }

    @Test func loopbackOnlyWhenAllowed() throws {
        #expect(try ManualAddress("127.0.0.1", allowsLoopback: true).host == "127.0.0.1")
        #expect(try ManualAddress("::1", allowsLoopback: true).host == "::1")
        #expect(throws: ManualAddressError.reserved) {
            try ManualAddress("127.0.0.1", allowsLoopback: false)
        }
    }
}

@Suite("Subnet planner")
struct SubnetPlannerTests {
    @Test func prefersWiFiWithAPrivateAddress() {
        let interfaces = [
            NetworkInterface(name: "lo0", address: "127.0.0.1", netmask: "255.0.0.0", isLoopback: true),
            NetworkInterface(name: "pdp_ip0", address: "10.20.30.40", netmask: "255.255.255.255"),
            NetworkInterface(name: "utun3", address: "10.8.0.2", netmask: "255.255.255.0"),
            NetworkInterface(name: "en1", address: "192.168.50.2", netmask: "255.255.255.0"),
            NetworkInterface(name: "en0", address: "192.168.1.10", netmask: "255.255.255.0"),
            NetworkInterface(name: "en2", address: "203.0.113.5", netmask: "255.255.255.0"),
        ]
        #expect(SubnetPlanner.preferredInterface(among: interfaces)?.name == "en0")
        #expect(SubnetPlanner.preferredInterface(among: Array(interfaces.prefix(4)))?.name == "en1")
        #expect(SubnetPlanner.preferredInterface(among: Array(interfaces.prefix(3))) == nil)
        let down = NetworkInterface(name: "en0", address: "192.168.1.10", netmask: "255.255.255.0", isUp: false)
        #expect(SubnetPlanner.preferredInterface(among: [down]) == nil)
        let linux = NetworkInterface(name: "eth0", address: "10.0.0.4", netmask: "255.255.255.0")
        #expect(SubnetPlanner.preferredInterface(among: [linux])?.name == "eth0")
    }

    @Test func sweepsTheSlash24NearestFirst() {
        let interface = NetworkInterface(name: "en0", address: "192.168.1.10", netmask: "255.255.255.0")
        let hosts = SubnetPlanner.sweepHosts(around: interface)
        #expect(hosts.count == 253)
        #expect(Array(hosts.prefix(4)) == ["192.168.1.9", "192.168.1.11", "192.168.1.8", "192.168.1.12"])
        #expect(!hosts.contains("192.168.1.10"))
        #expect(!hosts.contains("192.168.1.0"))
        #expect(!hosts.contains("192.168.1.255"))
        #expect(Set(hosts).count == hosts.count)
        #expect(SubnetPlanner.sweepHosts(around: interface, limit: 10).count == 10)
    }

    /// Some routers and mesh systems hand out a /23 or a /22: all of it is swept, nearest first (#28).
    @Test func sweepsASlash22AndASlash23Whole() {
        let slash22 = NetworkInterface(name: "en0", address: "192.168.5.37", netmask: "255.255.252.0")
        let hosts = SubnetPlanner.sweepHosts(around: slash22)
        #expect(hosts.count == 1_021)
        #expect(Array(hosts.prefix(2)) == ["192.168.5.36", "192.168.5.38"])
        #expect(hosts.contains("192.168.4.1") && hosts.contains("192.168.7.254"))
        #expect(hosts.contains("192.168.5.0") && hosts.contains("192.168.6.255"))
        #expect(!hosts.contains("192.168.4.0") && !hosts.contains("192.168.7.255"))
        let slash23 = NetworkInterface(name: "en0", address: "10.0.1.20", netmask: "255.255.254.0")
        #expect(SubnetPlanner.sweepHosts(around: slash23).count == 509)
    }

    @Test func narrowsLargeSubnetsAndHandlesSmallOnes() {
        let wide = NetworkInterface(name: "en0", address: "10.1.2.3", netmask: "255.255.0.0")
        let wideHosts = SubnetPlanner.sweepHosts(around: wide)
        #expect(wideHosts.count == 1_021)
        #expect(wideHosts.allSatisfy { (IPv4Host($0)?.value ?? 0) & 0xFFFF_FC00 == IPv4Host("10.1.0.0")?.value })
        #expect(Array(wideHosts.prefix(2)) == ["10.1.2.2", "10.1.2.4"])

        let hotspot = NetworkInterface(name: "en0", address: "172.20.10.2", netmask: "255.255.255.240")
        let hotspotHosts = SubnetPlanner.sweepHosts(around: hotspot)
        #expect(hotspotHosts.count == 13)
        #expect(hotspotHosts.allSatisfy { (IPv4Host($0)?.value ?? 0) & 0xFFFF_FFF0 == IPv4Host("172.20.10.0")?.value })

        let pointToPoint = NetworkInterface(name: "en0", address: "10.0.0.1", netmask: "255.255.255.255")
        #expect(SubnetPlanner.sweepHosts(around: pointToPoint).isEmpty)
        let slash31 = NetworkInterface(name: "en0", address: "10.0.0.1", netmask: "255.255.255.254")
        #expect(SubnetPlanner.sweepHosts(around: slash31).isEmpty)
        let oddMask = NetworkInterface(name: "en0", address: "10.0.0.1", netmask: "255.0.255.0")
        #expect(SubnetPlanner.sweepHosts(around: oddMask).count == 1_021)
        let invalid = NetworkInterface(name: "en0", address: "not an address", netmask: "255.255.255.0")
        #expect(SubnetPlanner.sweepHosts(around: invalid).isEmpty)
    }
}
