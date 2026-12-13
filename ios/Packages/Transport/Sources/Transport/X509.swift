import Foundation

/// An RSA public key: big-endian modulus and exponent without leading zero octets (the form the
/// Android TV pairing secret hashes).
public struct RSAPublicKey: Hashable, Sendable {
    public var modulus: Data
    public var exponent: Data

    public init(modulus: Data, exponent: Data) {
        self.modulus = Data(modulus.drop(while: { $0 == 0 }))
        self.exponent = Data(exponent.drop(while: { $0 == 0 }))
    }

    /// Parses PKCS #1 `RSAPublicKey` DER, the form `SecKeyCopyExternalRepresentation` returns for a
    /// public RSA key. Extra leading zero octets (BER-style integers) are dropped like the sign
    /// octet; a zero, negative or missing modulus or exponent throws `DERError.invalidContent`.
    public init(pkcs1DER: Data) throws {
        var outer = DERReader(pkcs1DER)
        var key = try outer.readConstructed()
        try outer.finish()
        let modulus = try key.read(DER.Tag.integer).unsignedIntegerMagnitude
        let exponent = try key.read(DER.Tag.integer).unsignedIntegerMagnitude
        try key.finish()
        guard let modulus, let exponent, modulus != Data([0]), exponent != Data([0]) else {
            throw DERError.invalidContent
        }
        self.init(modulus: modulus, exponent: exponent)
    }

    /// PKCS #1 `RSAPublicKey` DER.
    public var pkcs1DER: Data {
        DER.sequence([DER.unsignedInteger(modulus), DER.unsignedInteger(exponent)])
    }

    /// `SubjectPublicKeyInfo` DER: rsaEncryption with NULL parameters around the PKCS #1 key.
    public var subjectPublicKeyInfoDER: Data {
        DER.sequence([X509.algorithmIdentifier(.rsaEncryption), DER.bitString(pkcs1DER)])
    }
}

/// X.509 helpers: Telemote's self-signed client certificate and reading RSA keys out of certificates.
public enum X509 {
    /// An AlgorithmIdentifier with NULL parameters.
    public static func algorithmIdentifier(_ algorithm: ASN1ObjectIdentifier) -> Data {
        DER.sequence([algorithm.der, DER.null])
    }

    /// A Name with one attribute: CN=`commonName` as a UTF8String.
    public static func name(commonName: String) -> Data {
        let attribute = DER.sequence([ASN1ObjectIdentifier.commonName.der, DER.utf8String(commonName)])
        return DER.sequence([DER.set([attribute])])
    }

    /// A certificate time in whole UTC seconds: UTCTime for the years 1950...2049, GeneralizedTime
    /// otherwise (RFC 5280, 4.1.2.5).
    public static func time(_ date: Date) -> Data {
        let utc = UTCDateTime(date)
        let rest = [utc.month, utc.day, utc.hour, utc.minute, utc.second].map(twoDigits).joined() + "Z"
        guard (1950...2049).contains(utc.year) else {
            let year = String(repeating: "0", count: max(0, 4 - String(utc.year).count)) + String(utc.year)
            return DER.element(tag: DER.Tag.generalizedTime, content: Data((year + rest).utf8))
        }
        return DER.element(tag: DER.Tag.utcTime, content: Data((twoDigits(utc.year % 100) + rest).utf8))
    }

    /// The `SubjectPublicKeyInfo` DER of a certificate: X.509 v1 (no version field) or later, with
    /// short or long (also non-minimal) lengths. Throws `DERError` for malformed or truncated input
    /// and for bytes after the certificate; it never traps.
    public static func subjectPublicKeyInfo(certificateDER: Data) throws -> Data {
        var outer = DERReader(certificateDER)
        var certificate = try outer.readConstructed()
        try outer.finish()
        var tbs = try certificate.readConstructed()
        _ = try tbs.readIfPresent(DER.Tag.contextSpecific(0))  // version
        _ = try tbs.read(DER.Tag.integer)  // serialNumber
        _ = try tbs.read(DER.Tag.sequence)  // signature
        _ = try tbs.read(DER.Tag.sequence)  // issuer
        _ = try tbs.read(DER.Tag.sequence)  // validity
        _ = try tbs.read(DER.Tag.sequence)  // subject
        return try tbs.read(DER.Tag.sequence).encoded
    }

    /// The RSA public key of a certificate (for example the TV's, for the Android TV pairing secret):
    /// modulus and exponent as minimal unsigned big-endian bytes, every leading zero octet dropped.
    /// Throws `DERError` for malformed certificates and for other key types.
    public static func rsaPublicKey(certificateDER: Data) throws -> RSAPublicKey {
        try rsaPublicKey(subjectPublicKeyInfo: subjectPublicKeyInfo(certificateDER: certificateDER))
    }

    /// The RSA public key in a `SubjectPublicKeyInfo`. Throws for other key types.
    public static func rsaPublicKey(subjectPublicKeyInfo: Data) throws -> RSAPublicKey {
        var outer = DERReader(subjectPublicKeyInfo)
        var info = try outer.readConstructed()
        try outer.finish()
        var algorithm = try info.readConstructed()
        let identifier = try algorithm.read(DER.Tag.objectIdentifier)
        guard identifier.encoded == ASN1ObjectIdentifier.rsaEncryption.der else { throw DERError.invalidContent }
        let key = try info.read(DER.Tag.bitString).content
        guard key.first == 0 else { throw DERError.invalidContent }
        return try RSAPublicKey(pkcs1DER: key.dropFirst())
    }

    private static func twoDigits(_ value: Int) -> String {
        value < 10 ? "0\(value)" : "\(value)"
    }
}

/// The fields of a self-signed client certificate, to the profile Android TV Remote v2 expects
/// (`shared/protocol-fixtures/androidtv/client-certificate-vector.json`): X.509 v3, a positive serial
/// number, sha256WithRSAEncryption, CN only, issuer = subject, no extensions.
public struct SelfSignedCertificateTemplate: Hashable, Sendable {
    public var commonName: String
    /// The big-endian serial number, encoded as a positive INTEGER.
    public var serialNumber: Data
    public var notBefore: Date
    public var notAfter: Date
    public var publicKey: RSAPublicKey

    public init(commonName: String, serialNumber: Data, notBefore: Date, notAfter: Date, publicKey: RSAPublicKey) {
        self.commonName = commonName
        self.serialNumber = serialNumber
        self.notBefore = notBefore
        self.notAfter = notAfter
        self.publicKey = publicKey
    }

    /// Telemote's client certificate for `publicKey`: CN `commonName` (at most 64 characters), a
    /// random 128-bit serial number with the top bit cleared, valid from one day before `now` (whole
    /// seconds) for 20 years.
    public static func clientCertificate(commonName: String, publicKey: RSAPublicKey, now: Date = Date()) -> Self {
        let start = UTCDateTime(now.addingTimeInterval(-86_400))
        return SelfSignedCertificateTemplate(
            commonName: String(commonName.prefix(64)),
            serialNumber: randomSerialNumber(),
            notBefore: start.date,
            notAfter: start.addingYears(20).date,
            publicKey: publicKey
        )
    }

    /// 16 random bytes (system random number generator) with the top bit cleared: a positive INTEGER
    /// that is never zero.
    public static func randomSerialNumber() -> Data {
        var octets = (0..<16).map { _ in UInt8.random(in: 0...255) }
        octets[0] &= 0x7F
        if octets.allSatisfy({ $0 == 0 }) {
            octets[15] = 1
        }
        return Data(octets)
    }

    /// The DER `TBSCertificate`: the bytes to sign with RSASSA-PKCS1-v1_5 and SHA-256.
    public var tbsCertificateDER: Data {
        let name = X509.name(commonName: commonName)
        return DER.sequence([
            DER.explicit(0, wrapping: DER.integer(2)),
            DER.unsignedInteger(serialNumber),
            X509.algorithmIdentifier(.sha256WithRSAEncryption),
            name,
            DER.sequence([X509.time(notBefore), X509.time(notAfter)]),
            name,
            publicKey.subjectPublicKeyInfoDER,
        ])
    }

    /// The certificate DER, with `signature` computed over `tbsCertificateDER`.
    public func certificateDER(signature: Data) -> Data {
        DER.sequence([
            tbsCertificateDER,
            X509.algorithmIdentifier(.sha256WithRSAEncryption),
            DER.bitString(signature),
        ])
    }
}

/// Why a client identity could not be created, found or deleted.
public enum ClientIdentityError: Error, Hashable, Sendable {
    /// Labels must be 1...128 printable characters.
    case invalidLabel
    case keyGenerationFailed
    case signingFailed
    case invalidCertificate
    /// A Keychain call failed with this `OSStatus`.
    case keychain(status: Int32)
}

/// A UTC calendar date and time in whole seconds, computed without Calendar or time zones (civil
/// date algorithms by Howard Hinnant), so certificates are identical on every platform.
struct UTCDateTime: Hashable, Sendable {
    var year: Int
    var month: Int
    var day: Int
    var hour: Int
    var minute: Int
    var second: Int

    init(_ date: Date) {
        let seconds = Int(date.timeIntervalSince1970.rounded(.down))
        let days = seconds >= 0 ? seconds / 86_400 : -((-seconds + 86_399) / 86_400)
        let secondOfDay = seconds - days * 86_400
        let civil = Self.civil(fromDays: days)
        year = civil.year
        month = civil.month
        day = civil.day
        hour = secondOfDay / 3_600
        minute = secondOfDay % 3_600 / 60
        second = secondOfDay % 60
    }

    var date: Date {
        let days = Self.days(year: year, month: month, day: day)
        return Date(timeIntervalSince1970: TimeInterval(days * 86_400 + hour * 3_600 + minute * 60 + second))
    }

    /// The same date and time `years` later; February 29 becomes February 28 in a common year.
    func addingYears(_ years: Int) -> UTCDateTime {
        var result = self
        result.year += years
        if result.month == 2, result.day == 29, !Self.isLeapYear(result.year) {
            result.day = 28
        }
        return result
    }

    private static func isLeapYear(_ year: Int) -> Bool {
        year.isMultiple(of: 4) && (!year.isMultiple(of: 100) || year.isMultiple(of: 400))
    }

    /// Days since 1970-01-01 for a proleptic Gregorian date.
    private static func days(year: Int, month: Int, day: Int) -> Int {
        let shiftedYear = month <= 2 ? year - 1 : year
        let era = (shiftedYear >= 0 ? shiftedYear : shiftedYear - 399) / 400
        let yearOfEra = shiftedYear - era * 400
        let dayOfYear = (153 * (month > 2 ? month - 3 : month + 9) + 2) / 5 + day - 1
        let dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
        return era * 146_097 + dayOfEra - 719_468
    }

    /// The proleptic Gregorian date `days` after 1970-01-01.
    private static func civil(fromDays days: Int) -> UTCDateTime.Day {
        let shifted = days + 719_468
        let era = (shifted >= 0 ? shifted : shifted - 146_096) / 146_097
        let dayOfEra = shifted - era * 146_097
        let yearOfEra = (dayOfEra - dayOfEra / 1_460 + dayOfEra / 36_524 - dayOfEra / 146_096) / 365
        let dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100)
        let monthIndex = (5 * dayOfYear + 2) / 153
        let day = dayOfYear - (153 * monthIndex + 2) / 5 + 1
        let month = monthIndex < 10 ? monthIndex + 3 : monthIndex - 9
        return Day(year: yearOfEra + era * 400 + (month <= 2 ? 1 : 0), month: month, day: day)
    }

    private struct Day {
        var year: Int
        var month: Int
        var day: Int
    }
}
