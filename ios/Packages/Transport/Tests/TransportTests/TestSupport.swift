import Foundation
import Testing
import Transport
import TransportTesting

extension FixtureJSON {
    /// The base64 string field `key`, decoded.
    func base64(_ key: String) throws -> Data {
        try #require(self[key]?.stringValue.flatMap { Data(base64Encoded: $0) }, "missing base64 field \(key)")
    }

    /// The hex string field `key`, decoded.
    func hex(_ key: String) throws -> Data {
        try Fixtures.bytes(hex: try #require(self[key]?.stringValue, "missing hex field \(key)"))
    }
}

/// `shared/protocol-fixtures/androidtv/client-certificate-vector.json`: Telemote's client
/// certificate profile, built from fixed inputs with a TEST-ONLY key.
struct ClientCertificateVector {
    static let path = "shared/protocol-fixtures/androidtv/client-certificate-vector.json"
    /// 2026-01-01T00:00:00Z.
    static let notBefore = Date(timeIntervalSince1970: 1_767_225_600)
    /// 2046-01-01T00:00:00Z.
    static let notAfter = Date(timeIntervalSince1970: 2_398_377_600)

    let commonName: String
    let serialNumber: Data
    let privateKeyPKCS1: Data
    let publicKeyPKCS1: Data
    let subjectPublicKeyInfo: Data
    let tbsCertificate: Data
    let signature: Data
    let certificate: Data
    let certificateSHA256: Data
    let subjectPublicKeyInfoSHA256: Data

    static func load() throws -> ClientCertificateVector {
        let json = try Fixtures.json(path)
        return ClientCertificateVector(
            commonName: try #require(json["common_name"]?.stringValue),
            serialNumber: try json.hex("serial_number_hex"),
            privateKeyPKCS1: try json.base64("private_key_pkcs1_der_base64"),
            publicKeyPKCS1: try json.base64("public_key_pkcs1_der_base64"),
            subjectPublicKeyInfo: try json.base64("subject_public_key_info_der_base64"),
            tbsCertificate: try json.base64("tbs_certificate_der_base64"),
            signature: try json.base64("signature_base64"),
            certificate: try json.base64("certificate_der_base64"),
            certificateSHA256: try json.hex("certificate_sha256_hex"),
            subjectPublicKeyInfoSHA256: try json.hex("spki_sha256_hex")
        )
    }

    /// The template the vector was made from.
    func template() throws -> SelfSignedCertificateTemplate {
        SelfSignedCertificateTemplate(
            commonName: commonName,
            serialNumber: serialNumber,
            notBefore: Self.notBefore,
            notAfter: Self.notAfter,
            publicKey: try RSAPublicKey(pkcs1DER: publicKeyPKCS1)
        )
    }
}

/// Integration tests talk to real sockets and Node mock TVs: macOS only, and only when asked for.
enum Integration {
    static let isEnabled = ProcessInfo.processInfo.environment["TELEMOTE_INTEGRATION"] == "1"
}
