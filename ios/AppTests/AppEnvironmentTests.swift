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

    @Test func wipingLocalDataKeepsTheInstallationMarked() throws {
        let environment = launch([LaunchOptions.Argument.signedIn])
        let savedTVs = environment.storage.directory.appending(path: "devices.json")
        try Data("[]".utf8).write(to: savedTVs)

        environment.wipeLocalData()
        #expect(!FileManager.default.fileExists(atPath: savedTVs.path(percentEncoded: false)))
        #expect(InstallMarker(directory: environment.storage.directory).hasLaunchedBefore)
        #expect(environment.onboardingProgress.load() == OnboardingProgress())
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

    @Test func uiTestsOfferNoBrandsAndNoDemoTVUntilTheirAdaptersLand() {
        let environment = launch([])
        #expect(environment.supportedProtocols.isEmpty)
        #expect(!environment.isDemoAvailable)
        #expect(environment.discoveryDependencies.allowsLoopbackAddresses)
    }

    // MARK: - Access

    @Test func uiTestsUseTheStubStore() {
        #expect(launch([]).purchases is StubPurchaseProvider)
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

    // MARK: - Helpers

    private func launch(_ extraArguments: [String]) -> AppEnvironment {
        var arguments = ["Telemote", LaunchOptions.Argument.uiTesting, LaunchOptions.Argument.stubBackend]
        arguments += [LaunchOptions.Argument.resetState] + extraArguments
        return AppEnvironment.launch(
            configuration: .main,
            options: LaunchOptions(arguments: arguments),
            live: LiveServices(
                http: { UnusedTransport() },
                discovery: { StaticTVDiscovery(devices: []) },
                purchases: { _ in UnavailablePurchases() }
            )
        )
    }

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
