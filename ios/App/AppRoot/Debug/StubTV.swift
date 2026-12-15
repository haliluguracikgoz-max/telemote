#if DEBUG
import Foundation
import ProtocolSupport
import RemoteCore

/// A TV for UI tests (`--stub-tv`): the TV list finds it, and connecting to it fails at once as if
/// the TV did not answer, so the pairing screen shows a failure and its actions. With
/// `--stub-tv-asks-to-pair` it asks to be allowed instead, as a new TV does, so the pairing screen
/// shows the TV's prompt and its countdown. Nothing reaches the network.
enum StubTV {
    /// A Samsung TV (its adapter stands in for the real one) at an address reserved for
    /// documentation (RFC 5737), where no TV can answer.
    static let device = TVDevice(
        id: DeviceID(rawValue: "ui-test-stub-tv"),
        tvProtocol: .samsungTizen,
        name: "Living Room TV",
        host: "192.0.2.10"
    )
}

/// Takes the place of the real adapter for `StubTV.device`'s protocol in UI tests.
enum StubTVAdapter: TVAdapter {
    static let tvProtocol = StubTV.device.tvProtocol

    static func makeController(for device: TVDevice, dependencies: AdapterDependencies) -> any TVController {
        UnreachableTVController(device: device)
    }
}

/// A controller whose TV never answers: connecting fails at once with `TVError.unreachable`.
actor UnreachableTVController: TVController {
    nonisolated let device: TVDevice
    private let states = StateBroadcaster(ControllerState())

    init(device: TVDevice) {
        self.device = device
    }

    var state: ControllerState {
        states.value
    }

    func stateUpdates() -> AsyncStream<ControllerState> {
        states.stream()
    }

    func connect(pairing: (any PairingInteraction)?) async throws {
        states.send(ControllerState(connection: .failed(.unreachable)))
        throw TVError.unreachable
    }

    func disconnect() async {
        states.send(ControllerState())
    }

    func perform(_ command: Command) async throws {
        throw TVError.unreachable
    }
}

/// Takes the place of the real adapter for `StubTV.device`'s protocol in UI tests whose stub TV
/// asks to be allowed (`--stub-tv-asks-to-pair`).
enum AskingStubTVAdapter: TVAdapter {
    static let tvProtocol = StubTV.device.tvProtocol

    static func makeController(for device: TVDevice, dependencies: AdapterDependencies) -> any TVController {
        AskingTVController(device: device)
    }
}

/// A controller whose TV shows its Allow prompt and waits there: connecting with pairing UI shows
/// `.acceptOnTV`, which nobody answers, until the attempt ends (its countdown runs out, the user
/// cancels, or the screen closes). Without pairing UI it fails with `TVError.pairingRequired`, as
/// a TV that was never paired does.
actor AskingTVController: TVController {
    nonisolated let device: TVDevice
    private let states = StateBroadcaster(ControllerState())

    init(device: TVDevice) {
        self.device = device
    }

    var state: ControllerState {
        states.value
    }

    func stateUpdates() -> AsyncStream<ControllerState> {
        states.stream()
    }

    func connect(pairing: (any PairingInteraction)?) async throws {
        guard let pairing else {
            states.send(ControllerState(connection: .failed(.pairingRequired)))
            throw TVError.pairingRequired
        }
        states.send(ControllerState(connection: .pairing(.acceptOnTV)))
        await pairing.show(.acceptOnTV)
        // Cancelling the attempt ends the wait.
        try? await Task.sleep(for: .seconds(24 * 60 * 60))
        states.send(ControllerState())
        throw Task.isCancelled ? TVError.cancelled : TVError.pairingTimedOut
    }

    func disconnect() async {
        states.send(ControllerState())
    }

    func perform(_ command: Command) async throws {
        throw TVError.pairingRequired
    }
}
#endif
