import Foundation
import Testing
import TransportTesting

@testable import Transport

@Suite("X.509 client certificate")
struct X509Tests {
    @Test func buildsTheVectorCertificateByteForByte() throws {
        let vector = try ClientCertificateVector.load()
        let key = try RSAPublicKey(pkcs1DER: vector.publicKeyPKCS1)
        #expect(key.pkcs1DER == vector.publicKeyPKCS1)
        #expect(key.subjectPublicKeyInfoDER == vector.subjectPublicKeyInfo)
        let template = try vector.template()
        #expect(template.tbsCertificateDER == vector.tbsCertificate)
        #expect(template.certificateDER(signature: vector.signature) == vector.certificate)
        #expect(Hashing.sha256(vector.certificate) == vector.certificateSHA256)
        #expect(Hashing.sha256(vector.subjectPublicKeyInfo) == vector.subjectPublicKeyInfoSHA256)
        #expect(PeerCertificate(der: vector.certificate).sha256 == vector.certificateSHA256)
    }

    @Test func readsTheKeyBackOutOfTheCertificate() throws {
        let vector = try ClientCertificateVector.load()
        #expect(try X509.subjectPublicKeyInfo(certificateDER: vector.certificate) == vector.subjectPublicKeyInfo)
        let key = try X509.rsaPublicKey(certificateDER: vector.certificate)
        #expect(try key == RSAPublicKey(pkcs1DER: vector.publicKeyPKCS1))
        #expect(key.exponent == Data([0x01, 0x00, 0x01]))
        #expect(key.modulus.count == 256)
    }

    @Test func readsThePairingVectorKeys() throws {
        let json = try Fixtures.json("shared/protocol-fixtures/androidtv/pairing-secret-vectors.json")
        let vectors = try #require(json["vectors"]?.arrayValue)
        #expect(vectors.count >= 4)
        for vector in vectors {
            let client = try X509.rsaPublicKey(certificateDER: try vector.base64("client_certificate_der_base64"))
            let server = try X509.rsaPublicKey(certificateDER: try vector.base64("server_certificate_der_base64"))
            #expect(try vector.hex("client_modulus_hex") == client.modulus)
            #expect(try vector.hex("client_exponent_hex") == client.exponent)
            #expect(try vector.hex("server_modulus_hex") == server.modulus)
            #expect(try vector.hex("server_exponent_hex") == server.exponent)
        }
    }

    @Test func parsesTheMockTVCertificate() throws {
        let der = try Fixtures.pemCertificate("tools/mock-tvs/androidtv/certs/server-a.cert.pem")
        let json = try Fixtures.json("shared/protocol-fixtures/androidtv/pairing-secret-vectors.json")
        let first = try #require(json["vectors"]?[0])
        #expect(try first.base64("server_certificate_der_base64") == der)
        #expect(try X509.rsaPublicKey(certificateDER: der).modulus == first.hex("server_modulus_hex"))
    }

    @Test func rejectsOtherKeysAndMalformedCertificates() throws {
        let vector = try ClientCertificateVector.load()
        let ecPublicKey = try #require(ASN1ObjectIdentifier("1.2.840.10045.2.1"))
        let ecInfo = DER.sequence([X509.algorithmIdentifier(ecPublicKey), DER.bitString(Data([4, 1, 2]))])
        #expect(throws: DERError.invalidContent) {
            try X509.rsaPublicKey(subjectPublicKeyInfo: ecInfo)
        }
        let padded = DER.sequence([
            X509.algorithmIdentifier(.rsaEncryption), DER.bitString(vector.publicKeyPKCS1, unusedBits: 1),
        ])
        #expect(throws: DERError.invalidContent) {
            try X509.rsaPublicKey(subjectPublicKeyInfo: padded)
        }
        #expect(throws: DERError.trailingData) {
            try X509.rsaPublicKey(certificateDER: vector.certificate + Data([0]))
        }
        #expect(throws: DERError.truncated) {
            try X509.rsaPublicKey(certificateDER: vector.certificate.dropLast())
        }
    }

    @Test func rsaKeysDropLeadingZeros() throws {
        let key = RSAPublicKey(modulus: Data([0, 0, 0xC5]), exponent: Data([0, 1, 0, 1]))
        #expect(key.modulus == Data([0xC5]))
        #expect(key.exponent == Data([1, 0, 1]))
        #expect(Fixtures.hex(key.pkcs1DER) == "3009020200c50203010001")
        #expect(try RSAPublicKey(pkcs1DER: key.pkcs1DER) == key)
    }

    @Test func clientTemplateStartsADayEarlierForTwentyYears() throws {
        let key = try RSAPublicKey(pkcs1DER: ClientCertificateVector.load().publicKeyPKCS1)
        let now = Date(timeIntervalSince1970: 1_767_312_000.75)  // 2026-01-02T00:00:00.75Z
        let template = SelfSignedCertificateTemplate.clientCertificate(commonName: "Telemote", publicKey: key, now: now)
        #expect(template.notBefore == ClientCertificateVector.notBefore)
        #expect(template.notAfter == ClientCertificateVector.notAfter)
        #expect(template.commonName == "Telemote")
        #expect(template.serialNumber.count == 16)
    }

    @Test func leapDaysRollToFebruary28() {
        let start = UTCDateTime(Date(timeIntervalSince1970: 3_476_435_696))  // 2080-02-29T12:34:56Z
        #expect(start.addingYears(20).date == Date(timeIntervalSince1970: 4_107_501_296))  // 2100-02-28
        let leap = UTCDateTime(Date(timeIntervalSince1970: 1_835_395_200))  // 2028-02-29
        #expect(leap.addingYears(20).date == Date(timeIntervalSince1970: 2_466_547_200))  // 2048-02-29
    }

    @Test(arguments: [
        (-631_152_001, "G19491231235959Z"), (-631_152_000, "U500101000000Z"), (0, "U700101000000Z"),
        (2_524_607_999, "U491231235959Z"), (2_524_608_000, "G20500101000000Z"),
    ])
    func certificateTimes(_ seconds: Int, _ expected: String) {
        let tag = expected.hasPrefix("U") ? DER.Tag.utcTime : DER.Tag.generalizedTime
        let encoded = X509.time(Date(timeIntervalSince1970: TimeInterval(seconds)))
        #expect(encoded == DER.element(tag: tag, content: Data(expected.dropFirst().utf8)))
    }

    @Test func commonNamesAreCappedAt64Characters() {
        let key = RSAPublicKey(modulus: Data([0xC5, 0x01]), exponent: Data([0x03]))
        let template = SelfSignedCertificateTemplate.clientCertificate(
            commonName: String(repeating: "é", count: 80),
            publicKey: key
        )
        #expect(template.commonName.count == 64)
    }

    @Test func serialNumbersArePositiveAndRandom() {
        let serials = (0..<64).map { _ in SelfSignedCertificateTemplate.randomSerialNumber() }
        #expect(serials.allSatisfy { $0.count == 16 && $0[0] & 0x80 == 0 })
        #expect(Set(serials).count == serials.count)
    }
}

/// What the Android TV pairing secret needs from certificate parsing: the TV's key exactly as the
/// reference implementations read it, from any certificate a TV may present, and errors, never
/// traps, for anything else.
@Suite("X.509 keys for Android TV pairing")
struct X509PairingKeyTests {
    /// `shared/protocol-fixtures/androidtv/pairing-secret-vectors.json`, field `vectors`.
    static func vectors() throws -> [FixtureJSON] {
        let json = try Fixtures.json("shared/protocol-fixtures/androidtv/pairing-secret-vectors.json")
        return try #require(json["vectors"]?.arrayValue)
    }

    @Test func reproducesThePairingSecrets() throws {
        let vectors = try Self.vectors()
        #expect(vectors.count >= 4)
        for vector in vectors {
            let client = try X509.rsaPublicKey(certificateDER: try vector.base64("client_certificate_der_base64"))
            let server = try X509.rsaPublicKey(certificateDER: try vector.base64("server_certificate_der_base64"))
            let nonce = try vector.hex("nonce_hex")
            let input = client.modulus + client.exponent + server.modulus + server.exponent + nonce
            #expect(try Hashing.sha256(input) == vector.hex("secret_hex"))
        }
    }

    @Test func readsTheOddSizedEdgeKey() throws {
        let vectors = try Self.vectors()
        let edge = try #require(vectors.first { $0["id"]?.stringValue == "edge_2044_bit_modulus_exponent_17" })
        let key = try X509.rsaPublicKey(certificateDER: try edge.base64("server_certificate_der_base64"))
        #expect(key.modulus.count == 256)
        #expect(key.modulus.first.map { $0 < 0x10 } == true)
        #expect(key.exponent == Data([0x11]))
    }

    @Test func readsVersion1Certificates() throws {
        let vector = try ClientCertificateVector.load()
        let parts = try children(vector.certificate)
        try #require(parts.count == 3)
        let fields = try children(parts[0].encoded)
        try #require(fields.first?.tag == DER.Tag.contextSpecific(0))
        let tbs = DER.sequence(fields.dropFirst().map(\.encoded))
        let version1 = DER.sequence([tbs, parts[1].encoded, parts[2].encoded])
        #expect(try X509.rsaPublicKey(certificateDER: version1) == RSAPublicKey(pkcs1DER: vector.publicKeyPKCS1))
    }

    @Test func dropsEveryLeadingZeroOfBERStyleIntegers() throws {
        let vector = try ClientCertificateVector.load()
        let key = try RSAPublicKey(pkcs1DER: vector.publicKeyPKCS1)
        let exponent = Data([0, 0]) + key.exponent
        let padded = DER.sequence([
            DER.element(tag: DER.Tag.integer, content: Data([0, 0, 0]) + key.modulus),
            Data([DER.Tag.integer, 0x81, UInt8(exponent.count)]) + exponent,
        ])
        #expect(try RSAPublicKey(pkcs1DER: padded) == key)
        let parts = try children(vector.certificate)
        try #require(parts.count == 3)
        var fields = try children(parts[0].encoded).map(\.encoded)
        try #require(fields.count >= 7)
        fields[6] = DER.sequence([X509.algorithmIdentifier(.rsaEncryption), DER.bitString(padded)])
        let certificate = DER.sequence([DER.sequence(fields), parts[1].encoded, parts[2].encoded])
        #expect(try X509.rsaPublicKey(certificateDER: certificate) == key)
    }

    @Test func acceptsNonMinimalLengths() throws {
        let vector = try ClientCertificateVector.load()
        var content = Data()
        for part in try children(vector.certificate) {
            content.append(part.encoded)
        }
        var certificate = Data([DER.Tag.sequence, 0x84])
        certificate.append(contentsOf: [24, 16, 8, 0].map { UInt8(truncatingIfNeeded: content.count >> $0) })
        certificate.append(content)
        #expect(try X509.rsaPublicKey(certificateDER: certificate) == RSAPublicKey(pkcs1DER: vector.publicKeyPKCS1))
    }

    @Test func rejectsZeroKeyNumbers() {
        let zeroModulus = DER.sequence([DER.unsignedInteger(Data()), DER.unsignedInteger(Data([1, 0, 1]))])
        #expect(throws: DERError.invalidContent) {
            try RSAPublicKey(pkcs1DER: zeroModulus)
        }
        let zeroExponent = DER.sequence([DER.unsignedInteger(Data([0xC5])), DER.integer(0)])
        #expect(throws: DERError.invalidContent) {
            try RSAPublicKey(pkcs1DER: zeroExponent)
        }
    }

    @Test func survivesTruncatedAndMutatedCertificates() throws {
        let edge = try #require(try Self.vectors().last)
        let certificates = [
            try ClientCertificateVector.load().certificate,
            try edge.base64("server_certificate_der_base64"),
        ]
        let replacements: [UInt8] = [0x00, 0x7F, 0x80, 0xFF]
        for certificate in certificates {
            for count in 0..<certificate.count {
                #expect(throws: DERError.self) {
                    try X509.rsaPublicKey(certificateDER: certificate.prefix(count))
                }
            }
            for index in certificate.indices {
                for value in replacements {
                    var mutated = certificate
                    mutated[index] = value
                    do {
                        _ = try X509.rsaPublicKey(certificateDER: mutated)
                    } catch {
                        #expect(error is DERError)
                    }
                }
            }
        }
    }

    /// The elements inside the one constructed element that `der` holds.
    private func children(_ der: Data) throws -> [DERReader.Element] {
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
