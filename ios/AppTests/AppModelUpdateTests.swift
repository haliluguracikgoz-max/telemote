import BackendClient
import Foundation
import PairingFeature
import RemoteCore
import Testing

@testable import Telemote

/// The server's minimum version (`minimumAppVersion` in `GET /v1/config`): a build older than it
/// shows only the update screen, from the cached configuration at launch or after a revalidation,
/// and a lowered minimum gives the app back.
@MainActor
@Suite("App model: minimum version")
struct AppModelUpdateTests: AppModelTesting {
    private let demo = TVDevice(tvProtocol: .demo, name: "Demo TV", host: "demo")
    private let newerMinimum = LaunchOptions.Argument.stubMinimumVersionPrefix + "99.0"

    @Test func theFirstReleaseNeedsNoUpdate() async {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        await model.refreshRemoteConfig()
        #expect(!model.isUpdateRequired)
        #expect(model.screen == .remote(demo))
    }

    @Test func aNewerMinimumAsksForAnUpdate() async {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn, newerMinimum])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        // Nothing is cached on a first launch: the remote opens at once.
        #expect(!model.isUpdateRequired)

        await model.refreshRemoteConfig()
        #expect(model.isUpdateRequired)
    }

    @Test func theCachedMinimumAppliesAtLaunchWithoutTheNetwork() throws {
        let environment = try makeEnvironment(cachedMinimum: "99.0")
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        #expect(model.isUpdateRequired)
    }

    @Test func becomingTooOldClosesWhatWasOpen() async {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn, newerMinimum])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        model.isSettingsPresented = true
        model.isPaywallPresented = true
        model.troubleshooting = TroubleshootingRequest(
            context: TroubleshootingContext(entryPoint: .remote, tvProtocol: .demo, issue: .unauthorized),
            device: demo
        )

        await model.refreshRemoteConfig()
        #expect(model.isUpdateRequired)
        #expect(!model.isSettingsPresented)
        #expect(!model.isPaywallPresented)
        #expect(model.troubleshooting == nil)
    }

    /// Too old at launch, then back in the foreground after the operator lowered the minimum: the
    /// revalidation lifts the update screen.
    @Test func aLoweredMinimumGivesTheAppBack() async throws {
        let environment = try makeEnvironment(cachedMinimum: "99.0", [LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        #expect(model.isUpdateRequired)

        await model.didBecomeActive()
        #expect(!model.isUpdateRequired)
        #expect(model.screen == .remote(demo))
    }

    /// The UI-test environment on a data directory that already holds a configuration asking for
    /// `minimum`, as an earlier launch left it. The stub backend serves its own minimum, the first
    /// release, unless `arguments` say otherwise.
    private func makeEnvironment(cachedMinimum minimum: String, _ arguments: [String] = []) throws -> AppEnvironment {
        let directory = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        let storage = StorageLocation(directory: directory, isShared: false)
        try storage.prepare()
        let cached = RemoteConfigSnapshot(config: RemoteConfig(minimumAppVersion: minimum), etag: "\"cached\"")
        try JSONEncoder().encode(cached).write(to: directory.appending(path: "remote-config.json"))
        var launchArguments = ["Telemote", LaunchOptions.Argument.uiTesting, LaunchOptions.Argument.stubBackend]
        launchArguments += arguments
        return AppEnvironment.uiTesting(
            configuration: .main,
            options: LaunchOptions(arguments: launchArguments),
            storage: storage
        )
    }
}
