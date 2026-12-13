import BackendClient
import Foundation
import Security
import Testing

/// BackendClient's Keychain token store against the real Keychain, which only an app host reaches
/// (Linux CI tests the client with `InMemoryTokenStore`). Each test uses a service of its own and
/// removes what it saved, so the app's own session stays untouched. `KeychainProbe` is in
/// TVSecretsTests.swift.
@Suite(
    "Keychain token store",
    .enabled(if: KeychainProbe.isAvailable, "This test host cannot use the Keychain (no code signature)")
)
struct KeychainTokenStoreTests {
    @Test func savesReplacesAndClearsTheSession() throws {
        try withStore { store in
            #expect(try store.load() == nil)

            let first = Self.session(accessToken: "test-access-1")
            try store.save(first)
            #expect(try store.load() == first)

            let rotated = Self.session(accessToken: "test-access-2")
            try store.save(rotated)
            #expect(try store.load() == rotated)

            try store.clear()
            #expect(try store.load() == nil)
            // Clearing again finds nothing, which is not an error.
            try store.clear()
        }
    }

    @Test func eachServiceKeepsItsOwnSession() throws {
        try withStore { store in
            try withStore { other in
                let session = Self.session(accessToken: "test-access-1")
                try store.save(session)
                #expect(try other.load() == nil)

                try other.clear()
                #expect(try store.load() == session)
            }
        }
    }

    /// Readable after the first unlock, so a background refresh works; never migrated to another
    /// device by a backup.
    @Test func theSessionStaysOnThisDevice() throws {
        try withStore { store in
            try store.save(Self.session(accessToken: "test-access-1"))

            let attributes = try #require(Self.attributes(service: store.service, account: store.account))
            let accessible = attributes[kSecAttrAccessible as String] as? String
            #expect(accessible == kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly as String)
        }
    }

    /// An item the store cannot decode (an older format) reads as signed out and is removed.
    @Test func unreadableLeftoversReadAsSignedOutAndAreRemoved() throws {
        try withStore { store in
            var leftover = Self.itemQuery(service: store.service, account: store.account)
            leftover[kSecValueData as String] = Data("not a stored session".utf8)
            #expect(SecItemAdd(leftover as CFDictionary, nil) == errSecSuccess)

            // A try inside #expect alone does not make this closure throwing, so load outside it.
            let loaded = try store.load()
            #expect(loaded == nil)
            #expect(!Self.itemExists(service: store.service, account: store.account))
        }
    }

    @Test func anAccessGroupTheBuildLacksFallsBackToTheAppsGroup() throws {
        try withStore(accessGroup: "app.telemote.tests.missing-group") { store in
            let session = Self.session(accessToken: "test-access-1")
            try store.save(session)
            #expect(try store.load() == session)

            try store.clear()
            #expect(try store.load() == nil)
        }
    }

    // MARK: - Helpers

    /// Runs `body` with a store under a service of its own, then removes what it saved.
    private func withStore(accessGroup: String? = nil, _ body: (KeychainTokenStore) throws -> Void) throws {
        let store = KeychainTokenStore(
            service: "app.telemote.backend.session.tests." + UUID().uuidString,
            accessGroup: accessGroup
        )
        defer { try? store.clear() }
        try body(store)
    }

    /// A complete session with test values; whole seconds, as the store keeps dates.
    private static func session(accessToken: String) -> StoredSession {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        return StoredSession(
            accessToken: accessToken,
            refreshToken: "test-refresh",
            accessTokenExpiresAt: now.addingTimeInterval(900),
            refreshTokenExpiresAt: now.addingTimeInterval(2_592_000),
            user: BackendUser(
                id: "user-1",
                email: "user@example.com",
                firstLoginAt: now,
                trialEndsAt: now.addingTimeInterval(86_400)
            ),
            serverTime: ServerTimeObservation(serverTime: now, receivedAt: now.addingTimeInterval(-2))
        )
    }

    /// The store's item in the app's default access group.
    private static func itemQuery(service: String, account: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecUseDataProtectionKeychain as String: true,
        ]
    }

    /// True while the store's item exists.
    private static func itemExists(service: String, account: String) -> Bool {
        attributes(service: service, account: account) != nil
    }

    /// The attributes of the store's item, or nil when there is none.
    private static func attributes(service: String, account: String) -> [String: Any]? {
        var query = itemQuery(service: service, account: account)
        query[kSecReturnAttributes as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess else { return nil }
        return item as? [String: Any]
    }
}
