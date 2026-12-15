import Foundation
import RemoteCore
import Security
import Testing

@testable import Telemote

/// The identity index on the real Keychain, which only the app host has (like
/// `KeychainCredentialStoreTests`). Each test uses services of its own and removes what it saved.
@Suite(
    "Keychain identity index",
    .enabled(if: KeychainProbe.isAvailable, "This test host cannot use the Keychain (no code signature)")
)
struct KeychainDeviceIdentityIndexTests {
    @Test func savesReplacesAndRemovesIdentities() async throws {
        try await withIndex { index, _ in
            let first = try #require(DeviceIdentity(Self.tv(uuid: "uuid:test-1"), updated: Self.date(100)))
            let second = try #require(DeviceIdentity(Self.tv(uuid: "uuid:test-2"), updated: Self.date(200)))
            try await index.save(first)
            try await index.save(second)
            let kept = try await index.identities()
            #expect(Set(kept) == [first, second])

            let moved = Self.tv(id: first.id, uuid: "uuid:test-3")
            let replaced = try #require(DeviceIdentity(moved, updated: Self.date(300)))
            try await index.save(replaced)
            try await index.remove(second.id)
            let afterRemoval = try await index.identities()
            #expect(afterRemoval == [replaced])

            try await index.removeAll()
            let afterReset = try await index.identities()
            #expect(afterReset.isEmpty)
        }
    }

    @Test func aReinstalledAppFindsTheTVsIDInTheKeychain() async throws {
        try await withIndex { index, credentials in
            let tv = Self.tv(uuid: "uuid:test-reinstall")
            try await credentials.setCredentials(DeviceCredentials(token: "test-token"), for: tv.id)
            let before = DeviceRepository(store: InMemoryDeviceStore(), credentials: credentials, identities: index)
            try await before.save(tv)

            // The reinstall: the saved list is gone, the Keychain is not. Discovery gives a new id.
            let after = DeviceRepository(store: InMemoryDeviceStore(), credentials: credentials, identities: index)
            let remembered = try await after.rememberedID(for: Self.tv(uuid: "uuid:test-reinstall"))
            #expect(remembered == tv.id)
        }
    }

    @Test func anAccessGroupTheBuildLacksFallsBackToTheAppsGroup() async throws {
        try await withIndex(accessGroup: "app.telemote.tests.missing-group") { index, _ in
            let identity = try #require(DeviceIdentity(Self.tv(uuid: "uuid:test-fallback"), updated: Self.date(1)))
            try await index.save(identity)
            let kept = try await index.identities()
            #expect(kept == [identity])
        }
    }

    /// The app's own build: identities land in the shared access group (as the TVs' secrets do),
    /// readable after the first unlock, never synced, under the TV's id, and holding hashes only.
    @Test func identitiesLiveInTheSharedGroupAsHashesOnly() async throws {
        let group = try #require(KeychainAccessGroup.resolve(configured: AppConfiguration.main.keychainGroup))
        try await withIndex(accessGroup: group) { index, _ in
            let tv = Self.tv(uuid: "uuid:test-raw-id")
            let identity = try #require(DeviceIdentity(tv, updated: Self.date(1)))
            try await index.save(identity)
            let item = try #require(Self.item(service: index.service, accessGroup: group))
            #expect(item[kSecAttrAccessGroup as String] as? String == group)
            #expect(item[kSecAttrAccessible as String] as? String == kSecAttrAccessibleAfterFirstUnlock as String)
            #expect(item[kSecAttrSynchronizable as String] as? Bool != true)
            #expect(item[kSecAttrAccount as String] as? String == tv.id.rawValue)
            let data = try #require(item[kSecValueData as String] as? Data)
            let text = try #require(String(data: data, encoding: .utf8))
            #expect(!text.contains("test-raw-id"))
            #expect(!text.contains("192.168"))
        }
    }

    private static func tv(id: DeviceID = .random(), uuid: String) -> TVDevice {
        TVDevice(id: id, tvProtocol: .samsungTizen, name: "Samsung", host: "192.168.1.20", hardwareIDs: [uuid])
    }

    private static func date(_ seconds: TimeInterval) -> Date {
        Date(timeIntervalSince1970: seconds)
    }

    /// The attributes and data of the one item under `service` in `accessGroup`, or nil when there
    /// is none.
    private static func item(service: String, accessGroup: String) -> [String: Any]? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccessGroup as String: accessGroup,
            kSecReturnAttributes as String: true,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var item: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess else { return nil }
        return item as? [String: Any]
    }

    /// Runs `body` with an identity index and a credential store under services of their own, then
    /// removes everything they saved.
    private func withIndex(
        accessGroup: String? = nil,
        _ body: (KeychainDeviceIdentityIndex, KeychainCredentialStore) async throws -> Void
    ) async throws {
        let service = "app.telemote.identity.tests." + UUID().uuidString
        let index = KeychainDeviceIdentityIndex(service: service, accessGroup: accessGroup)
        let credentials = KeychainCredentialStore(service: service + ".credentials", accessGroup: accessGroup)
        do {
            try await body(index, credentials)
        } catch {
            try? await index.removeAll()
            try? await credentials.removeAll()
            throw error
        }
        try await index.removeAll()
        try await credentials.removeAll()
    }
}
