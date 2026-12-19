import Discovery
import OnboardingFeature
import RemoteCore
import RemoteFeature
import Testing

@testable import Telemote

/// A TV that is on the network but does not respond (#28): who listens to its announcements, and what
/// the TV list and the remote make of them on the UI-test composition root, with the real list and
/// session logic. The UI tests open both screens the same way (`UnresponsiveTVUITests`).
@MainActor
@Suite("TV that does not respond")
struct UnresponsiveTVTests: AppModelTesting {
    // MARK: - Who listens

    /// A real launch listens on the network, like its discovery.
    @Test func aRealLaunchHearsAnnouncements() {
        let live = LiveServices.live(configuration: .main, options: .standard)
        #expect(live.presence is AnnouncementPresence)
    }

    /// A UI test listens to nothing, with the Demo TV or a stub TV too.
    @Test(arguments: [
        LaunchOptions.Argument.demoTV,
        LaunchOptions.Argument.stubTV,
        LaunchOptions.Argument.stubTVSaved,
        nil,
    ])
    func aUITestHearsNothing(_ argument: String?) {
        let environment = makeEnvironment([argument].compactMap { $0 })
        defer { remove(environment) }
        #expect(environment.presence == nil)
    }

    /// Only for the TV that does not respond a stub takes the network's place. It hears that TV alone.
    @Test func aStubHearsTheTVThatDoesNotRespond() async throws {
        let environment = makeEnvironment([LaunchOptions.Argument.stubTVNotResponding])
        defer { remove(environment) }
        let presence = try #require(environment.presence as? StubTVPresence)
        #expect(await presence.isAnnouncing(StubTV.saved))
        let anotherTV = TVDevice(tvProtocol: .samsungTizen, name: "Den", host: "192.0.2.20")
        #expect(await presence.isAnnouncing(anotherTV) == false)
    }

    // MARK: - TV list

    /// The list finds only this TV. It says to restart it and offers no TV to pair, and its help is
    /// about this TV.
    @Test func theTVListSaysToRestartTheTV() async throws {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn, LaunchOptions.Argument.stubTVNotResponding])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: environment.launchDevice)
        #expect(model.screen == .setup)
        let list = try #require(model.setupList)
        let scanning = Task { await list.run() }
        defer { scanning.cancel() }

        await waitUntil { list.phase == .notResponding }
        #expect(list.unresponsiveTVs == [StubTV.unresponsive])
        #expect(list.tvs.isEmpty)

        list.needHelpTapped()
        #expect(model.troubleshooting?.device == StubTV.unresponsive.device)
    }

    // MARK: - Remote

    @Test func aUITestCanStartWithTheSavedStubTV() async {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn, LaunchOptions.Argument.stubTVSaved])
        defer { remove(environment) }
        #expect(environment.launchDevice == StubTV.saved)
        // Saved too, so the TV menu lists it.
        await waitUntil { environment.devices.saved.lastUsed?.id == StubTV.saved.id }
    }

    /// The session tries to connect for about ten seconds, the TV announces itself all the while, and
    /// the remote says to restart it.
    @Test func theRemoteSaysToRestartATVThatAnnouncesItself() async throws {
        let environment = makeEnvironment([
            LaunchOptions.Argument.signedIn,
            LaunchOptions.Argument.stubTVSaved,
            LaunchOptions.Argument.stubTVNotResponding,
        ])
        defer { remove(environment) }
        try await expectRemote(in: environment, toShow: .unreachable)
        #expect(environment.sessions.state.connection == .failed(.unreachable))
    }

    /// Without announcements the same TV looks off. The phone cannot turn it on: its MAC address is not
    /// known.
    @Test func theRemoteCallsASilentTVOff() async throws {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn, LaunchOptions.Argument.stubTVSaved])
        defer { remove(environment) }
        try await expectRemote(in: environment, toShow: .asleep(canWake: false))
        #expect(environment.sessions.state.connection == .asleep)
    }

    /// Opens the remote of the TV the launch starts with. It shows the TV's controls, until the
    /// session's attempts to connect lead to `panel`. The time limit leaves room for a slow CI machine.
    private func expectRemote(in environment: AppEnvironment, toShow panel: RemotePanel) async throws {
        let model = AppModel(environment: environment, lastDevice: environment.launchDevice)
        #expect(model.screen == .remote(StubTV.saved))
        let remote = try #require(model.remote)
        #expect(remote.panel == nil)
        let running = Task { await model.runRemote(remote) }
        defer { running.cancel() }
        await waitUntil(timeout: .seconds(40)) { remote.panel == panel }
    }
}
