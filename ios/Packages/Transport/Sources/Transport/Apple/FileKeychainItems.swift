#if os(macOS) && canImport(Security)
import Foundation
import Security

/// Client identity items in the file-based macOS keychain, which test runs without entitlements use
/// (the data protection keychain needs them). Its label queries are not trusted: in CI an identity
/// looked up by label belonged to another label, whose test then deleted it under a running TLS
/// server. So lookups read the candidates' attributes and filter them here, a certificate belongs to
/// a key when it carries that key's public key, and deletions name each item by reference.
enum FileKeychainItems {
    /// A key stored under a label, with its application label (the public key hash).
    struct StoredKey {
        let reference: SecKey
        let applicationLabel: Data?
    }

    /// The identity stored under `label`: the certificate that carries the public key of a key
    /// stored under `label`, paired by Security with its private key. Nil when one is missing.
    static func identity(label: String) throws -> KeychainClientIdentity? {
        for key in try keys(label: label) {
            for certificate in try certificates(of: key) {
                if let identity = identity(for: certificate) {
                    return identity
                }
            }
        }
        return nil
    }

    /// `certificate` paired with its private key from the keychain search list.
    static func identity(for certificate: SecCertificate) -> KeychainClientIdentity? {
        var identity: SecIdentity?
        guard SecIdentityCreateWithCertificate(nil, certificate, &identity) == errSecSuccess, let identity else {
            return nil
        }
        let certificateDER = SecCertificateCopyData(certificate) as Data
        return KeychainClientIdentity(secIdentity: identity, certificateDER: certificateDER)
    }

    /// Deletes the keys stored under `label` and the certificates that carry their public key.
    static func delete(label: String) throws {
        let keys = try Self.keys(label: label)
        var certificates: [Data: (certificate: SecCertificate, query: [String: Any])] = [:]
        for key in keys {
            var query: [String: Any] = [kSecClass as String: kSecClassCertificate]
            if let applicationLabel = key.applicationLabel {
                query[kSecAttrPublicKeyHash as String] = applicationLabel
            } else {
                query[kSecAttrLabel as String] = label
            }
            for certificate in try Self.certificates(of: key) {
                certificates[SecCertificateCopyData(certificate) as Data] = (certificate, query)
            }
        }
        for (certificate, query) in certificates.values {
            try delete(certificate, query: query)
        }
        for key in keys {
            try delete(key.reference, query: [kSecClass as String: kSecClassKey, kSecAttrLabel as String: label])
        }
    }

    /// The keys, private and public, whose label is exactly `label`.
    static func keys(label: String) throws -> [StoredKey] {
        let query: [String: Any] = [
            kSecClass as String: kSecClassKey,
            kSecAttrLabel as String: label,
            kSecReturnRef as String: true,
            kSecReturnAttributes as String: true,
            kSecMatchLimit as String: kSecMatchLimitAll,
        ]
        let matches = try copyMatching(query) as? [[String: Any]] ?? []
        return matches.compactMap { attributes in
            guard attributes[kSecAttrLabel as String] as? String == label,
                let value = attributes[kSecValueRef as String],
                let reference = cast(value, to: SecKey.self, typeID: SecKeyGetTypeID())
            else { return nil }
            let applicationLabel = attributes[kSecAttrApplicationLabel as String] as? Data
            return StoredKey(reference: reference, applicationLabel: applicationLabel)
        }
    }

    /// The certificates in the keychain search list that carry the public key of `key`.
    static func certificates(of key: StoredKey) throws -> [SecCertificate] {
        let publicKey = SecKeyCopyPublicKey(key.reference) ?? key.reference
        guard let publicData = SecKeyCopyExternalRepresentation(publicKey, nil) as Data?,
            let wanted = try? RSAPublicKey(pkcs1DER: publicData)
        else { return [] }
        var query: [String: Any] = [
            kSecClass as String: kSecClassCertificate,
            kSecReturnRef as String: true,
            kSecMatchLimit as String: kSecMatchLimitAll,
        ]
        if let applicationLabel = key.applicationLabel {
            query[kSecAttrPublicKeyHash as String] = applicationLabel
        }
        let references = try copyMatching(query) as? [Any] ?? []
        return references.compactMap { value in
            guard let certificate = cast(value, to: SecCertificate.self, typeID: SecCertificateGetTypeID()),
                let carried = try? X509.rsaPublicKey(certificateDER: SecCertificateCopyData(certificate) as Data),
                carried == wanted
            else { return nil }
            return certificate
        }
    }

    /// Deletes exactly `item`: on macOS, SecItemDelete takes item references in kSecMatchItemList.
    /// `query` narrows it further, so it can never reach another item.
    private static func delete(_ item: AnyObject, query: [String: Any]) throws {
        var query = query
        query[kSecMatchItemList as String] = [item]
        let status = SecItemDelete(query as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound || status == errSecInvalidItemRef else {
            throw ClientIdentityError.keychain(status: status)
        }
    }

    private static func copyMatching(_ query: [String: Any]) throws -> CFTypeRef? {
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecItemNotFound {
            return nil
        }
        guard status == errSecSuccess else { throw ClientIdentityError.keychain(status: status) }
        return result
    }

    private static func cast<T: AnyObject>(_ value: Any, to type: T.Type, typeID: CFTypeID) -> T? {
        let object = value as AnyObject
        guard CFGetTypeID(object) == typeID else { return nil }
        return unsafeDowncast(object, to: type)
    }
}
#endif
