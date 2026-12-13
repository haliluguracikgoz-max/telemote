#if canImport(Security)
import Foundation
import Security

/// Keeps the session as one generic-password Keychain item. The item is readable after the
/// first unlock (so a background refresh works) and never leaves the device (no backup
/// migration). The tokens and the email address are stored only here.
public struct KeychainTokenStore: TokenStore {
    /// `errSecMissingEntitlement`: the binary lacks the access group's entitlement (for example
    /// an unsigned simulator build).
    private static let missingEntitlement: OSStatus = -34_018

    public let service: String
    public let account: String
    /// The full Keychain access group, team id prefix included (`ABCDE12345.app.telemote.shared`),
    /// or nil for the app's default group. When the binary lacks that group's entitlement, the
    /// store falls back to the default group, so unsigned simulator builds keep working.
    public let accessGroup: String?

    public init(
        service: String = "app.telemote.backend.session",
        account: String = "default",
        accessGroup: String? = nil
    ) {
        self.service = service
        self.account = account
        self.accessGroup = accessGroup
    }

    public func load() throws -> StoredSession? {
        var query = baseQuery(includingAccessGroup: true)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        var status = SecItemCopyMatching(query as CFDictionary, &item)
        if status == Self.missingEntitlement, accessGroup != nil {
            query = baseQuery(includingAccessGroup: false)
            query[kSecReturnData as String] = true
            query[kSecMatchLimit as String] = kSecMatchLimitOne
            status = SecItemCopyMatching(query as CFDictionary, &item)
        }
        if status == errSecItemNotFound {
            return nil
        }
        guard status == errSecSuccess else { throw TokenStoreError.keychain(status: status) }
        guard let data = item as? Data, let session = try? StoredSessionCoding.decode(data) else {
            // Unreadable leftovers (an older format): drop them and start signed out.
            try? clear()
            return nil
        }
        return session
    }

    public func save(_ session: StoredSession) throws {
        let data = try StoredSessionCoding.encode(session)
        var status = upsert(data, includingAccessGroup: true)
        if status == Self.missingEntitlement, accessGroup != nil {
            status = upsert(data, includingAccessGroup: false)
        }
        guard status == errSecSuccess else { throw TokenStoreError.keychain(status: status) }
    }

    public func clear() throws {
        var status = SecItemDelete(baseQuery(includingAccessGroup: true) as CFDictionary)
        if status == Self.missingEntitlement, accessGroup != nil {
            status = SecItemDelete(baseQuery(includingAccessGroup: false) as CFDictionary)
        }
        guard status == errSecSuccess || status == errSecItemNotFound else {
            throw TokenStoreError.keychain(status: status)
        }
    }

    private func upsert(_ data: Data, includingAccessGroup: Bool) -> OSStatus {
        let query = baseQuery(includingAccessGroup: includingAccessGroup)
        let attributes: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        let status = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
        guard status == errSecItemNotFound else { return status }
        let item = query.merging(attributes) { _, new in new }
        return SecItemAdd(item as CFDictionary, nil)
    }

    private func baseQuery(includingAccessGroup: Bool) -> [String: Any] {
        var query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecUseDataProtectionKeychain as String: true,
        ]
        if includingAccessGroup, let accessGroup {
            query[kSecAttrAccessGroup as String] = accessGroup
        }
        return query
    }
}
#endif
