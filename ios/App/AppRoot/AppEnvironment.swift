import BackendClient
import Entitlements
import Foundation
import OnboardingFeature
import ProtocolSupport
import RemoteCore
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
    /// How far the first run got (onboarding's store): user defaults, or memory in UI tests.
    let onboardingProgress: any OnboardingProgressStore
    /// Finds TVs on the local network for onboarding and the add-a-TV list.
    let discovery: any TVDiscovering
    /// The brand adapters this build registers (and the Demo TV's), one per protocol.
    let adapters: [any TVAdapter.Type]
    /// The store: RevenueCat, the in-process stub in UI tests, or none when the build has no usable
    /// key (the paywall then says purchases are unavailable).
    let purchases: any PurchaseProviding
    /// The signed-in account's access (ADR 0002): the free window and the subscription. It starts
    /// from its cache and the stored session, so a cold start knows the gate without the network.
    let access: AccessService

    /// - Parameter makePurchases: builds the store for the signed-in backend user id (nil when
    ///   signed out), once, before anything else touches purchases.
    init(
        configuration: AppConfiguration,
        options: LaunchOptions,
        storage: StorageLocation,
        tokenStore: any TokenStore,
        onboardingProgress: any OnboardingProgressStore,
        discovery: any TVDiscovering,
        adapters: [any TVAdapter.Type],
        http: any HTTPClient,
        purchases makePurchases: @MainActor (_ appUserID: String?) -> any PurchaseProviding
    ) {
        self.configuration = configuration
        self.options = options
        self.storage = storage
        self.tokenStore = tokenStore
        self.onboardingProgress = onboardingProgress
        self.discovery = discovery
        self.adapters = adapters
        let backend = BackendClient(
            configuration: AppEnvironment.backendConfiguration(for: configuration),
            http: http,
            tokenStore: tokenStore
        )
        self.backend = backend
        remoteConfig = RemoteConfigStore(fileURL: storage.directory.appending(path: "remote-config.json"))
        let storedUser = backend.storedUser()
        let purchases = makePurchases(storedUser?.id)
        self.purchases = purchases
        let access = PurchaseServices.makeAccessService(
            purchases: purchases,
            directory: storage.directory,
            signedInUserID: storedUser?.id
        )
        if let storedUser {
            // The stored session's free window and server clock: known offline, even without a cache.
            access.sync(user: storedUser, serverTime: backend.storedServerTime())
        }
        self.access = access
    }

    /// Removes everything the app keeps on this phone after the account was deleted: saved TVs,
    /// caches and other files, and the first-run progress. The installation stays marked as
    /// launched, so a session started after the deletion survives the next launch.
    func wipeLocalData() {
        try? storage.removeAll()
        try? storage.prepare()
        _ = InstallMarker(directory: storage.directory).recordLaunch()
        onboardingProgress.save(OnboardingProgress())
    }

    /// The brands discovery offers: the registered adapters' protocols that the remote
    /// configuration does not switch off. The Demo TV is offered on its own.
    var supportedProtocols: Set<TVProtocol> {
        AppEnvironment.supportedProtocols(of: adapters) { remoteConfig.isDisabledNow($0) }
    }

    /// True when the Demo TV can be opened (its adapter is registered).
    var isDemoAvailable: Bool {
        adapters.contains { $0.tvProtocol == .demo }
    }

    /// What discovery needs: the TVs it finds, the brands it offers and the Demo TV. UI tests may
    /// reach mock TVs on the loopback address (DEBUG builds only).
    var discoveryDependencies: DiscoveryDependencies {
        DiscoveryDependencies(
            discovery: discovery,
            supportedProtocols: supportedProtocols,
            isDemoAvailable: isDemoAvailable,
            allowsLoopbackAddresses: options.isUITesting
        )
    }

    nonisolated static func supportedProtocols(
        of adapters: [any TVAdapter.Type],
        isDisabled: (TVProtocol) -> Bool
    ) -> Set<TVProtocol> {
        Set(adapters.map { $0.tvProtocol }.filter { $0 != .demo && !isDisabled($0) })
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

/// The parts of a live launch that reach outside the app: the backend's HTTP client, TV discovery
/// on the local network, and the store for the signed-in backend user id (nil when signed out).
struct LiveServices {
    var http: @MainActor () -> any HTTPClient
    var discovery: @MainActor () -> any TVDiscovering
    var purchases: @MainActor (_ appUserID: String?) -> any PurchaseProviding
}

extension AppEnvironment {
    /// Prepares local storage for this launch and builds the environment with `live`. UI tests
    /// (DEBUG builds only) use the in-process stub backend, a fixed TV list and the stub store instead.
    static func launch(
        configuration: AppConfiguration,
        options: LaunchOptions,
        live: LiveServices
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
            onboardingProgress: UserDefaultsOnboardingProgressStore(),
            discovery: live.discovery(),
            adapters: liveAdapters,
            http: live.http(),
            purchases: live.purchases
        )
    }

    /// The adapters of the shipping app, registered as each brand lands.
    static let liveAdapters: [any TVAdapter.Type] = []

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

    /// The UI-test environment: the in-process stub backend, and the session and first-run progress
    /// in memory, so a test never touches the network, the Keychain or the user's data. A user who
    /// starts signed in has finished the first run. Unit tests pass a directory of their own.
    static func uiTesting(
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
        let finished = OnboardingProgress(hasSeenWelcome: true, hasSeenLocalNetworkExplainer: true, isCompleted: true)
        let progress = options.startsSignedIn ? finished : OnboardingProgress()
        return AppEnvironment(
            configuration: configuration,
            options: options,
            storage: storage,
            tokenStore: tokenStore,
            onboardingProgress: InMemoryOnboardingProgressStore(progress),
            discovery: StaticTVDiscovery(devices: []),
            adapters: [],
            http: stub,
            // Made-up stub accounts never reach RevenueCat or the App Store.
            purchases: { _ in StubPurchaseProvider() }
        )
    }

    /// The token store's form of the stub's launch session, with the free window and the server
    /// clock of its sign-in, so a launch knows the account's access offline as in production.
    static func storedSession(_ seed: StubBackend.SeededSession) -> StoredSession {
        StoredSession(
            accessToken: seed.accessToken,
            refreshToken: seed.refreshToken,
            accessTokenExpiresAt: seed.issuedAt.addingTimeInterval(StubBackend.accessTokenLifetime),
            refreshTokenExpiresAt: seed.issuedAt.addingTimeInterval(StubBackend.refreshTokenLifetime),
            user: BackendUser(
                id: seed.account.id,
                email: seed.account.email,
                createdAt: seed.account.createdAt,
                firstLoginAt: seed.account.firstLoginAt,
                trialEndsAt: seed.account.trialEndsAt
            ),
            serverTime: ServerTimeObservation(serverTime: seed.issuedAt, receivedAt: seed.issuedAt)
        )
    }
    #endif
}
