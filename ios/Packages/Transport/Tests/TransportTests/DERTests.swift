import Foundation
import Testing
import TransportTesting

@testable import Transport

@Suite("DER encoding")
struct DEREncodingTests {
    @Test(arguments: [
        (0, "020100"), (127, "02017f"), (128, "02020080"), (256, "02020100"), (-1, "0201ff"),
        (-128, "020180"), (-129, "0202ff7f"), (2, "020102"), (65_537, "0203010001"),
    ])
    func integers(_ value: Int, _ hex: String) {
        #expect(Fixtures.hex(DER.integer(value)) == hex)
    }

    @Test func unsignedIntegersStayPositive() throws {
        #expect(Fixtures.hex(DER.unsignedInteger(Data())) == "020100")
        #expect(Fixtures.hex(DER.unsignedInteger(Data([0, 0, 0x7F]))) == "02017f")
        #expect(Fixtures.hex(DER.unsignedInteger(Data([0x80]))) == "02020080")
        #expect(Fixtures.hex(DER.unsignedInteger(Data([0x00, 0xFF, 0x01]))) == "020300ff01")
    }

    @Test(arguments: [(0, "00"), (127, "7f"), (128, "8180"), (255, "81ff"), (256, "820100"), (65_536, "83010000")])
    func lengths(_ count: Int, _ hex: String) {
        #expect(Fixtures.hex(DER.length(of: count)) == hex)
    }

    @Test func elementsAndStrings() {
        #expect(Fixtures.hex(DER.null) == "0500")
        #expect(Fixtures.hex(DER.boolean(true)) == "0101ff")
        #expect(Fixtures.hex(DER.octetString(Data([1, 2]))) == "04020102")
        #expect(Fixtures.hex(DER.bitString(Data([0xAB]))) == "030200ab")
        #expect(Fixtures.hex(DER.utf8String("Tv")) == "0c025476")
        #expect(Fixtures.hex(DER.explicit(0, wrapping: DER.integer(2))) == "a003020102")
        #expect(Fixtures.hex(DER.sequence([DER.null, DER.boolean(false)])) == "30050500010100")
        let long = DER.octetString(Data(repeating: 7, count: 200))
        #expect(long.prefix(3) == Data([0x04, 0x81, 0xC8]))
        #expect(long.count == 203)
    }

    @Test func setsAreSortedForDER() {
        let set = DER.set([DER.integer(3), DER.integer(1), DER.boolean(true)])
        #expect(Fixtures.hex(set) == "3109" + "0101ff" + "020101" + "020103")
    }

    @Test func objectIdentifiers() throws {
        #expect(Fixtures.hex(ASN1ObjectIdentifier.rsaEncryption.der) == "06092a864886f70d010101")
        #expect(Fixtures.hex(ASN1ObjectIdentifier.sha256WithRSAEncryption.der) == "06092a864886f70d01010b")
        #expect(Fixtures.hex(ASN1ObjectIdentifier.commonName.der) == "0603550403")
        let parsed = try #require(ASN1ObjectIdentifier("1.2.840.113549.1.1.11"))
        #expect(parsed == .sha256WithRSAEncryption)
        #expect(parsed.description == "1.2.840.113549.1.1.11")
        #expect(Fixtures.hex(try #require(ASN1ObjectIdentifier("2.999.3")).der) == "0603883703")
    }

    @Test(arguments: ["", "1", "3.1", "1.40", "1..2", "1.2.", "a.b", "1.-2", "1.2.99999999999999999999999"])
    func invalidObjectIdentifiers(_ text: String) {
        #expect(ASN1ObjectIdentifier(text) == nil)
    }
}

@Suite("DER reader")
struct DERReaderTests {
    @Test func readsNestedElements() throws {
        let encoded = DER.sequence([DER.integer(5), DER.utf8String("x"), DER.explicit(1, wrapping: DER.null)])
        var outer = DERReader(encoded)
        var inner = try outer.readConstructed()
        try outer.finish()
        #expect(try inner.read(DER.Tag.integer).content == Data([5]))
        #expect(try inner.readIfPresent(DER.Tag.integer) == nil)
        #expect(try inner.read(DER.Tag.utf8String).content == Data("x".utf8))
        let tagged = try #require(try inner.readIfPresent(DER.Tag.contextSpecific(1)))
        #expect(tagged.encoded == Data([0xA1, 0x02, 0x05, 0x00]))
        #expect(inner.isAtEnd)
        try inner.finish()
    }

    @Test func acceptsLongFormLengths() throws {
        var reader = DERReader(Data([0x04, 0x81, 0x01, 0xAA]))
        #expect(try reader.next().content == Data([0xAA]))
    }

    @Test(arguments: [
        ("", DERError.truncated),
        ("02", DERError.truncated),
        ("0203 0100", DERError.truncated),
        ("0482 01", DERError.truncated),
        ("0484 ffffffff 00", DERError.truncated),
        ("0480 0000", DERError.indefiniteLength),
        ("0485 0000000001 00", DERError.unsupported),
        ("1f01 00", DERError.unsupported),
    ])
    func rejectsMalformedInput(_ hex: String, _ error: DERError) throws {
        let input = try Fixtures.bytes(hex: hex)
        var reader = DERReader(input)
        #expect(throws: error) {
            try reader.next()
        }
        #expect(reader.nextTag == input.first)  // a failed read does not move the reader
    }

    @Test func checksTagsAndTrailingData() throws {
        var reader = DERReader(try Fixtures.bytes(hex: "020101 0500"))
        #expect(throws: DERError.unexpectedTag(expected: DER.Tag.sequence, found: DER.Tag.integer)) {
            try reader.readConstructed()
        }
        #expect(throws: DERError.trailingData) {
            try reader.finish()
        }
    }

    @Test func unsignedIntegerMagnitudes() throws {
        var reader = DERReader(try Fixtures.bytes(hex: "020100 02020080 0201ff 0101ff"))
        #expect(try reader.next().unsignedIntegerMagnitude == Data([0]))
        #expect(try reader.next().unsignedIntegerMagnitude == Data([0x80]))
        #expect(try reader.next().unsignedIntegerMagnitude == nil)
        #expect(try reader.next().unsignedIntegerMagnitude == nil)
    }

    @Test func survivesRandomInput() {
        var generator = SystemRandomNumberGenerator()
        for _ in 0..<2_000 {
            let count = Int.random(in: 0...64, using: &generator)
            let bytes = Data((0..<count).map { _ in UInt8.random(in: 0...255, using: &generator) })
            var reader = DERReader(bytes)
            var steps = 0
            while !reader.isAtEnd, steps < 100, (try? reader.next()) != nil {
                steps += 1
            }
            _ = try? X509.rsaPublicKey(certificateDER: bytes)
            _ = try? RSAPublicKey(pkcs1DER: bytes)
        }
    }
}
