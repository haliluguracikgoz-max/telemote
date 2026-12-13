import Foundation
import RemoteCore
import Testing

@testable import Transport

@Suite("Host addresses")
struct HostAddressTests {
    @Test(arguments: [
        "10.0.0.5", "172.16.0.1", "172.31.255.254", "192.168.1.20", "169.254.10.1", "127.0.0.1",
        "fe80::1", "fe80::1%en0", "[fe80::abcd]", "fd12:3456:789a::1", "::1", "::ffff:192.168.0.10",
    ])
    func privateLiteralsAllowTOFU(_ host: String) {
        #expect(HostAddress.isPrivateLiteral(host))
    }

    @Test(arguments: [
        "8.8.8.8", "172.32.0.1", "172.15.255.255", "100.64.0.1", "192.169.0.1", "2001:4860:4860::8888",
        "::ffff:8.8.8.8", "samsung.local", "localhost", "", "192.168.1", "192.168.1.256", "192.168.01.1",
        "1:2:3:4:5:6:7:8:9", "fe80:::1", "::", "gggg::1",
    ])
    func everythingElseRefusesTOFU(_ host: String) {
        #expect(!HostAddress.isPrivateLiteral(host))
    }

    @Test func parsesIPv6Forms() {
        #expect(HostAddress.ipv6Bytes("::1") == [UInt8](repeating: 0, count: 15) + [1])
        #expect(HostAddress.ipv6Bytes("1:2:3:4:5:6:7:8")?.count == 16)
        #expect(HostAddress.ipv6Bytes("::ffff:10.0.0.1")?.suffix(4) == [10, 0, 0, 1])
        #expect(HostAddress.ipv6Bytes("1::2::3") == nil)
        #expect(HostAddress.ipv6Bytes("12345::1") == nil)
        let uppercase = HostAddress.ipv6Bytes("FE80::ABCD")
        #expect(uppercase?.prefix(2) == [0xFE, 0x80])
        #expect(uppercase?.suffix(2) == [0xAB, 0xCD])
    }

    /// A group is 1 to 4 ASCII hex digits, nothing else: no sign, no whitespace, no fifth digit.
    @Test(arguments: [
        "fe80::+1", "fe80::-1", "fe80::-0", "fe80:: 1", "fe80::1 ", "fe80::12345", "+fe8::1",
        "1:2:3:4:5:6:7:+8", "[fe80::+1]", "fe80::+1%en0", "fe80::\u{FF11}",
    ])
    func rejectsGroupsThatAreNotOneToFourHexDigits(_ host: String) {
        #expect(HostAddress.ipv6Bytes(host) == nil)
        #expect(!HostAddress.isPrivateLiteral(host))
    }
}

@Suite("Trust on first use")
struct TrustTests {
    let fingerprint = Data(repeating: 0xAB, count: 32)
    let other = Data(repeating: 0xCD, count: 32)

    @Test func firstUsePinsTheCertificate() {
        let decision = ServerTrust.trustOnFirstUse(pinnedSHA256: nil).evaluate(
            host: "192.168.1.20",
            presentedSHA256: fingerprint
        )
        #expect(decision == .trustAndPin(fingerprint))
    }

    @Test func matchingPinIsTrusted() {
        let trust = ServerTrust.trustOnFirstUse(pinnedSHA256: fingerprint)
        #expect(trust.evaluate(host: "192.168.1.20", presentedSHA256: fingerprint) == .trust)
    }

    @Test func changedCertificateIsRejected() {
        let trust = ServerTrust.trustOnFirstUse(pinnedSHA256: fingerprint)
        #expect(trust.evaluate(host: "192.168.1.20", presentedSHA256: other) == .reject(.certificateChanged))
    }

    @Test func publicHostsNeverGetTOFU() {
        let trust = ServerTrust.trustOnFirstUse(pinnedSHA256: nil)
        #expect(trust.evaluate(host: "8.8.8.8", presentedSHA256: fingerprint) == .reject(.untrustedHost))
        #expect(trust.evaluate(host: "tv.example.com", presentedSHA256: fingerprint) == .reject(.untrustedHost))
    }
}

@Suite("Wake-on-LAN")
struct WakeOnLANTests {
    @Test func magicPacketLayout() throws {
        let mac = try #require(MACAddress("01:23:45:67:89:ab"))
        let packet = WakeOnLAN.magicPacket(for: mac)
        #expect(packet.count == 102)
        #expect(packet.prefix(6).allSatisfy { $0 == 0xFF })
        #expect(Array(packet.suffix(6)) == mac.bytes)
    }
}
