#if canImport(Security)
import Foundation
import Security

/// `CredentialStore` in the Keychain. Each TV is one generic-password item (service
/// `app.telemote.credentials`, account: the TV's id) holding its encoded credentials. Items are
/// readable after the first unlock, so widgets and intents work while the phone is locked. They
/// are not synced through iCloud Keychain, and they live in the shared access group when one is
/// given, so the app's extensions read the same items.
public struct KeychainCredentialStore: CredentialStore {
    public static let defaultService = "app.telemote.credentials"

    /// `errSecMissingEntitlement`: the binary lacks the access group's entitlement (for example an
    /// unsigned simulator build); the store then uses the app's default group.
    private static let missingEntitlement: OSStatus = -34_018

    public let service: String
    /// The full access group with the team prefix (for example `ABCDE12345.app.telemote.shared`);
    /// nil uses the app's default group.
    public let accessGroup: String?

    public init(service: String = KeychainCredentialStore.defaultService, accessGroup: String? = nil) {
        self.service = service
        self.accessGroup = accessGroup
    }

    public func credentials(for device: DeviceID) async throws -> DeviceCredentials? {
        var data: Data?
        let status = withGroupFallback { includingGroup in
            var query = itemQuery(for: device, includingGroup: includingGroup)
            query[kSecReturnData as String] = true
            query[kSecMatchLimit as String] = kSecMatchLimitOne
            var result: CFTypeRef?
            let found = SecItemCopyMatching(query as CFDictionary, &result)
            data = result as? Data
            return found
        }
        switch status {
        case errSecSuccess:
            return data.flatMap(CredentialCoding.decode)
        case errSecItemNotFound:
            return nil
        default:
            throw CredentialStoreError.keychain(status: status)
        }
    }

    public func setCredentials(_ credentials: DeviceCredentials?, for device: DeviceID) async throws {
        guard let credentials else {
            try delete { itemQuery(for: device, includingGroup: $0) }
            return
        }
        let data = try CredentialCoding.encode(credentials)
        let status = withGroupFallback { upsert(data, query: itemQuery(for: device, includingGroup: $0)) }
        guard status == errSecSuccess else {
            throw CredentialStoreError.keychain(status: status)
        }
    }

    /// Deletes the credentials of every TV (resetting the app).
    public func removeAll() async throws {
        try delete { serviceQuery(includingGroup: $0) }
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

    private func itemQuery(for device: DeviceID, includingGroup: Bool) -> [String: Any] {
        var query = serviceQuery(includingGroup: includingGroup)
        query[kSecAttrAccount as String] = device.rawValue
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
