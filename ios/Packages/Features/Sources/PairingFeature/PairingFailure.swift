import RemoteCore

/// What the user can do on the pairing screen after an attempt ends without a connection.
public enum PairingAction: Hashable, Sendable {
    /// Start a new attempt. After Roku Limited mode this is "Test again".
    case tryAgain
    /// Pair again; the TV's stored secrets stay until a new pairing succeeds. After a changed
    /// certificate the tap also confirms that the certificate the TV presents now can be trusted.
    case pairAgain
    /// Open the troubleshooting center for this TV and problem (`PairingModel.troubleshootingContext`).
    case troubleshoot
    /// Leave the pairing screen.
    case close
}

/// Why a pairing attempt ended without a connection, and the next steps the screen offers. Every
/// `TVError` maps to one reason; the view turns the reason (and the TV's brand) into text.
public struct PairingFailure: Hashable, Sendable {
    public enum Reason: Hashable, Sendable {
        /// The TV did not answer: off, asleep or on another network.
        case unreachable
        /// The TV refused the connection: usually a TV setting blocks phone apps.
        case connectionRefused
        /// The TV stopped answering during the handshake.
        case timedOut
        /// The adapter wanted pairing UI but got none (an app bug; trying again usually works).
        case pairingRequired
        /// The user declined on the TV (Samsung remembers a Deny).
        case rejected
        /// Nobody answered the prompt on the TV in time.
        case promptExpired
        /// The code was wrong too many times.
        case wrongCode
        /// The TV no longer accepts our key: pair again.
        case unauthorized
        /// The TV model or firmware cannot be controlled.
        case unsupported
        /// Roku "Control by mobile apps" is Limited: guide the user to the TV setting.
        case limitedMode
        /// The TV's certificate differs from the pinned one: firmware update or impostor.
        case certificateChanged
        /// The address is not private, link-local or unique-local, so it may not be trusted.
        case untrustedHost
        /// The TV sent something the adapter could not understand.
        case unexpectedReply
        /// The backend paused this protocol (kill switch).
        case disabledRemotely
        /// Any other error.
        case unknown
    }

    public let reason: Reason
    /// The adapter error, when there was one; the troubleshooting center reads it.
    public let error: TVError?
    /// The prominent button.
    public let primaryAction: PairingAction
    /// Further buttons, in order.
    public let secondaryActions: [PairingAction]

    /// The failure for an error thrown while connecting, or nil when the attempt was cancelled.
    public init?(error: any Error) {
        if error is CancellationError {
            return nil
        }
        guard let tvError = error as? TVError else {
            self.init(reason: .unknown, error: nil)
            return
        }
        if tvError == .cancelled {
            return nil
        }
        self.init(tvError: tvError)
    }

    /// The failure for an adapter error. `.cancelled` maps to `.unknown` here; use `init?(error:)`
    /// to treat it as a cancellation.
    public init(tvError: TVError) {
        self.init(reason: Self.reason(for: tvError), error: tvError)
    }

    private init(reason: Reason, error: TVError?) {
        self.reason = reason
        self.error = error
        let actions = Self.actions(for: reason)
        primaryAction = actions.primary
        secondaryActions = actions.secondary
    }

    /// The fix happens outside the app (on the TV, or in Settings), so the screen tests again by
    /// itself when the app returns to the foreground.
    public var retestsOnForeground: Bool { reason == .limitedMode }

    /// Every action the screen offers, the primary one first.
    public var actions: [PairingAction] { [primaryAction] + secondaryActions }

    private static func reason(for error: TVError) -> Reason {
        switch error {
        case .unreachable: .unreachable
        case .connectionRefused: .connectionRefused
        case .timedOut: .timedOut
        case .pairingRequired: .pairingRequired
        case .pairingRejected: .rejected
        case .pairingTimedOut: .promptExpired
        case .invalidPairingCode: .wrongCode
        case .unauthorized: .unauthorized
        case .unsupported: .unsupported
        case .limitedMode: .limitedMode
        case .certificateChanged: .certificateChanged
        case .untrustedHost: .untrustedHost
        case .protocolViolation: .unexpectedReply
        case .disabledRemotely: .disabledRemotely
        case .cancelled: .unknown
        }
    }

    private static func actions(for reason: Reason) -> (primary: PairingAction, secondary: [PairingAction]) {
        switch reason {
        case .unreachable, .connectionRefused, .timedOut, .rejected, .promptExpired, .limitedMode,
            .unexpectedReply, .unknown:
            (.tryAgain, [.troubleshoot])
        case .pairingRequired, .wrongCode:
            (.tryAgain, [])
        case .unauthorized, .certificateChanged:
            (.pairAgain, [.close])
        case .untrustedHost:
            (.troubleshoot, [.close])
        case .unsupported, .disabledRemotely:
            (.close, [])
        }
    }
}
