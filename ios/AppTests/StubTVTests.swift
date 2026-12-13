import ProtocolSupport
import RemoteCore
import Testing

@testable import Telemote

/// The UI tests' stub TV (`--stub-tv`): the list finds it, and it never answers.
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

    @Test func itsAddressCannotBeARealTV() {
        // 192.0.2.0/24 is reserved for documentation (RFC 5737).
        #expect(StubTV.device.host.hasPrefix("192.0.2."))
    }
}
