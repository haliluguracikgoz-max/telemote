#if DEBUG
import Foundation
import OnboardingFeature
import ProtocolSupport
import RemoteCore

/// A TV for UI tests (`--stub-tv`): the TV list finds it, and connecting to it fails at once as if
/// the TV did not answer, so the pairing screen shows a failure and its actions. With
/// `--stub-tv-asks-to-pair` it asks to be allowed instead, as a new TV does, so the pairing screen
/// shows the TV's prompt and its countdown. With `--stub-tv-not-responding` it announces itself and
/// answers nothing (#28), so the TV list says to restart it. With `--stub-tv-saved` the app opens
/// its remote. Nothing reaches the network.
enum StubTV {
    /// A Samsung TV (its adapter stands in for the real one) at an address reserved for
    /// documentation (RFC 5737), where no TV can answer.
    static let device = TVDevice(
        id: DeviceID(rawValue: "ui-test-stub-tv"),
        tvProtocol: .samsungTizen,
        name: "Living Room TV",
        host: "192.0.2.10"
    )

    /// The stub TV as a user saved it (`--stub-tv-saved`): what a Samsung TV can do is known from its
    /// last connection, so its remote shows the controls at once.
    static let saved = TVDevice(
        id: device.id,
        tvProtocol: device.tvProtocol,
        name: device.name,
        host: device.host,
        capabilities: [.dpad, .volume, .mute, .channel, .power, .numberPad, .mediaTransport]
    )

    /// The stub TV as the TV list hears it (`--stub-tv-not-responding`). It was never saved, so the
    /// list calls it by its brand.
    static let unresponsive = UnresponsiveTV(
        id: "uuid:ui-test-stub-tv",
        tvProtocol: device.tvProtocol,
        host: device.host
    )
}

/// Hears the stub TV announce itself, and no other TV (`--stub-tv-not-responding`), so the session
/// finds out that this TV is on although it does not answer.
struct StubTVPresence: TVPresence {
    func isAnnouncing(_ device: TVDevice) async -> Bool {
        device.id == StubTV.device.id
    }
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

extension StubTV {
    /// Three TVs of different brands for the App Store screenshots (`--stub-tv-lineup`): a Samsung
    /// and an LG TV, which ask to be allowed, and a Roku TV, which needs no pairing. They carry the
    /// names owners give their TVs in `language` (the app's language; English for any other), as a
    /// TV reports the name it was given: test data, not app copy. Their addresses are reserved for
    /// documentation (RFC 5737), and stand-in adapters keep them off the network.
    static func lineup(language: String?) -> [TVDevice] {
        let names = lineupNames[language ?? ""] ?? englishLineupNames
        return [
            TVDevice(
                id: DeviceID(rawValue: "ui-test-lineup-samsung"),
                tvProtocol: .samsungTizen,
                name: names.livingRoom,
                host: "192.0.2.21"
            ),
            TVDevice(
                id: DeviceID(rawValue: "ui-test-lineup-lg"),
                tvProtocol: .lgWebOS,
                name: names.bedroom,
                host: "192.0.2.22"
            ),
            TVDevice(
                id: DeviceID(rawValue: "ui-test-lineup-roku"),
                tvProtocol: .rokuECP,
                name: names.kitchen,
                host: "192.0.2.23"
            ),
        ]
    }

    /// The names of three rooms' TVs.
    private struct LineupNames {
        let livingRoom: String
        let bedroom: String
        let kitchen: String
    }

    private static let englishLineupNames = LineupNames(
        livingRoom: "Living Room TV",
        bedroom: "Bedroom TV",
        kitchen: "Kitchen TV"
    )

    /// By app language (`Bundle.preferredLocalizations`).
    private static let lineupNames: [String: LineupNames] = [
        "en": englishLineupNames,
        "fr": LineupNames(
            livingRoom: "TV du salon",
            bedroom: "TV de la chambre",
            kitchen: "TV de la cuisine"
        ),
        "es": LineupNames(
            livingRoom: "TV de la sala",
            bedroom: "TV del dormitorio",
            kitchen: "TV de la cocina"
        ),
        "tr": LineupNames(
            livingRoom: "Salon TV",
            bedroom: "Yatak Odası TV",
            kitchen: "Mutfak TV"
        ),
        "ar": LineupNames(
            livingRoom: "تلفاز غرفة المعيشة",
            bedroom: "تلفاز غرفة النوم",
            kitchen: "تلفاز المطبخ"
        ),
    ]
}

/// Takes the place of the real LG adapter for `StubTV.lineup`: the TV never answers.
enum UnreachableLGAdapter: TVAdapter {
    static let tvProtocol = TVProtocol.lgWebOS

    static func makeController(for device: TVDevice, dependencies: AdapterDependencies) -> any TVController {
        UnreachableTVController(device: device)
    }
}

/// Takes the place of the real Roku adapter for `StubTV.lineup`: the TV never answers.
enum UnreachableRokuAdapter: TVAdapter {
    static let tvProtocol = TVProtocol.rokuECP

    static func makeController(for device: TVDevice, dependencies: AdapterDependencies) -> any TVController {
        UnreachableTVController(device: device)
    }
}
#endif
