import AndroidTVRemote
import BackendClient
import Entitlements
import Foundation
import OnboardingFeature
import RemoteCore
import RemoteFeature
import Security
import Testing

@testable import Telemote

/// What an account deletion removes beyond the saved TVs, and what forgetting one TV keeps.
@MainActor
@Suite("TV secrets")
struct TVSecretsTests {
    @Test func wipingLocalDataDeletesTheSharedClientIdentities() async throws {
        try await withEnvironment { environment, identities in
            await environment.wipeLocalData()
            #expect(await identities.deletedLabels == [AndroidTVRemoteAdapter.clientIdentityLabel])
        }
    }

    @Test func forgettingOneTVKeepsTheSharedClientIdentities() async throws {
        try await withEnvironment { environment, identities in
            let tv = try await environment.devices.save(livingRoom)
            let paired = DeviceCredentials(extras: ["androidtv.pairing": "polo-v2"])
            try await environment.credentials.setCredentials(paired, for: tv.id)

            try await environment.devices.remove(tv.id)
            #expect(try await environment.credentials.credentials(for: tv.id) == nil)
            #expect(await identities.deletedLabels.isEmpty)
        }
    }

    /// An Android TV on the local network (test data).
    private let livingRoom = TVDevice(tvProtocol: .androidTVRemote, name: "Living room", host: "192.168.1.30")

    /// Runs `body` with an environment in a directory of its own whose client identities are recorded.
    private func withEnvironment(
        _ body: (AppEnvironment, RecordingClientIdentities) async throws -> Void
    ) async throws {
        let directory = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let identities = RecordingClientIdentities()
        let environment = AppEnvironment(
            configuration: .main,
            options: LaunchOptions(arguments: ["Telemote", LaunchOptions.Argument.uiTesting]),
            storage: StorageLocation(directory: directory, isShared: false),
            tokenStore: InMemoryTokenStore(),
            onboardingProgress: InMemoryOnboardingProgressStore(),
            discovery: { _ in StaticTVDiscovery(devices: []) },
            adapters: AppEnvironment.liveAdapters,
            tv: AppEnvironment.tvDependencies(
                credentials: InMemoryCredentialStore(),
                clientIdentities: identities,
                configuration: .main
            ),
            http: UnusedTransport(),
            measurement: MeasurementConsent(store: InMemoryMeasurementChoiceStore()),
            reviewRecords: InMemoryReviewRecordStore(),
            purchases: { _, _ in UnavailablePurchases() }
        )
        try await body(environment, identities)
    }
}

/// Core's Keychain credential store against the real Keychain, which only an app host reaches (an
/// unsigned `swift test` on macOS has no data protection keychain). Each test uses a service of its
/// own and removes what it saved, so the app's own items stay untouched.
@Suite(
    "Keychain credential store",
    .enabled(if: KeychainProbe.isAvailable, "This test host cannot use the Keychain (no code signature)")
)
struct KeychainCredentialStoreTests {
    @Test func savesReplacesAndDeletesATVsSecrets() async throws {
        try await withStore { store in
            let id = DeviceID.random()
            #expect(try await store.credentials(for: id) == nil)

            let paired = DeviceCredentials(token: "test-token-1")
            try await store.setCredentials(paired, for: id)
            #expect(try await store.credentials(for: id) == paired)

            let pairedAgain = DeviceCredentials(
                clientKey: "test-client-key",
                pinnedCertificateSHA256: Data(repeating: 0xAB, count: 32),
                extras: ["androidtv.pairing": "polo-v2"]
            )
            try await store.setCredentials(pairedAgain, for: id)
            #expect(try await store.credentials(for: id) == pairedAgain)

            try await store.setCredentials(nil, for: id)
            #expect(try await store.credentials(for: id) == nil)
        }
    }

    @Test func removeAllDeletesEveryTVOfItsOwnServiceOnly() async throws {
        try await withStore { store in
            try await withStore { other in
                let first = DeviceID.random()
                let second = DeviceID.random()
                let secret = DeviceCredentials(token: "test-token")
                try await store.setCredentials(secret, for: first)
                try await store.setCredentials(secret, for: second)
                try await other.setCredentials(secret, for: first)

                try await store.removeAll()
                #expect(try await store.credentials(for: first) == nil)
                #expect(try await store.credentials(for: second) == nil)
                #expect(try await other.credentials(for: first) == secret)
            }
        }
    }

    @Test func anAccessGroupTheBuildLacksFallsBackToTheAppsGroup() async throws {
        try await withStore(accessGroup: "app.telemote.tests.missing-group") { store in
            let id = DeviceID.random()
            let secret = DeviceCredentials(token: "test-token")
            try await store.setCredentials(secret, for: id)
            #expect(try await store.credentials(for: id) == secret)
        }
    }

    /// The app's own build: its entitlements hold the shared access group (`TMKeychainGroup`), the
    /// app resolves it as at launch, and a TV's secrets land in that group, readable after the first
    /// unlock and never synced, so widgets and intents will read the same items. Ad-hoc signed CI
    /// builds have the group without a team prefix, App Store builds with it.
    @Test func aTVsSecretsLiveInTheSharedAccessGroup() async throws {
        let group = try #require(KeychainAccessGroup.resolve(configured: AppConfiguration.main.keychainGroup))
        #expect(group.hasSuffix("app.telemote.shared"))
        try await withStore(accessGroup: group) { store in
            try await store.setCredentials(DeviceCredentials(token: "test-token"), for: DeviceID.random())
            let item = try #require(Self.item(service: store.service, accessGroup: group))
            #expect(item[kSecAttrAccessGroup as String] as? String == group)
            #expect(item[kSecAttrAccessible as String] as? String == kSecAttrAccessibleAfterFirstUnlock as String)
            #expect(item[kSecAttrSynchronizable as String] as? Bool != true)
        }
    }

    /// The attributes of the one item under `service` in `accessGroup`, or nil when there is none.
    private static func item(service: String, accessGroup: String) -> [String: Any]? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccessGroup as String: accessGroup,
            kSecReturnAttributes as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var item: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess else { return nil }
        return item as? [String: Any]
    }

    /// Runs `body` with a store under a service of its own, then removes everything it saved.
    private func withStore(
        accessGroup: String? = nil,
        _ body: (KeychainCredentialStore) async throws -> Void
    ) async throws {
        let service = "app.telemote.credentials.tests." + UUID().uuidString
        let store = KeychainCredentialStore(service: service, accessGroup: accessGroup)
        do {
            try await body(store)
        } catch {
            try? await store.removeAll()
            throw error
        }
        try await store.removeAll()
    }
}

/// Whether this test host may use the Keychain. The simulator refuses an app built without code
/// signing (`CODE_SIGNING_ALLOWED=NO`) with `errSecMissingEntitlement`; CI's simulator tests sign
/// ad-hoc, so the suite runs there.
enum KeychainProbe {
    static let isAvailable: Bool = {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: "app.telemote.tests.keychain-probe",
            kSecAttrAccount as String: UUID().uuidString,
        ]
        var item = query
        item[kSecValueData as String] = Data()
        let status = SecItemAdd(item as CFDictionary, nil)
        SecItemDelete(query as CFDictionary)
        return status == errSecSuccess
    }()
}
