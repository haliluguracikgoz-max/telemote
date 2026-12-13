import Foundation
import RemoteCore

/// Whether the remote's controls can reach the TV.
public enum RemoteAvailability: Hashable, Sendable {
    /// Connected, connecting or reconnecting: presses are sent (the session holds them for a
    /// moment while it reconnects).
    case ready
    /// The TV is off or asleep: only the power button is offered, to wake it.
    case asleep
    /// The TV cannot be used until the user acts: answer the TV's prompt, pair again,
    /// troubleshoot, or wait for a fix.
    case unavailable

    public init(_ connection: ConnectionState) {
        switch connection {
        case .connected, .connecting, .reconnecting, .disconnected:
            self = .ready
        case .asleep:
            self = .asleep
        case .pairing, .failed:
            self = .unavailable
        }
    }
}

/// What the power button does right now.
public enum PowerButton: Hashable, Sendable {
    /// Sends this key: `.power` toggles, `.powerOff` switches the TV off.
    case key(RemoteKey)
    /// Wakes the sleeping TV (Wake-on-LAN), then reconnects.
    case wake
}

/// The connection status chip: what it says, its tone and its button.
public struct ConnectionChip: Hashable, Sendable {
    public enum Status: Hashable, Sendable {
        case connected
        case connecting
        case reconnecting
        /// The user asked to wake the TV; waiting for it to answer.
        case waking
        /// Reconnecting and waiting for the TV to answer: it may show its own prompt asking whether
        /// to allow this phone, or nothing at all while it is slow (#21).
        case acceptOnTV
        /// Pairing with a code is in progress on the pairing screen.
        case pairing
        /// The TV does not answer: it is off or asleep.
        case asleep
        case disconnected
        /// Control of this kind of TV is paused remotely.
        case paused
        case failed
    }

    /// Matches the design system's status tones.
    public enum Tone: Hashable, Sendable {
        case positive
        case progress
        case attention
        case critical
        case inactive
    }

    public enum Action: Hashable, Sendable {
        /// Wake the TV.
        case wake
        /// Try to connect again.
        case reconnect
        /// Pair the TV again.
        case pairAgain
        /// Open the troubleshooting center.
        case troubleshoot
    }

    public let status: Status
    public let action: Action?

    /// - Parameters:
    ///   - canWake: the TV can be woken (power on supported and its MAC address known).
    ///   - isWaking: a wake the user asked for is in progress.
    ///   - isReconnecting: a reconnect the user asked for is in progress.
    public init(connection: ConnectionState, canWake: Bool, isWaking: Bool = false, isReconnecting: Bool = false) {
        let described = Self.describe(connection, canWake: canWake, isWaking: isWaking, isReconnecting: isReconnecting)
        status = described.status
        action = described.action
    }

    public var tone: Tone {
        switch status {
        case .connected: .positive
        case .connecting, .reconnecting, .waking: .progress
        case .acceptOnTV, .pairing, .paused: .attention
        case .failed: .critical
        case .asleep, .disconnected: .inactive
        }
    }

    private static func describe(
        _ connection: ConnectionState,
        canWake: Bool,
        isWaking: Bool,
        isReconnecting: Bool
    ) -> (status: Status, action: Action?) {
        if connection == .connected {
            return (.connected, nil)
        }
        if case .pairing(let prompt) = connection {
            // The TV waits for the user; a wake or a reconnect the user asked for does not change
            // that.
            return (pairingStatus(prompt), nil)
        }
        if isWaking {
            return (.waking, nil)
        }
        if isReconnecting {
            return (.reconnecting, nil)
        }
        switch connection {
        case .connected:
            return (.connected, nil)
        case .connecting:
            return (.connecting, nil)
        case .reconnecting:
            return (.reconnecting, nil)
        case .pairing(let prompt):
            return (pairingStatus(prompt), nil)
        case .asleep:
            return (.asleep, canWake ? .wake : .reconnect)
        case .disconnected:
            return (.disconnected, .reconnect)
        case .failed(let error):
            return failure(error)
        }
    }

    /// Pair Again is never offered while the TV prompts: answering the prompt is the way on.
    private static func pairingStatus(_ prompt: PairingPrompt) -> Status {
        prompt == .acceptOnTV ? .acceptOnTV : .pairing
    }

    private static func failure(_ error: TVError) -> (status: Status, action: Action?) {
        switch RemoteIssue(error) {
        case .pausedRemotely:
            (.paused, nil)
        case .pairingLost:
            (.failed, .pairAgain)
        case .unreachable, .unansweredPrompt, .unexpectedReply, nil:
            (.failed, .reconnect)
        case .unsupported, .limitedMode, .certificateChanged, .untrustedHost:
            (.failed, .troubleshoot)
        }
    }
}

extension ConnectionState {
    /// The error of a failed connection.
    var failure: TVError? {
        switch self {
        case .failed(let error): error
        default: nil
        }
    }
}
