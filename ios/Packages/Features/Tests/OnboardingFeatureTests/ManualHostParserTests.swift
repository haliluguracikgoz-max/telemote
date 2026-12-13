import Discovery
import Foundation
import Testing

@testable import OnboardingFeature

private func parse(_ text: String, loopback: Bool = false) -> Result<ManualHost, ManualHostError> {
    ManualHostParser.parse(text, allowsLoopback: loopback)
}

private func host(_ address: String, _ family: ManualHost.Family = .ipv4) -> Result<ManualHost, ManualHostError> {
    .success(ManualHost(address: address, family: family))
}

@Suite("Manual IP entry: parsing")
struct ManualHostParserTests {
    @Test(arguments: ["192.168.1.20", "10.0.0.5", "172.16.0.1", "172.31.255.254", "169.254.10.20"])
    func acceptsPrivateIPv4(_ text: String) {
        #expect(parse(text) == host(text))
    }

    @Test(arguments: [
        " 192.168.1.20 ",
        "192,168,1,20",
        "192.168.001.020",
        "192 .168. 1.20",
        "\u{0661}\u{0669}\u{0662}\u{066B}\u{0661}\u{0666}\u{0668}\u{066B}\u{0661}\u{066B}\u{0662}\u{0660}",
        "\u{FF11}\u{FF19}\u{FF12}.\u{FF11}\u{FF16}\u{FF18}.\u{FF11}.\u{FF12}\u{FF10}",
    ])
    func normalizesWhatNumberPadsType(_ text: String) {
        #expect(parse(text) == host("192.168.1.20"))
    }

    @Test(arguments: ["", "   ", "\n"])
    func reportsEmptyInput(_ text: String) {
        #expect(parse(text) == .failure(.empty))
    }

    @Test(arguments: [
        "192.168.1",
        "192.168.1.256",
        "192.168.1.20.5",
        "tv.local",
        "192.168.1.-1",
        "+192.168.1.20",
        "1234.1.1.1",
        "192..1.20",
        "192.168.1.20:8060",
        "fe80::1::2",
        "fe80::12345",
        "fe80::1%",
        "[fe80::1",
        "gggg::1",
        "fe80::1%en 0/",
        "1:2:3:4:5:6:7:8:9",
        "fe80::+1",
        "fe80::-0",
        "[]",
    ])
    func rejectsMalformedAddresses(_ text: String) {
        #expect(parse(text) == .failure(.invalidFormat))
    }

    @Test(arguments: ["8.8.8.8", "100.64.0.1", "172.32.0.1", "192.169.0.1", "2001:db8::1"])
    func rejectsAddressesOutsideTheLocalNetwork(_ text: String) {
        #expect(parse(text) == .failure(.notLocal))
    }

    @Test(arguments: ["0.0.0.0", "255.255.255.255", "224.0.0.251", "127.0.0.1", "::", "::1", "ff02::1"])
    func rejectsAddressesNoTVCanHave(_ text: String) {
        #expect(parse(text) == .failure(.reserved))
    }

    @Test func acceptsLoopbackOnlyWhenAllowed() {
        #expect(parse("127.0.0.1", loopback: true) == host("127.0.0.1"))
        #expect(parse("::1", loopback: true) == host("::1", .ipv6))
    }

    @Test func acceptsLocalIPv6() {
        #expect(parse("fe80::1") == host("fe80::1", .ipv6))
        #expect(parse("fe80::1%en0") == host("fe80::1%en0", .ipv6))
        #expect(parse("[FD12:3456:789A::1]") == host("fd12:3456:789a::1", .ipv6))
        #expect(parse("fe80:0:0:0:0:0:0:1") == host("fe80:0:0:0:0:0:0:1", .ipv6))
    }

    @Test func readsIPv4MappedAddressesAsIPv4() {
        #expect(parse("::ffff:192.168.1.20") == host("192.168.1.20"))
        #expect(parse("::ffff:8.8.8.8") == .failure(.notLocal))
    }

    @Test func capsTheInputLength() {
        #expect(parse(String(repeating: "1", count: 65)) == .failure(.invalidFormat))
    }

    @Test func theExampleIsAValidAddress() {
        #expect(parse(ManualHostParser.example) == host(ManualHostParser.example))
    }

    /// The manual check sends the parsed address to `DiscoveryService.identify`, which parses it
    /// again with `ManualAddress`.
    @Test(arguments: [
        "192.168.001.020",
        "192,168,1,20",
        "\u{FF11}\u{FF19}\u{FF12}\u{FF0E}\u{FF11}\u{FF16}\u{FF18}\u{FF0E}\u{FF11}\u{FF0E}\u{FF12}\u{FF10}",
        "010.000.000.001",
        "[FD12:3456:789A::1]",
        "fe80::1%en0",
        "::ffff:192.168.1.20",
        "127.0.0.1",
    ])
    func everyAcceptedAddressIsOneDiscoveryAccepts(_ text: String) throws {
        let parsed = try parse(text, loopback: true).get()
        let address = try ManualAddress(parsed.address, allowsLoopback: true)
        #expect(address.host == parsed.address)
        #expect(address.isIPv6 == (parsed.family == .ipv6))
    }

    @Test func readsPaddedPartsAsDecimal() {
        #expect(parse("010.000.000.001") == host("10.0.0.1"))
        #expect(parse("192.168.000.008") == host("192.168.0.8"))
    }
}
