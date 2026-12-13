import ProtocolSupport
import RemoteCore
import Testing

@testable import Telemote

@Suite("Controller factory")
struct AppTVControllerFactoryTests {
    private let samsung = TVDevice(tvProtocol: .samsungTizen, name: "Living room", host: "192.168.1.20")
    private let lg = TVDevice(tvProtocol: .lgWebOS, name: "Bedroom", host: "192.168.1.21")
    private let demo = TVDevice(tvProtocol: .demo, name: "Demo TV", host: "demo")

    private func factory(killSwitches: Set<TVProtocol> = []) -> AppTVControllerFactory {
        AppTVControllerFactory(
            adapters: [FakeSamsungAdapter.self, FakeDemoAdapter.self],
            dependencies: .unused,
            killSwitches: FixedKillSwitches(disabled: killSwitches)
        )
    }

    @Test func createsTheControllerOfTheDevicesProtocol() async throws {
        let controller = try await factory().makeController(for: samsung)
        #expect(controller.device == samsung)
        #expect(controller is FakeController)
    }

    @Test func listsTheProtocolsItSupports() {
        #expect(factory().supportedProtocols == [.samsungTizen, .demo])
    }

    @Test func refusesAProtocolThisBuildDoesNotShip() async {
        await #expect(throws: TVError.unsupported) {
            try await factory().makeController(for: lg)
        }
    }

    @Test func refusesAProtocolTheBackendSwitchedOff() async {
        await #expect(throws: TVError.disabledRemotely) {
            try await factory(killSwitches: [.samsungTizen]).makeController(for: samsung)
        }
    }

    @Test func neverSwitchesOffTheDemoTV() async throws {
        let controller = try await factory(killSwitches: [.demo]).makeController(for: demo)
        #expect(controller.device == demo)
    }
}
