#if canImport(Security)
import Foundation
import Security

/// `DeviceIdentityIndex` in the Keychain. Each saved TV is one generic-password item: service
/// `app.telemote.identity`, account the TV's id, data its identity (`DeviceIdentityCoding`). Like the
/// TVs' credentials (`KeychainCredentialStore`), the items:
/// - outlive a reinstall;
/// - are readable after the first unlock;
/// - are not synced through iCloud Keychain;
/// - live in the shared access group when one is given.
///
/// Errors are `CredentialStoreError`.
public struct KeychainDeviceIdentityIndex: DeviceIdentityIndex {
    public static let defaultService = "app.telemote.identity"

    /// `errSecMissingEntitlement`: the binary lacks the access group's entitlement (for example an
    /// unsigned simulator build). The index then uses the app's default group.
    private static let missingEntitlement: OSStatus = -34_018

    public let service: String
    /// The full access group with the team prefix (for example `ABCDE12345.app.telemote.shared`).
    /// Nil uses the app's default group.
    public let accessGroup: String?

    public init(service: String = KeychainDeviceIdentityIndex.defaultService, accessGroup: String? = nil) {
        self.service = service
        self.accessGroup = accessGroup
    }

    public func identities() async throws -> [DeviceIdentity] {
        var found: [DeviceIdentity] = []
        for account in try accounts() {
            guard let data = try itemData(for: account), let identity = DeviceIdentityCoding.decode(data),
                identity.id.rawValue == account
            else { continue }
            found.append(identity)
        }
        return found
    }

    public func save(_ identity: DeviceIdentity) async throws {
        let data = try DeviceIdentityCoding.encode(identity)
        let account = identity.id.rawValue
        let status = withGroupFallback { upsert(data, query: itemQuery(for: account, includingGroup: $0)) }
        guard status == errSecSuccess else {
            throw CredentialStoreError.keychain(status: status)
        }
    }

    public func remove(_ id: DeviceID) async throws {
        try delete { itemQuery(for: id.rawValue, includingGroup: $0) }
    }

    public func removeAll() async throws {
        try delete { serviceQuery(includingGroup: $0) }
    }

    /// The accounts (TV ids) of the service's items. The data is then read one item at a time:
    /// asking for the data of every item at once is not supported everywhere.
    private func accounts() throws -> [String] {
        var items: CFTypeRef?
        let status = withGroupFallback { includingGroup in
            var query = serviceQuery(includingGroup: includingGroup)
            query[kSecReturnAttributes as String] = true
            query[kSecMatchLimit as String] = kSecMatchLimitAll
            return SecItemCopyMatching(query as CFDictionary, &items)
        }
        switch status {
        case errSecSuccess:
            let attributes = items as? [[String: Any]] ?? []
            return attributes.compactMap { $0[kSecAttrAccount as String] as? String }
        case errSecItemNotFound:
            return []
        default:
            throw CredentialStoreError.keychain(status: status)
        }
    }

    private func itemData(for account: String) throws -> Data? {
        var data: Data?
        let status = withGroupFallback { includingGroup in
            var query = itemQuery(for: account, includingGroup: includingGroup)
            query[kSecReturnData as String] = true
            query[kSecMatchLimit as String] = kSecMatchLimitOne
            var result: CFTypeRef?
            let found = SecItemCopyMatching(query as CFDictionary, &result)
            data = result as? Data
            return found
        }
        switch status {
        case errSecSuccess:
            return data
        case errSecItemNotFound:
            return nil
        default:
            throw CredentialStoreError.keychain(status: status)
        }
    }

    private func upsert(_ data: Data, query: [String: Any]) -> OSStatus {
        let attributes: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlock,
        ]
        let status = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
        guard status == errSecItemNotFound else { return status }
        var item = query.merging(attributes) { _, new in new }
        item[kSecAttrSynchronizable as String] = false
        let added = SecItemAdd(item as CFDictionary, nil)
        guard added == errSecDuplicateItem else { return added }
        return SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
    }

    private func delete(_ query: (_ includingGroup: Bool) -> [String: Any]) throws {
        let status = withGroupFallback { SecItemDelete(query($0) as CFDictionary) }
        guard status == errSecSuccess || status == errSecItemNotFound else {
            throw CredentialStoreError.keychain(status: status)
        }
    }

    /// Runs a Keychain operation in the access group, and again in the default group when the
    /// binary lacks the group's entitlement.
    private func withGroupFallback(_ operation: (_ includingGroup: Bool) -> OSStatus) -> OSStatus {
        let status = operation(true)
        guard status == Self.missingEntitlement, accessGroup != nil else { return status }
        return operation(false)
    }

    private func itemQuery(for account: String, includingGroup: Bool) -> [String: Any] {
        var query = serviceQuery(includingGroup: includingGroup)
        query[kSecAttrAccount as String] = account
        return query
    }

    private func serviceQuery(includingGroup: Bool) -> [String: Any] {
        var query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecUseDataProtectionKeychain as String: true,
        ]
        if includingGroup, let accessGroup {
            query[kSecAttrAccessGroup as String] = accessGroup
        }
        return query
    }
}
#endif
