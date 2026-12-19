import BackendClient
import Entitlements
import Foundation
import OnboardingFeature
import ProtocolSupport
import RemoteCore
import Testing
import Transport

@testable import Telemote

/// The composition root as UI tests launch it. Serialized: every test resets the same UI-test
/// data directory.
@MainActor
@Suite("App environment", .serialized)
struct AppEnvironmentTests {
    @Test func uiTestsCanStartSignedInToTheStub() async throws {
        let environment = launch([LaunchOptions.Argument.signedIn])
        let user = try #require(environment.backend.storedUser())
        #expect(user.email == AppEnvironment.stubEmail)
        let current = try await environment.backend.currentUser()
        #expect(current.id == user.id)
    }

    @Test func uiTestsStartSignedOutByDefault() {
        let environment = launch([])
        #expect(environment.backend.storedUser() == nil)
        #expect(environment.onboardingProgress.load() == OnboardingProgress())
    }

    @Test func aUserWhoStartsSignedInHasFinishedTheFirstRun() {
        let environment = launch([LaunchOptions.Argument.signedIn])
        #expect(environment.onboardingProgress.load().isCompleted)
    }

    @Test func aUITestCanResumeTheFirstRunAfterSignIn() {
        let environment = launch([LaunchOptions.Argument.resumeFirstRun])
        #expect(environment.backend.storedUser() != nil)
        #expect(environment.onboardingProgress.load() == OnboardingProgress(hasSeenWelcome: true))
    }

    @Test func theLaunchSessionKnowsTheFreeWindow() throws {
        let now = Date()
        let open = try #require(launch([LaunchOptions.Argument.signedIn]).backend.storedUser())
        let openEnd = try #require(open.trialEndsAt)
        #expect(openEnd > now)

        let endedArguments = [LaunchOptions.Argument.signedIn, LaunchOptions.Argument.stubFreeWindowEnded]
        let ended = try #require(launch(endedArguments).backend.storedUser())
        let endedEnd = try #require(ended.trialEndsAt)
        #expect(endedEnd < now)
        #expect(ended.firstLoginAt != nil)
    }

    @Test func theLaunchSessionKnowsTheServerClock() throws {
        let backend = launch([LaunchOptions.Argument.signedIn]).backend
        let observation = try #require(backend.storedServerTime())
        #expect(abs(observation.serverTime.timeIntervalSinceNow) < 60)
        #expect(launch([]).backend.storedServerTime() == nil)
    }

    @Test func aResetStartsLikeAFreshInstall() throws {
        let first = launch([])
        let leftover = first.storage.directory.appending(path: "leftover.json")
        try Data("{}".utf8).write(to: leftover)

        let second = launch([])
        #expect(second.storage.directory == first.storage.directory)
        #expect(!FileManager.default.fileExists(atPath: leftover.path(percentEncoded: false)))
        #expect(FileManager.default.fileExists(atPath: second.storage.directory.path(percentEncoded: false)))
    }

    @Test func wipingLocalDataKeepsTheInstallationMarked() async throws {
        let environment = launch([LaunchOptions.Argument.signedIn])
        let cache = environment.storage.directory.appending(path: "leftover-cache.json")
        try Data("{}".utf8).write(to: cache)
        let livingRoom = try await environment.devices.save(roku)
        let secret = DeviceCredentials(token: "test-token")
        try await environment.credentials.setCredentials(secret, for: livingRoom.id)

        await environment.wipeLocalData()
        #expect(!FileManager.default.fileExists(atPath: cache.path(percentEncoded: false)))
        #expect(environment.devices.saved.devices.isEmpty)
        #expect(try await environment.credentials.credentials(for: livingRoom.id) == nil)
        #expect(InstallMarker(directory: environment.storage.directory).hasLaunchedBefore)
        #expect(environment.onboardingProgress.load() == OnboardingProgress())
    }

    // MARK: - TVs

    @Test func uiTestsKeepTVSecretsInMemory() {
        #expect(launch([]).credentials is InMemoryCredentialStore)
    }

    @Test func theSavedTVsAndTheLastOneAreReadAtLaunch() async throws {
        let directory = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        try await JSONFileDeviceStore(directory: directory).save(SavedDevices(devices: [roku], lastUsedID: roku.id))

        let environment = AppEnvironment.uiTesting(
            configuration: .main,
            options: LaunchOptions(arguments: ["Telemote", LaunchOptions.Argument.uiTesting]),
            storage: StorageLocation(directory: directory, isShared: false)
        )
        #expect(environment.devices.saved.lastUsed == roku)
    }

    @Test func discoveryOffersTheShippedBrandsAndTheDemoTV() async {
        let shipped = AppEnvironment.liveAdapters.map { $0.tvProtocol }
        #expect(shipped == [.rokuECP, .androidTVRemote, .samsungTizen, .lgWebOS, .demo])
        let environment = launch([LaunchOptions.Argument.stubKillSwitchPrefix + "roku"])
        // The Demo TV is offered on its own card, not as a brand.
        #expect(environment.supportedProtocols == [.rokuECP, .androidTVRemote, .samsungTizen, .lgWebOS])
        #expect(environment.isDemoAvailable)
        #expect(environment.discoveryDependencies.allowsLoopbackAddresses)

        let backend = environment.backend
        await environment.remoteConfig.refresh { try await backend.remoteConfig(previous: $0) }
        #expect(environment.supportedProtocols == [.androidTVRemote, .samsungTizen, .lgWebOS])
    }

    @Test func uiTestsGiveUpASearchInSecondsNotMinutes() throws {
        // The app searches for up to 5 minutes (#28), which no UI test can wait for.
        #expect(launch([]).discoveryDependencies.timings == .short)

        let directory = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let notUITesting = AppEnvironment.uiTesting(
            configuration: .main,
            options: LaunchOptions(arguments: ["Telemote", LaunchOptions.Argument.stubBackend]),
            storage: StorageLocation(directory: directory, isShared: false)
        )
        #expect(notUITesting.discoveryDependencies.timings == .standard)
    }

    /// The live services that `launch(_:)` passes hear announcements, but a UI test does not use them.
    @Test func uiTestsNeverListenToTheNetworkForTVs() {
        #expect(launch([]).presence == nil)
    }

    @Test func aFreshLaunchHasNoTVToOpen() {
        #expect(launch([]).launchDevice == nil)
    }

    @Test func aSavedDemoTVOpensWithItsNameInTheCurrentLanguage() async throws {
        let directory = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        var saved = AppEnvironment.demoDevice()
        saved.name = "Name from another language"
        try await JSONFileDeviceStore(directory: directory).save(SavedDevices(devices: [saved], lastUsedID: saved.id))

        let environment = AppEnvironment.uiTesting(
            configuration: .main,
            options: LaunchOptions(arguments: ["Telemote", LaunchOptions.Argument.uiTesting]),
            storage: StorageLocation(directory: directory, isShared: false)
        )
        #expect(environment.launchDevice == AppEnvironment.demoDevice())
    }

    @Test func aUITestCanStartAsAReturningDemoTVUser() async {
        let environment = launch([LaunchOptions.Argument.signedIn, LaunchOptions.Argument.demoTV])
        let demo = AppEnvironment.demoDevice()
        #expect(environment.launchDevice == demo)
        // Saved too, so the TV menu lists it.
        await waitUntil { environment.devices.saved.lastUsed?.id == demo.id }
    }

    @Test func stubKillSwitchesApplyAfterTheFirstRefresh() async {
        let environment = launch([LaunchOptions.Argument.stubKillSwitchPrefix + "samsung"])
        let backend = environment.backend
        #expect(environment.remoteConfig.isDisabledNow(.samsungTizen) == false)
        await environment.remoteConfig.refresh { try await backend.remoteConfig(previous: $0) }
        #expect(environment.remoteConfig.isDisabledNow(.samsungTizen))
        #expect(environment.remoteConfig.isDisabledNow(.lgWebOS) == false)
    }

    @Test func theFirstLaunchOfAnInstallationClearsALeftoverSession() throws {
        let directory = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let marker = InstallMarker(directory: directory)
        let tokenStore = InMemoryTokenStore(session())

        AppEnvironment.clearLeftovers(of: marker, tokenStore: tokenStore)
        #expect(try tokenStore.load() == nil)

        try tokenStore.save(session())
        AppEnvironment.clearLeftovers(of: marker, tokenStore: tokenStore)
        #expect(try tokenStore.load() != nil)
    }

    @Test func discoveryOffersTheRegisteredBrandsThatAreNotSwitchedOff() {
        let adapters: [any TVAdapter.Type] = [FakeSamsungAdapter.self, FakeDemoAdapter.self]
        let offered = AppEnvironment.supportedProtocols(of: adapters) { _ in false }
        #expect(offered == [.samsungTizen])
        let switchedOff = AppEnvironment.supportedProtocols(of: adapters) { $0 == .samsungTizen }
        #expect(switchedOff.isEmpty)
        let unregistered = AppEnvironment.supportedProtocols(of: []) { _ in false }
        #expect(unregistered.isEmpty)
    }

    // MARK: - Access

    @Test func uiTestsUseTheStubStore() {
        #expect(launch([]).purchases is StubPurchaseProvider)
    }

    @Test func aUITestCanStartWithAnAccountThatSubscribes() async throws {
        let environment = launch([LaunchOptions.Argument.signedIn, LaunchOptions.Argument.stubSubscribed])
        #expect(environment.purchases is SubscribedStubPurchases)
        let linked = try await environment.purchases.logIn(appUserID: "test-user")
        #expect(linked.isActive)
        let status = try await environment.purchases.premiumStatus()
        #expect(status.isActive)
    }

    @Test func aSignedOutLaunchHasNoAccount() {
        let access = launch([]).access
        #expect(access.userID == nil)
        #expect(access.state == .unknown)
    }

    @Test func theLaunchSessionOpensItsFreeWindowWithoutTheNetwork() throws {
        let environment = launch([LaunchOptions.Argument.signedIn])
        let user = try #require(environment.backend.storedUser())
        let endsAt = try #require(user.trialEndsAt)
        #expect(environment.access.userID == user.id)
        #expect(environment.access.state == .freeWindow(endsAt: endsAt))
    }

    @Test func anEndedFreeWindowLocksTheAppWithoutTheNetwork() {
        let arguments = [LaunchOptions.Argument.signedIn, LaunchOptions.Argument.stubFreeWindowEnded]
        #expect(launch(arguments).access.state == .locked(.freeWindowEnded))
    }

    @Test func aBuildWithoutABackendAddressStillLaunches() {
        let configuration = AppEnvironment.backendConfiguration(for: AppConfiguration(infoDictionary: [:]))
        #expect(configuration.baseURL.host() == "backend.invalid")
        #expect(configuration.appVersion == "0")
    }

    // MARK: - Apple Ads measurement

    @Test func uiTestsMeasureAsOutsideTheConsentRegionsByDefault() {
        let measurement = launch([]).measurement
        #expect(measurement.storefrontCountry == "USA")
        #expect(measurement.choice == .notAsked)
        #expect(!measurement.needsPrompt)
        #expect(measurement.mayCollect)
    }

    @Test func aUITestCanStartInAConsentRegion() {
        let measurement = launch([LaunchOptions.Argument.stubStorefrontPrefix + "FRA"]).measurement
        #expect(measurement.storefrontCountry == "FRA")
        #expect(measurement.needsPrompt)
        #expect(!measurement.mayCollect)
    }

    // MARK: - Helpers

    private func launch(_ extraArguments: [String]) -> AppEnvironment {
        var arguments = ["Telemote", LaunchOptions.Argument.uiTesting, LaunchOptions.Argument.stubBackend]
        arguments += [LaunchOptions.Argument.resetState] + extraArguments
        return AppEnvironment.launch(
            configuration: .main,
            options: LaunchOptions(arguments: arguments),
            live: LiveServices(
                http: { UnusedTransport() },
                discovery: { _ in StaticTVDiscovery(devices: []) },
                presence: StubTVPresence(),
                purchases: { _, _ in UnavailablePurchases() }
            )
        )
    }

    /// A saved Roku TV on the local network (test data).
    private let roku = TVDevice(tvProtocol: .rokuECP, name: "Living room", host: "192.168.1.20")

    private func session() -> StoredSession {
        StoredSession(
            accessToken: "test-access",
            refreshToken: "test-refresh",
            accessTokenExpiresAt: Date().addingTimeInterval(900),
            refreshTokenExpiresAt: Date().addingTimeInterval(3_600),
            user: BackendUser(id: "test-user", email: AppEnvironment.stubEmail)
        )
    }
}

/// The transports the brand adapters get, as every launch builds them.
@MainActor
@Suite("Live TV transports")
struct LiveTVTransportTests {
    /// The app holds the multicast entitlement, so Wake-on-LAN may also reach the directed broadcast
    /// of the TV's subnet: a TV whose address changed while it slept still wakes.
    @Test func wakeOnLANMayUseTheDirectedBroadcast() throws {
        let dependencies = AppEnvironment.tvDependencies(
            credentials: InMemoryCredentialStore(),
            clientIdentities: UnusedTransport(),
            configuration: .main
        )
        let sender = try #require(dependencies.datagrams as? NWDatagramSender)
        #expect(sender.directedBroadcastAllowed)
    }
}
