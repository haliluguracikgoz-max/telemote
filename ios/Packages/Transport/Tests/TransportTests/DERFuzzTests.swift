import Foundation
import Testing

@testable import Transport

// Fuzz tests for the parsers of what a TV presents: its certificate (TOFU pins it; Android TV
// pairing hashes its RSA key). Random, truncated, edited and oversized input either throws a
// `DERError` or parses to something sound, and never traps or hangs. Seeded: a failing case
// repeats exactly, and each message names the case.

@Suite("Fuzzing DER, certificates and keys")
struct DERFuzzTests {
    /// Random bytes and random runs of elements: every read throws a `DERError` and leaves the
    /// reader in place, or returns the next element from the front of the input.
    @Test func readerWalksRandomInputSafely() {
        var fuzzer = Fuzzer(seed: 0x4445_5231)
        for index in 0..<3_000 {
            let count = fuzzer.int(0...512)
            let input = fuzzer.int(0...1) == 0 ? fuzzer.data(count: count) : Self.elementRun(&fuzzer)
            Self.checkWalk(input, case: index)
        }
    }

    /// Edited certificates (Telemote's and four TVs') parse to a sound key or throw a `DERError`.
    @Test func editedCertificatesParseSoundlyOrThrow() throws {
        let seeds = try Self.certificates()
        var fuzzer = Fuzzer(seed: 0x5835_3039)
        var parsed = 0
        for index in 0..<3_000 {
            let seed = fuzzer.pick(seeds)
            let donor = fuzzer.pick(seeds)
            let input = fuzzer.mutate(seed, donor: donor)
            do {
                let key = try X509.rsaPublicKey(certificateDER: input)
                Self.checkSound(key, case: index)
                parsed += 1
            } catch {
                #expect(error is DERError, "case \(index): \(error)")
            }
            if let info = try? X509.subjectPublicKeyInfo(certificateDER: input) {
                var reader = DERReader(info)
                let element = try? reader.next()
                #expect(element != nil && reader.isAtEnd, "case \(index)")
            }
        }
        #expect(parsed > 30, "only \(parsed) edited certificates parsed: the edits miss the parser")
    }

    /// Oversized input: a length claiming 4 GiB fails at once, 3 MiB of content is read whole, a
    /// megabyte of trailing bytes is refused, and a certificate with a 2 MiB name still parses.
    @Test func oversizedInputIsReadOrRefused() throws {
        var lying = DERReader(Data([0x04, 0x84, 0xFF, 0xFF, 0xFF, 0xFF, 0x00, 0x01]))
        #expect(throws: DERError.truncated) {
            try lying.next()
        }
        let content = Data(repeating: 0xA5, count: 3 << 20)
        var large = DERReader(DER.octetString(content))
        #expect(try large.next().content == content)
        let certificate = try ClientCertificateVector.load().certificate
        let key = try X509.rsaPublicKey(certificateDER: certificate)
        #expect(throws: DERError.trailingData) {
            try X509.rsaPublicKey(certificateDER: certificate + Data(count: 1 << 20))
        }
        let parts = try Self.children(of: certificate)
        try #require(parts.count == 3)
        var fields = try Self.children(of: parts[0].encoded).map(\.encoded)
        let issuer = fields.first?.first == DER.Tag.contextSpecific(0) ? 3 : 2  // after the version, if any
        try #require(fields.count > issuer + 3)
        let name = DER.utf8String(String(repeating: "x", count: 2 << 20))
        fields[issuer] = DER.sequence([DER.set([DER.sequence([ASN1ObjectIdentifier.commonName.der, name])])])
        let longNamed = DER.sequence([DER.sequence(fields), parts[1].encoded, parts[2].encoded])
        #expect(try X509.rsaPublicKey(certificateDER: longNamed) == key)
    }

    /// PKCS #1 keys from random INTEGER contents: accepted exactly when both numbers are positive,
    /// with every leading zero octet dropped, and refused with trailing bytes.
    @Test func pkcs1KeysFollowTheIntegerRules() {
        var fuzzer = Fuzzer(seed: 0x504B_4331)
        for index in 0..<3_000 {
            let modulus = Self.integerContent(&fuzzer)
            let exponent = Self.integerContent(&fuzzer)
            var der = DER.sequence([
                DER.element(tag: DER.Tag.integer, content: modulus),
                DER.element(tag: DER.Tag.integer, content: exponent),
            ])
            let trailing = fuzzer.int(0...9) == 0
            if trailing {
                der.append(fuzzer.byte())
            }
            let expected = trailing ? nil : Self.expectedKey(modulus: modulus, exponent: exponent)
            #expect((try? RSAPublicKey(pkcs1DER: der)) == expected, "case \(index)")
        }
    }

    /// Object identifiers from random arcs (some at the edge of `UInt64`) encode without trapping,
    /// read back as one element, and survive a round trip through dotted text; random text parses
    /// only when it is digits and dots.
    @Test func objectIdentifiersEncodeAndRoundTrip() {
        let edges: [UInt64] = [0, 1, 2, 39, 40, 79, 80, 127, 128, UInt64.max - 80, UInt64.max - 79, UInt64.max]
        let alphabet = Array("0123456789.-+ x")
        var fuzzer = Fuzzer(seed: 0x4F49_4431)
        var built = 0
        for index in 0..<2_000 {
            var arcs: [UInt64] = []
            for _ in 0..<fuzzer.int(0...6) {
                arcs.append(fuzzer.int(0...1) == 0 ? fuzzer.pick(edges) : fuzzer.uint64())
            }
            if !arcs.isEmpty, fuzzer.int(0...1) == 0 {
                arcs[0] = UInt64(fuzzer.int(0...2))
            }
            if let identifier = ASN1ObjectIdentifier(arcs: arcs) {
                var reader = DERReader(identifier.der)
                let element = try? reader.read(DER.Tag.objectIdentifier)
                #expect(element != nil && reader.isAtEnd, "case \(index)")
                #expect(ASN1ObjectIdentifier(identifier.description) == identifier, "case \(index)")
                built += 1
            }
            let text = fuzzer.string(from: alphabet, maxCount: 24)
            if let parsed = ASN1ObjectIdentifier(text) {
                #expect(text.allSatisfy { $0 == "." || $0.isNumber }, "case \(index): \(text)")
                #expect(ASN1ObjectIdentifier(parsed.description) == parsed, "case \(index): \(text)")
            }
        }
        #expect(built > 100, "only \(built) identifiers: the arcs miss the rules")
    }

    /// Reads `input` element by element and checks every step.
    static func checkWalk(_ input: Data, case index: Int) {
        var reader = DERReader(input)
        var consumed = Data()
        while !reader.isAtEnd {
            let tag = reader.nextTag
            do {
                let element = try reader.next()
                #expect(element.encoded.count >= 2 && element.encoded.first == element.tag, "case \(index)")
                #expect(element.encoded.suffix(element.content.count) == element.content, "case \(index)")
                if let magnitude = element.unsignedIntegerMagnitude {
                    #expect(magnitude == Data([0]) || magnitude.first != 0, "case \(index)")
                }
                consumed.append(element.encoded)
            } catch {
                #expect(error is DERError, "case \(index): \(error)")
                #expect(reader.nextTag == tag, "case \(index): a failed read moved the reader")
                #expect(throws: error as? DERError ?? .invalidContent, "case \(index)") {
                    try reader.next()
                }
                break
            }
        }
        #expect(input.starts(with: consumed), "case \(index)")
    }

    /// Elements back to back with common tags and short, long, non-minimal, oversized or wrong
    /// lengths, so that reads get past the first element.
    static func elementRun(_ fuzzer: inout Fuzzer) -> Data {
        let tags: [UInt8] = [0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x0C, 0x30, 0x31, 0xA0, 0xA3, 0x1F, 0x00, 0xFF]
        var run = Data()
        for _ in 0..<fuzzer.int(1...6) {
            run.append(fuzzer.pick(tags))
            let count = fuzzer.int(0...40)
            let content = fuzzer.data(count: count)
            let declared = max(0, count + fuzzer.int(-2...2))
            let octets = fuzzer.int(0...5)
            run.append(Self.lengthOctets(declared, octets: octets))
            run.append(content)
        }
        return run
    }

    /// `length` in the short form (`octets` 0; wrong from 128 up) or in the long form with `octets`
    /// octets: non-minimal when more than needed, unsupported above four.
    static func lengthOctets(_ length: Int, octets: Int) -> Data {
        guard octets > 0 else { return Data([UInt8(length & 0x7F)]) }
        var data = Data([0x80 | UInt8(octets)])
        for shift in stride(from: (octets - 1) * 8, through: 0, by: -8) {
            data.append(UInt8(truncatingIfNeeded: length >> shift))
        }
        return data
    }

    /// A parsed key has no leading zero octet, neither number is zero, and it survives a round
    /// trip through PKCS #1.
    static func checkSound(_ key: RSAPublicKey, case index: Int) {
        #expect((key.modulus.first ?? 0) != 0 && (key.exponent.first ?? 0) != 0, "case \(index)")
        #expect((try? RSAPublicKey(pkcs1DER: key.pkcs1DER)) == key, "case \(index)")
    }

    /// INTEGER contents: empty, zero, negative, with extra leading zero octets, or plain.
    static func integerContent(_ fuzzer: inout Fuzzer) -> Data {
        let count = fuzzer.int(0...6)
        var content = fuzzer.data(count: count)
        if fuzzer.int(0...2) == 0 {
            let zeros = fuzzer.int(1...3)
            content.insert(contentsOf: Data(count: zeros), at: 0)
        }
        return content
    }

    /// The key `RSAPublicKey(pkcs1DER:)` must return for these INTEGER contents, or nil.
    static func expectedKey(modulus: Data, exponent: Data) -> RSAPublicKey? {
        guard let modulus = positiveMagnitude(modulus), let exponent = positiveMagnitude(exponent) else { return nil }
        return RSAPublicKey(modulus: modulus, exponent: exponent)
    }

    /// The magnitude of a positive INTEGER's content; nil for empty, negative and zero.
    static func positiveMagnitude(_ content: Data) -> Data? {
        guard let first = content.first, first & 0x80 == 0 else { return nil }
        let magnitude = content.drop(while: { $0 == 0 })
        return magnitude.isEmpty ? nil : Data(magnitude)
    }

    /// Telemote's client certificate and the four TV certificates from the Android TV fixtures.
    static func certificates() throws -> [Data] {
        var certificates = [try ClientCertificateVector.load().certificate]
        for vector in try X509PairingKeyTests.vectors() {
            certificates.append(try vector.base64("server_certificate_der_base64"))
        }
        return certificates
    }

    /// The elements inside the one constructed element that `der` holds.
    static func children(of der: Data) throws -> [DERReader.Element] {
        var outer = DERReader(der)
        var inner = try outer.readConstructed()
        try outer.finish()
        var elements: [DERReader.Element] = []
        while !inner.isAtEnd {
            elements.append(try inner.next())
        }
        return elements
    }
}
