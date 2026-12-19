import AndroidTVRemote
import BackendClient
import DemoTV
import Entitlements
import Foundation
import LGWebOS
import OnboardingFeature
import ProtocolSupport
import RemoteCore
import RemoteFeature
import RokuECP
import SamsungTizen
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
    /// Tells the session whether a TV that does not answer is on (#28); nil where nothing may listen
    /// on the network. UI tests get nil, or a stub for a TV that does not respond.
    let presence: (any TVPresence)?
    /// The brand adapters this build registers, one per protocol.
    let adapters: [any TVAdapter.Type]
    /// TV secrets (tokens, client keys, certificate pins): the Keychain in the shared access group,
    /// or memory in UI tests.
    let credentials: any CredentialStore
    /// The client certificates that brand adapters use for mutual TLS, kept in the Keychain.
    let clientIdentities: any ClientIdentityProviding
    /// The saved TVs and the last used one, read at once from the storage directory.
    let devices: DeviceRepository
    /// The connection to the active TV: connect, pair, wake, reconnect after the foreground, send.
    let sessions: SessionManager
    /// The store: RevenueCat, the in-process stub in UI tests, or none when the build has no usable
    /// key (the paywall then says purchases are unavailable).
    let purchases: any PurchaseProviding
    /// The signed-in account's access (ADR 0002): the free window and the subscription. It starts
    /// from its cache and the stored session, so a cold start knows the gate without the network.
    let access: AccessService
    /// Apple Ads measurement (#23): the user's choice, kept on this device, and the App Store
    /// storefront's country. Onboarding's consent step, the Settings switch and the store share this
    /// one instance, and every change goes through it, so the store starts collecting at a grant.
    let measurement: MeasurementConsent
    /// The App Store rating prompt (#23): what it counted on this device and when it last asked.
    /// Every remote gets this one instance, and the app model tells it what covers the remote.
    let reviewPrompter: ReviewPrompter
    /// Consented usage events and MetricKit diagnostics (ADR 0004, #25), with the user's answer.
    /// Onboarding's question, the Settings switch and every event go through this one instance.
    let analytics: UsageAnalytics

    /// - Parameters:
    ///   - makeDiscovery: builds TV discovery, which knows the saved TVs.
    ///   - presence: hears a TV that is on although it does not answer, so the remote asks for a
    ///     restart instead of calling it off (#28). Without it every such TV looks off.
    ///   - tv: what the brand adapters use: transports, client identities, TV secrets, client name.
    ///   - identities: what tells each saved TV apart, kept through a reinstall like its secrets (#29).
    ///   - measurement: the Apple Ads measurement consent that the whole app shares.
    ///   - reviewRecords: where the rating prompt keeps its record between launches.
    ///   - usageSharing: where the answer to "Share usage and diagnostics" is kept.
    ///   - diagnostics: MetricKit, or nil where no payload should be forwarded (tests).
    ///   - makePurchases: builds the store for the signed-in backend user id (nil when signed out)
    ///     and `measurement`, once, before anything else touches purchases. RevenueCat collects the
    ///     Apple Ads attribution token while `measurement` allows it.
    init(
        configuration: AppConfiguration,
        options: LaunchOptions,
        storage: StorageLocation,
        tokenStore: any TokenStore,
        onboardingProgress: any OnboardingProgressStore,
        discovery makeDiscovery: @MainActor (_ devices: DeviceRepository) -> any TVDiscovering,
        presence: (any TVPresence)? = nil,
        adapters: [any TVAdapter.Type],
        tv: AdapterDependencies,
        identities: any DeviceIdentityIndex = InMemoryDeviceIdentityIndex(),
        http: any HTTPClient,
        measurement: MeasurementConsent,
        reviewRecords: any ReviewRecordStore,
        usageSharing: any UsageSharingChoiceStoring = InMemoryUsageSharingChoiceStore(),
        diagnostics: (any DiagnosticsSource)? = nil,
        purchases makePurchases: @MainActor (String?, MeasurementConsent) -> any PurchaseProviding
    ) {
        self.configuration = configuration
        self.options = options
        self.storage = storage
        self.tokenStore = tokenStore
        self.onboardingProgress = onboardingProgress
        self.measurement = measurement
        reviewPrompter = ReviewPrompter(store: reviewRecords, appVersion: configuration.appVersion)
        self.adapters = adapters
        credentials = tv.credentials
        clientIdentities = tv.clientIdentities
        let devices = DeviceRepository(
            directory: storage.directory,
            credentials: tv.credentials,
            identities: identities
        )
        self.devices = devices
        discovery = makeDiscovery(devices)
        self.presence = presence
        let backend = BackendClient(
            configuration: AppEnvironment.backendConfiguration(for: configuration),
            http: http,
            tokenStore: tokenStore
        )
        self.backend = backend
        let remoteConfig = RemoteConfigStore(fileURL: storage.directory.appending(path: "remote-config.json"))
        self.remoteConfig = remoteConfig
        // The session saves what a TV reports about itself (name, model, MAC address) to `devices`.
        sessions = SessionManager(
            factory: AppTVControllerFactory(adapters: adapters, dependencies: tv, killSwitches: remoteConfig),
            killSwitches: remoteConfig,
            waker: WakeOnLANWaker(datagrams: tv.datagrams),
            presence: presence,
            devices: devices
        )
        let storedUser = backend.storedUser()
        let purchases = makePurchases(storedUser?.id, measurement)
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
        analytics = UsageAnalytics(
            consent: UsageSharingConsent(store: usageSharing),
            sender: backend,
            client: backend.telemetryClient(
                osVersion: AppEnvironment.osVersion,
                environment: nil,
                locale: Bundle.main.preferredLocalizations.first
            ),
            directory: storage.directory.appending(path: "analytics", directoryHint: .isDirectory),
            serverNow: { access.serverNow() },
            diagnosticsSource: diagnostics
        )
    }

    /// The system version for usage events and diagnostics, e.g. `26.1.0`.
    nonisolated static var osVersion: String {
        let version = ProcessInfo.processInfo.operatingSystemVersion
        return "\(version.majorVersion).\(version.minorVersion).\(version.patchVersion)"
    }

    /// Removes everything the app keeps on this phone after the account was deleted: the connection
    /// to the TV, the saved TVs with their secrets, the client identities, caches and other files,
    /// and the first-run progress. The installation stays marked as launched, so a session started
    /// after the deletion survives the next launch. The Apple Ads measurement choice and the rating
    /// prompt's record stay too: device records without personal data. Clearing the choice would
    /// turn a "declined" back on outside the consent regions, and clearing the record could ask
    /// for the same version's rating twice. The usage-sharing answer stays as well; the usage events
    /// and diagnostics still waiting are deleted.
    func wipeLocalData() async {
        analytics.discardQueued()
        await sessions.disconnect()
        try? await devices.removeAll()
        await removeTVSecrets()
        try? storage.removeAll()
        try? storage.prepare()
        _ = InstallMarker(directory: storage.directory).recordLaunch()
        onboardingProgress.save(OnboardingProgress())
    }

    /// The client identities a brand shares between all its TVs: kept when one TV is forgotten,
    /// deleted with the account.
    static let sharedClientIdentityLabels = [AndroidTVRemoteAdapter.clientIdentityLabel]

    /// Deletes the TV secrets that no saved TV owned (a pairing that was never saved; Keychain
    /// items outlive the app) and the client identities that brands share between their TVs.
    private func removeTVSecrets() async {
        if let keychain = credentials as? KeychainCredentialStore {
            try? await keychain.removeAll()
        }
        for label in AppEnvironment.sharedClientIdentityLabels {
            try? await clientIdentities.deleteIdentity(label: label)
        }
    }

    /// The brands discovery offers: the registered adapters' protocols that the remote
    /// configuration does not switch off. The Demo TV is offered on its own.
    var supportedProtocols: Set<TVProtocol> {
        AppEnvironment.supportedProtocols(of: adapters) { remoteConfig.isDisabledNow($0) }
    }

    /// True when the Demo TV can be opened: its adapter (remote's `DemoTVAdapter`) is registered.
    /// Until then discovery hides the Demo TV card, so it never leads to a screen that does not exist.
    var isDemoAvailable: Bool {
        adapters.contains { $0.tvProtocol == .demo }
    }

    /// The Demo TV's record, named in the user's language.
    static func demoDevice() -> TVDevice {
        DemoTVController.makeDevice(name: String(localized: L10n.Demo.deviceName))
    }

    /// The TV the remote opens with at launch: the last used saved TV (the Demo TV named in the
    /// current language), or the TV that a UI test starts with (`startingTV(for:)`).
    var launchDevice: TVDevice? {
        var device = devices.saved.lastUsed
        #if DEBUG
        device = device ?? AppEnvironment.startingTV(for: options)
        #endif
        if device?.tvProtocol == .demo {
            device = AppEnvironment.demoDevice()
        }
        return device
    }

    /// What discovery needs: the TVs it finds, the brands it offers and the Demo TV. UI tests may
    /// reach mock TVs on the loopback address, and give up a search after 15 seconds instead of 5
    /// minutes (#28), which no UI test can wait for (DEBUG builds only).
    var discoveryDependencies: DiscoveryDependencies {
        DiscoveryDependencies(
            discovery: discovery,
            supportedProtocols: supportedProtocols,
            isDemoAvailable: isDemoAvailable,
            allowsLoopbackAddresses: options.isUITesting,
            timings: options.isUITesting ? .short : .standard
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
        let tv = tvDependencies(
            credentials: KeychainCredentialStore(accessGroup: accessGroup),
            clientIdentities: KeychainClientIdentityProvider(accessGroup: accessGroup),
            configuration: configuration
        )
        let measurement = MeasurementConsent(store: UserDefaultsMeasurementChoiceStore())
        readStorefront(into: measurement)
        let environment = AppEnvironment(
            configuration: configuration,
            options: options,
            storage: storage,
            tokenStore: tokenStore,
            onboardingProgress: UserDefaultsOnboardingProgressStore(),
            discovery: live.discovery,
            presence: live.presence,
            adapters: liveAdapters,
            tv: tv,
            // Beside the TVs' secrets: a reinstalled app finds a TV's old id and pairs it under that
            // id, so the TV does not ask to be allowed again (#29).
            identities: KeychainDeviceIdentityIndex(accessGroup: accessGroup),
            http: live.http(),
            measurement: measurement,
            reviewRecords: FileReviewRecordStore(fileURL: storage.reviewRecordFile),
            usageSharing: UserDefaultsUsageSharingChoiceStore(),
            diagnostics: MetricKitDiagnostics(),
            purchases: live.purchases
        )
        readBuildEnvironment(into: environment.analytics)
        return environment
    }

    /// Tells usage events and diagnostics where this build comes from (the App Store, TestFlight or
    /// Xcode) once StoreKit knows; until then they leave it out.
    static func readBuildEnvironment(into analytics: UsageAnalytics) {
        Task {
            analytics.setEnvironment(await BuildEnvironment.current())
        }
    }

    /// Asks StoreKit once for the App Store storefront's country. Until it answers, measurement
    /// treats the storefront as one that needs consent, so at worst the consent step shows.
    static func readStorefront(into measurement: MeasurementConsent) {
        Task {
            let country = await PurchaseServices.storefrontCountry()
            measurement.updateStorefront(country: country)
        }
    }

    /// The adapters of the shipping app, one per protocol: the brands registered as each lands, and
    /// the Demo TV (the session and the Demo TV screen share it through `DemoTVStation.shared`).
    static let liveAdapters: [any TVAdapter.Type] = [
        RokuECPAdapter.self,
        AndroidTVRemoteAdapter.self,
        SamsungTizenAdapter.self,
        LGWebOSAdapter.self,
        DemoTVAdapter.self,
    ]

    /// The Network.framework transports for the brand adapters, with `credentials`, the client
    /// identities for mutual TLS, and the name the TV shows for this remote.
    static func tvDependencies(
        credentials: any CredentialStore,
        clientIdentities: any ClientIdentityProviding,
        configuration: AppConfiguration
    ) -> AdapterDependencies {
        AdapterDependencies(
            // Frames up to 8 MiB: an LG TV's answers (a long channel list) can pass the 4 MiB
            // default, and a frame over the limit drops the connection.
            webSockets: NWWebSocketConnector(options: .init(maximumMessageSize: 8 << 20)),
            http: URLSessionHTTPClient(),
            streams: NWStreamConnector(),
            // Wake-on-LAN goes to the TV's last known address and to that subnet's directed
            // broadcast, which the multicast entitlement allows (`WakeOnLANWaker`).
            datagrams: NWDatagramSender(directedBroadcastAllowed: true),
            clientIdentities: clientIdentities,
            credentials: credentials,
            clientName: ClientName.current(appName: configuration.appName)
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

    /// The UI-test environment: the in-process stub backend, and the session, the first-run progress,
    /// the measurement choice, the rating prompt's record and the TV secrets in memory, so a test
    /// never reaches the backend or the user's data. Nothing looks for TVs or listens to them on the
    /// network: the TV list finds what `stubDiscovery(for:)` says, and only the stub TV can announce
    /// itself. Unit tests pass a directory of their own, and may pass a store of their own (`store`)
    /// in place of the stub's (`stubPurchases(for:)`) and TV identities of their own (`identities`).
    static func uiTesting(
        configuration: AppConfiguration,
        options: LaunchOptions,
        storage: StorageLocation,
        store: (any PurchaseProviding)? = nil,
        identities: any DeviceIdentityIndex = InMemoryDeviceIdentityIndex()
    ) -> AppEnvironment {
        var behavior = StubBackend.Behavior(
            emailUnavailable: options.stubEmailUnavailable,
            killSwitches: options.stubKillSwitches,
            freeWindowEnded: options.stubFreeWindowEnded
        )
        if let minimum = options.stubMinimumAppVersion {
            behavior.minimumAppVersion = minimum
        }
        let stub = StubBackend(behavior: behavior, signedInEmail: options.startsSignedIn ? stubEmail : nil)
        let tokenStore = InMemoryTokenStore(stub.seed.map(storedSession))
        let progress = firstRunProgress(for: options)
        // TV secrets stay in memory; the client identity gets a label of its own in the Keychain.
        let tv = tvDependencies(
            credentials: InMemoryCredentialStore(),
            clientIdentities: KeychainClientIdentityProvider(
                accessGroup: nil,
                labelPrefix: "app.telemote.ui-tests.client-identity."
            ),
            configuration: configuration
        )
        let stubTVs = stubDiscovery(for: options)
        // Made-up stub accounts never reach RevenueCat or the App Store.
        let stubStore = store ?? stubPurchases(for: options)
        let environment = AppEnvironment(
            configuration: configuration,
            options: options,
            storage: storage,
            tokenStore: tokenStore,
            onboardingProgress: InMemoryOnboardingProgressStore(progress),
            discovery: { _ in stubTVs },
            presence: options.stubTVNotResponding ? StubTVPresence() : nil,
            adapters: stubTVAdapters(for: options),
            tv: tv,
            identities: identities,
            http: stub,
            // A storefront without a consent step unless the test names one (`--stub-storefront=FRA`).
            measurement: MeasurementConsent(
                store: InMemoryMeasurementChoiceStore(),
                storefrontCountry: options.stubStorefront ?? "USA"
            ),
            // A fresh record never asks (it needs days of use), so no UI test meets Apple's prompt.
            reviewRecords: InMemoryReviewRecordStore(),
            // Events go to the stub; the answer is `usageSharingAnswer(for:)`.
            usageSharing: InMemoryUsageSharingChoiceStore(usageSharingAnswer(for: options)),
            purchases: { _, _ in stubStore }
        )
        environment.analytics.setEnvironment(.development)
        if environment.devices.saved.lastUsed == nil, let tv = startingTV(for: options) {
            // A returning user: `launchDevice` opens this TV's remote at once; the TV is saved too.
            let devices = environment.devices
            Task {
                _ = try? await devices.save(tv)
                try? await devices.markUsed(tv.id)
            }
        }
        return environment
    }

    /// The TV a returning user of a UI test used last: the Demo TV (`--demo-tv`) or the stub TV
    /// (`--stub-tv-saved`); nil for a user without a TV.
    static func startingTV(for options: LaunchOptions) -> TVDevice? {
        if options.startsWithDemoTV {
            return demoDevice()
        }
        return options.startsWithStubTV ? StubTV.saved : nil
    }

    /// What the UI-test TV list finds: no TV, the stub TV (`--stub-tv`, `--stub-tv-asks-to-pair`), three
    /// TVs of different brands named in the app's language (`--stub-tv-lineup`), or only a TV that is
    /// on the network but does not respond (`--stub-tv-not-responding`).
    static func stubDiscovery(for options: LaunchOptions) -> StaticTVDiscovery {
        if options.stubTVNotResponding {
            return StaticTVDiscovery(devices: [], unresponsiveTVs: [StubTV.unresponsive])
        }
        if options.stubTVLineup {
            return StaticTVDiscovery(devices: StubTV.lineup(language: Bundle.main.preferredLocalizations.first))
        }
        return StaticTVDiscovery(devices: options.usesStubTV ? [StubTV.device] : [])
    }

    /// The brand adapters of a UI test. With stub TVs, stand-ins that never reach a TV take the place
    /// of their brands' adapters: the stub TV does not answer, or with `--stub-tv-asks-to-pair` shows
    /// its Allow prompt and waits; the lineup's LG and Roku TVs do not answer.
    static func stubTVAdapters(for options: LaunchOptions) -> [any TVAdapter.Type] {
        guard options.usesStubTV else { return liveAdapters }
        let stubAdapter: any TVAdapter.Type = options.stubTVAsksToPair ? AskingStubTVAdapter.self : StubTVAdapter.self
        var adapters: [any TVAdapter.Type] = liveAdapters + [stubAdapter]
        if options.stubTVLineup {
            let lineupAdapters: [any TVAdapter.Type] = [UnreachableLGAdapter.self, UnreachableRokuAdapter.self]
            adapters += lineupAdapters
        }
        return adapters
    }

    /// The UI tests' store: the stub's fixed offer, or an account that already subscribes
    /// (`--stub-subscribed`, the App Store screenshots).
    static func stubPurchases(for options: LaunchOptions) -> any PurchaseProviding {
        if options.stubSubscribed {
            return SubscribedStubPurchases()
        }
        return StubPurchaseProvider()
    }

    /// The usage-sharing answer a UI test starts with: shared (`--sharing-usage`), unanswered so
    /// that onboarding asks (`--ask-usage-sharing`), or else declined, so that flows testing
    /// something else never meet the question.
    static func usageSharingAnswer(for options: LaunchOptions) -> UsageSharingConsent.Answer? {
        if options.startsSharingUsage {
            return .shared
        }
        return options.asksUsageSharing ? nil : .declined
    }

    /// The first-run progress a UI test starts with: none on a fresh install, finished for a user who
    /// starts signed in, past the value screen for one who resumes the first run.
    static func firstRunProgress(for options: LaunchOptions) -> OnboardingProgress {
        if options.resumesFirstRun {
            return OnboardingProgress(hasSeenWelcome: true)
        }
        guard options.startsSignedIn else { return OnboardingProgress() }
        return OnboardingProgress(hasSeenWelcome: true, hasSeenLocalNetworkExplainer: true, isCompleted: true)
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
