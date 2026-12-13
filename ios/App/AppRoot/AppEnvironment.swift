import BackendClient
import Foundation
import Transport

/// The composition root: every long-lived dependency, built once at launch on the main actor.
/// Features get what they need from here through their initializers; nothing reaches for
/// singletons, and nothing on the launch path waits for the network.
@MainActor
final class AppEnvironment {
    let configuration: AppConfiguration
    let options: LaunchOptions
    /// Where the app keeps its files (saved TVs, caches); UI tests get their own directory.
    let storage: StorageLocation
    /// The session store behind `backend`: the Keychain, or memory in UI tests.
    let tokenStore: any TokenStore
    let backend: BackendClient
    /// The last remote configuration, which is also the kill switch provider.
    let remoteConfig: RemoteConfigStore

    init(
        configuration: AppConfiguration,
        options: LaunchOptions,
        storage: StorageLocation,
        tokenStore: any TokenStore,
        http: any HTTPClient
    ) {
        self.configuration = configuration
        self.options = options
        self.storage = storage
        self.tokenStore = tokenStore
        backend = BackendClient(
            configuration: AppEnvironment.backendConfiguration(for: configuration),
            http: http,
            tokenStore: tokenStore
        )
        remoteConfig = RemoteConfigStore(fileURL: storage.directory.appending(path: "remote-config.json"))
    }

    /// Removes everything the app keeps on this phone after the account was deleted: saved TVs,
    /// caches and other files. The installation stays marked as launched, so a session started
    /// after the deletion survives the next launch.
    func wipeLocalData() {
        try? storage.removeAll()
        try? storage.prepare()
        _ = InstallMarker(directory: storage.directory).recordLaunch()
    }

    /// The backend for `configuration`. A build without a usable base URL gets an address that
    /// cannot resolve, so every request fails as offline instead of the app crashing.
    static func backendConfiguration(for configuration: AppConfiguration) -> BackendConfiguration {
        let fallback = URL(string: "https://backend.invalid") ?? URL.temporaryDirectory
        return BackendConfiguration(
            baseURL: configuration.apiBaseURL ?? fallback,
            appVersion: configuration.appVersion,
            build: configuration.buildNumber
        )
    }
}

// MARK: - Launch

extension AppEnvironment {
    /// Prepares local storage for this launch and builds the environment. `liveHTTP` makes the
    /// HTTP client for the real backend; UI tests (DEBUG builds only) use the in-process stub.
    static func launch(
        configuration: AppConfiguration,
        options: LaunchOptions,
        liveHTTP: () -> any HTTPClient
    ) -> AppEnvironment {
        let storage = StorageLocation.resolve(appGroupID: configuration.appGroupID, isUITesting: options.isUITesting)
        if options.isUITesting, options.resetsState {
            try? storage.removeAll()
        }
        try? storage.prepare()
        #if DEBUG
        if options.usesStubBackend {
            return uiTesting(configuration: configuration, options: options, storage: storage)
        }
        #endif
        let accessGroup = KeychainAccessGroup.resolve(configured: configuration.keychainGroup)
        let tokenStore = KeychainTokenStore(accessGroup: accessGroup)
        clearLeftovers(of: InstallMarker(directory: storage.directory), tokenStore: tokenStore)
        return AppEnvironment(
            configuration: configuration,
            options: options,
            storage: storage,
            tokenStore: tokenStore,
            http: liveHTTP()
        )
    }

    /// On the first launch of an installation, removes the session an earlier installation left
    /// in the Keychain: its local state (saved TVs, cached access) went with the old app, so the
    /// user signs in again and the app knows the account's state.
    static func clearLeftovers(of marker: InstallMarker, tokenStore: any TokenStore) {
        if marker.recordLaunch() {
            try? tokenStore.clear()
        }
    }

    #if DEBUG
    /// The stub account UI tests sign in with (test data, `example.com` is reserved).
    static let stubEmail = "tester@example.com"

    /// The UI-test environment: the in-process stub backend and a session store in memory, so a
    /// test never touches the network, the Keychain or the user's data.
    private static func uiTesting(
        configuration: AppConfiguration,
        options: LaunchOptions,
        storage: StorageLocation
    ) -> AppEnvironment {
        let behavior = StubBackend.Behavior(
            emailUnavailable: options.stubEmailUnavailable,
            killSwitches: options.stubKillSwitches,
            freeWindowEnded: options.stubFreeWindowEnded
        )
        let stub = StubBackend(behavior: behavior, signedInEmail: options.startsSignedIn ? stubEmail : nil)
        let tokenStore = InMemoryTokenStore(stub.seed.map(storedSession))
        return AppEnvironment(
            configuration: configuration,
            options: options,
            storage: storage,
            tokenStore: tokenStore,
            http: stub
        )
    }

    /// The token store's form of the stub's launch session.
    static func storedSession(_ seed: StubBackend.SeededSession) -> StoredSession {
        StoredSession(
            accessToken: seed.accessToken,
            refreshToken: seed.refreshToken,
            accessTokenExpiresAt: seed.issuedAt.addingTimeInterval(StubBackend.accessTokenLifetime),
            refreshTokenExpiresAt: seed.issuedAt.addingTimeInterval(StubBackend.refreshTokenLifetime),
            user: BackendUser(id: seed.account.id, email: seed.account.email, createdAt: seed.account.createdAt)
        )
    }
    #endif
}
