import Foundation
import Security

/// Finds the Keychain access group that widgets and intents share with the app. Only signed builds
/// with the keychain-sharing entitlement have it (an ad-hoc signed simulator build has it without
/// a team prefix); builds without code signing do not, and a store that names a group it lacks
/// fails with `errSecMissingEntitlement`. Resolving once at launch lets every store use the same
/// answer.
enum KeychainAccessGroup {
    private static let probeService = "app.telemote.keychain-probe"

    /// `<team id>.<configured>` when this build may write to it, nil otherwise (stores then use the
    /// app's default group). `configured` is the group without the team prefix (`TMKeychainGroup`).
    static func resolve(configured: String?) -> String? {
        guard let configured, !configured.isEmpty else { return nil }
        var candidates = [configured]
        if let prefix = teamPrefix() {
            candidates.insert("\(prefix).\(configured)", at: 0)
        }
        return candidates.first(where: canWrite(to:))
    }

    /// The team id at the start of the app's default access group (`ABCDE12345.app.telemote`),
    /// read back from a probe item.
    private static func teamPrefix() -> String? {
        let identity: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: probeService,
            kSecAttrAccount as String: "team-prefix",
        ]
        defer { SecItemDelete(identity as CFDictionary) }
        var add = identity
        add[kSecValueData as String] = Data()
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        add[kSecReturnAttributes as String] = true
        var result: CFTypeRef?
        var status = SecItemAdd(add as CFDictionary, &result)
        if status == errSecDuplicateItem {
            var query = identity
            query[kSecReturnAttributes as String] = true
            query[kSecMatchLimit as String] = kSecMatchLimitOne
            status = SecItemCopyMatching(query as CFDictionary, &result)
        }
        guard status == errSecSuccess, let attributes = result as? [String: Any],
            let group = attributes[kSecAttrAccessGroup as String] as? String,
            let dot = group.firstIndex(of: "."), dot != group.startIndex
        else { return nil }
        return String(group[..<dot])
    }

    private static func canWrite(to group: String) -> Bool {
        let identity: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: probeService,
            kSecAttrAccount as String: "access-group",
            kSecAttrAccessGroup as String: group,
        ]
        SecItemDelete(identity as CFDictionary)
        defer { SecItemDelete(identity as CFDictionary) }
        var add = identity
        add[kSecValueData as String] = Data()
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        return SecItemAdd(add as CFDictionary, nil) == errSecSuccess
    }
}
