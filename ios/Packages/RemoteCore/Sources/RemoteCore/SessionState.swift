import Foundation

/// Sends a wake-up signal to a sleeping TV. The app implements it with Transport's `WakeOnLAN`
/// magic packets (unicast to the last known address, directed broadcast where allowed).
public protocol TVWaker: Sendable {
    /// Sends the signal and returns; the TV may need several seconds before it answers.
    func wake(_ device: TVDevice) async throws
}

/// Hears a TV that does not answer: one that still announces itself on the network is on but cannot
/// be reached, not off (#28). The app implements it with Discovery, for TVs whose announcements mean
/// that they are on. The session asks while it tries to connect, in the foreground only, and cancels
/// the task when it does not need the answer.
public protocol TVPresence: Sendable {
    /// True as soon as the TV announces itself on the network; false when it did not within a few
    /// seconds, or when this kind of TV does not announce itself.
    func isAnnouncing(_ device: TVDevice) async -> Bool
}

/// What the UI shows for the active TV.
public struct SessionState: Hashable, Sendable {
    /// The active TV; nil when none is selected.
    public var device: TVDevice?
    /// The controller snapshot as the session sees it. `connection` says reconnecting or asleep
    /// while the session works on it; meanwhile the capabilities and keys stay those of the last
    /// connection, so the remote layout does not jump.
    public var controller: ControllerState

    public init(device: TVDevice? = nil, controller: ControllerState = ControllerState()) {
        self.device = device
        self.controller = controller
    }

    public var connection: ConnectionState { controller.connection }

    public var isConnected: Bool { controller.connection == .connected }

    /// The session stopped because the TV refused the stored pairing, or there is none
    /// (`TVError.needsPairing`): the one state that offers "Pair again" (#21). The session never
    /// deletes stored secrets.
    public var needsPairing: Bool {
        guard case .failed(let error) = controller.connection else { return false }
        return error.needsPairing
    }

    /// No TV selected.
    public static let idle = SessionState()
}

extension TVError {
    /// The TV refused the stored pairing (`.unauthorized`, `.pairingRejected`), or there is none
    /// (`.pairingRequired`): only pairing again helps, so these are the errors that offer "Pair
    /// again" (#21). A command sent while the session is stopped on one fails with it.
    public var needsPairing: Bool {
        switch self {
        case .unauthorized, .pairingRequired, .pairingRejected:
            true
        default:
            false
        }
    }
}

/// What a power command asks for.
enum PowerIntent: Equatable {
    case on
    case off
    case toggle
}

extension Command {
    /// Power commands go through the session manager: power on wakes a sleeping TV, and power off
    /// tells it not to reconnect when the TV goes away.
    var powerIntent: PowerIntent? {
        switch self {
        case .powerOn, .key(.powerOn, .tap), .key(.powerOn, .down):
            .on
        case .powerOff, .key(.powerOff, .tap), .key(.powerOff, .down):
            .off
        case .key(.power, .tap), .key(.power, .down):
            .toggle
        default:
            nil
        }
    }
}

extension TVDevice {
    /// Same protocol, host and port: an existing controller can keep serving it.
    func hasSameEndpoint(as other: TVDevice) -> Bool {
        tvProtocol == other.tvProtocol && host == other.host && port == other.port
    }
}
