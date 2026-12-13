#if canImport(Security)
import Foundation
import Security
import Testing

@testable import Transport

/// Security signs the template exactly like the vector (RSASSA-PKCS1-v1_5 is deterministic). Uses
/// the TEST-ONLY key from the fixture and never touches the Keychain.
@Suite("Client certificate signing on Apple platforms")
struct AppleSigningTests {
    @Test func signsTheVectorCertificate() throws {
        let vector = try ClientCertificateVector.load()
        let attributes: [String: Any] = [
            kSecAttrKeyType as String: kSecAttrKeyTypeRSA,
            kSecAttrKeyClass as String: kSecAttrKeyClassPrivate,
        ]
        var error: Unmanaged<CFError>?
        let key = SecKeyCreateWithData(vector.privateKeyPKCS1 as CFData, attributes as CFDictionary, &error)
        _ = error?.takeRetainedValue()
        let privateKey = try #require(key)
        let certificate = try KeychainClientIdentityProvider.sign(try vector.template(), with: privateKey)
        #expect(certificate == vector.certificate)
        let parsed = try #require(SecCertificateCreateWithData(nil, certificate as CFData))
        #expect(SecCertificateCopyData(parsed) as Data == vector.certificate)
    }
}
#endif
