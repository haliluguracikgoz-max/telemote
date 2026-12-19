import ProtocolSupport
import RemoteCore
import Testing

@testable import Telemote

/// The UI tests' stub TV (`--stub-tv`): the list finds it, and it never answers, or with
/// `--stub-tv-asks-to-pair` it asks to be allowed and waits.
@Suite("Stub TV")
struct StubTVTests {
    @Test func itsAdapterTakesTheRealOnesPlace() async throws {
        let factory = AppTVControllerFactory(
            adapters: [FakeSamsungAdapter.self, StubTVAdapter.self],
            dependencies: .unused,
            killSwitches: FixedKillSwitches()
        )
        let controller = try await factory.makeController(for: StubTV.device)
        #expect(controller is UnreachableTVController)
        #expect(controller.device == StubTV.device)
    }

    @Test func connectingFailsAsIfTheTVDidNotAnswer() async {
        let controller = UnreachableTVController(device: StubTV.device)
        await #expect(throws: TVError.unreachable) {
            try await controller.connect(pairing: nil)
        }
        let state = await controller.state
        #expect(state.connection == .failed(.unreachable))
    }

    @Test func theAskingTVsAdapterTakesTheRealOnesPlaceToo() async throws {
        let factory = AppTVControllerFactory(
            adapters: [FakeSamsungAdapter.self, AskingStubTVAdapter.self],
            dependencies: .unused,
            killSwitches: FixedKillSwitches()
        )
        let controller = try await factory.makeController(for: StubTV.device)
        #expect(controller is AskingTVController)
        #expect(controller.device == StubTV.device)
    }

    @Test(.timeLimit(.minutes(1)))
    func theAskingTVShowsItsPromptUntilCancelled() async {
        let controller = AskingTVController(device: StubTV.device)
        let (prompts, shown) = AsyncStream.makeStream(of: PairingPrompt.self)
        let attempt = Task {
            defer { shown.finish() }
            try await controller.connect(pairing: PromptRecorder(shown: shown))
        }
        var iterator = prompts.makeAsyncIterator()
        let prompt = await iterator.next()
        #expect(prompt == PairingPrompt.acceptOnTV)
        let waiting = await controller.state
        #expect(waiting.connection == .pairing(.acceptOnTV))

        // Cancel, a countdown that ran out and a closed screen all cancel the attempt.
        attempt.cancel()
        await #expect(throws: TVError.cancelled) {
            try await attempt.value
        }
        let ended = await controller.state
        #expect(ended.connection == .disconnected)
    }

    @Test func theAskingTVNeedsThePairingScreen() async {
        let controller = AskingTVController(device: StubTV.device)
        await #expect(throws: TVError.pairingRequired) {
            try await controller.connect(pairing: nil)
        }
    }

    @Test func itsAddressCannotBeARealTV() {
        // 192.0.2.0/24 is reserved for documentation (RFC 5737).
        let hosts = [StubTV.device.host, StubTV.saved.host, StubTV.unresponsive.host]
        #expect(hosts.allSatisfy { $0.hasPrefix("192.0.2.") })
    }

    @Test func theLineupHasThreeBrandsAtAddressesNoTVCanHave() {
        let lineup = StubTV.lineup(language: "en")
        let brands: Set<TVProtocol> = [.samsungTizen, .lgWebOS, .rokuECP]
        #expect(Set(lineup.map(\.tvProtocol)) == brands)
        #expect(Set(lineup.map(\.id.rawValue)).count == 3)
        #expect(lineup.allSatisfy { $0.host.hasPrefix("192.0.2.") })
    }

    @Test func theLineupIsNamedInTheAppLanguage() {
        let english = StubTV.lineup(language: "en").map(\.name)
        #expect(english == ["Living Room TV", "Bedroom TV", "Kitchen TV"])
        #expect(StubTV.lineup(language: "tr").map(\.name) == ["Salon TV", "Yatak Odası TV", "Mutfak TV"])
        #expect(StubTV.lineup(language: "de").map(\.name) == english)
        #expect(StubTV.lineup(language: nil).map(\.name) == english)
    }
}

/// The UI-test environment picks the stub TV's adapter from the launch arguments.
@MainActor
@Suite("Stub TV in the UI-test environment")
struct StubTVEnvironmentTests: AppModelTesting {
    @Test func theStubTVDoesNotAnswer() async throws {
        let environment = makeEnvironment([LaunchOptions.Argument.stubTV])
        defer { remove(environment) }
        let controller = try await environment.sessions.makePairingController(for: StubTV.device)
        #expect(controller is UnreachableTVController)
    }

    @Test func theAskingStubTVAsksToBeAllowed() async throws {
        let environment = makeEnvironment([LaunchOptions.Argument.stubTVAsksToPair])
        defer { remove(environment) }
        let controller = try await environment.sessions.makePairingController(for: StubTV.device)
        #expect(controller is AskingTVController)
    }

    @Test func theLineupsTVsDoNotAnswer() async throws {
        let environment = makeEnvironment([LaunchOptions.Argument.stubTVLineup])
        defer { remove(environment) }
        let lineup = AppEnvironment.stubDiscovery(for: environment.options).devices
        #expect(lineup.count == 3)
        for device in lineup {
            let controller = try await environment.sessions.makePairingController(for: device)
            #expect(controller is UnreachableTVController)
        }
    }
}

/// Passes on the prompts a controller shows, and answers no code.
private struct PromptRecorder: PairingInteraction {
    let shown: AsyncStream<PairingPrompt>.Continuation

    func show(_ prompt: PairingPrompt) async {
        shown.yield(prompt)
    }

    func requestCode(_ format: CodeFormat, attempt: Int) async throws -> String {
        throw TVError.cancelled
    }

    func finish() async {}
}
