import Foundation
import Testing
import TransportTesting

@testable import Transport

@Suite("SHA-256")
struct HashingTests {
    @Test(arguments: [
        ("", "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        ("abc", "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"),
        (
            "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq",
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1"
        ),
    ])
    func nistVectors(_ text: String, _ hex: String) {
        #expect(Fixtures.hex(Hashing.sha256(Data(text.utf8))) == hex)
        #expect(Fixtures.hex(PortableSHA256.hash(Data(text.utf8))) == hex)
    }

    @Test(arguments: [
        (55, "9f4390f8d30c2dd92ec9f095b65e2b9ae9b0a925a5258e241c9f1e910f734318"),
        (56, "b35439a4ac6f0948b6d6f9e3c6af0f5f590ce20f1bde7090ef7970686ec6738a"),
        (63, "7d3e74a05d7db15bce4ad9ec0658ea98e3f06eeecf16b4c6fff2da457ddc2f34"),
        (64, "ffe054fe7ae0cb6dc65c3af9b61d5209f439851db43d0ba5997337df154668eb"),
        (1_000_000, "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0"),
    ])
    func paddingBoundaries(_ count: Int, _ hex: String) {
        let data = Data(repeating: UInt8(ascii: "a"), count: count)
        #expect(Fixtures.hex(PortableSHA256.hash(data)) == hex)
        #expect(Fixtures.hex(Hashing.sha256(data)) == hex)
    }

    @Test func multiBlockInput() {
        let data = Data((0..<768).map { UInt8(truncatingIfNeeded: $0) })
        let expected = "f3a25aa93aa2fbba28d79260535bbd6a5eb0fc1c24a8b0f04e12b484c1dfe363"
        #expect(Fixtures.hex(PortableSHA256.hash(data)) == expected)
        #expect(Fixtures.hex(Hashing.sha256(data)) == expected)
    }

    @Test func peerCertificatesCarryTheirFingerprint() {
        let der = Data("certificate".utf8)
        let certificate = PeerCertificate(der: der)
        #expect(certificate.der == der)
        #expect(certificate.sha256 == Hashing.sha256(der))
        #expect(certificate.sha256.count == 32)
    }

    @Test func portableMatchesThePlatformDigest() {
        var generator = SystemRandomNumberGenerator()
        for count in [0, 1, 55, 56, 57, 63, 64, 65, 119, 120, 128, 1_000] {
            let data = Data((0..<count).map { _ in UInt8.random(in: 0...255, using: &generator) })
            #expect(PortableSHA256.hash(data) == Hashing.sha256(data))
        }
    }
}
