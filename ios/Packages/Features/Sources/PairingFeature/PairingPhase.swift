import RemoteCore

/// Where the pairing screen is.
public enum PairingPhase: Hashable, Sendable {
    /// `start()` was not called yet.
    case idle
    /// Opening the connection; the TV has not asked for anything (yet).
    case connecting
    /// The TV shows a prompt the user accepts with the TV remote (Samsung "Allow", LG).
    case awaitingAcceptance(AcceptanceCountdown)
    /// The TV shows a code to type on the phone (Android TV, Google TV).
    case enteringCode(CodeRequest)
    /// The code was sent; the TV is checking it.
    case checkingCode
    /// Connected: the controller is ready for the remote.
    case paired
    /// The attempt ended without a connection.
    case failed(PairingFailure)
    /// The user cancelled.
    case cancelled

    /// An attempt is running.
    public var isInProgress: Bool {
        switch self {
        case .connecting, .awaitingAcceptance, .enteringCode, .checkingCode: true
        case .idle, .paired, .failed, .cancelled: false
        }
    }
}

/// The time left to answer the prompt on the TV.
public struct AcceptanceCountdown: Hashable, Sendable {
    /// How long the TV shows the prompt.
    public var total: Duration
    public var remaining: Duration

    public init(total: Duration, remaining: Duration) {
        self.total = total
        self.remaining = remaining
    }

    /// 1 when the prompt just appeared, 0 when the countdown ended.
    public var fractionRemaining: Double {
        let totalSeconds = total.secondsValue
        guard totalSeconds > 0 else { return 0 }
        return min(max(remaining.secondsValue / totalSeconds, 0), 1)
    }

    /// Whole seconds left, rounded up (shows 1 until the very end).
    public var secondsRemaining: Int {
        max(0, Int(remaining.secondsValue.rounded(.up)))
    }

    /// The countdown is over, but the TV may still answer for a few seconds.
    public var hasEnded: Bool { remaining <= .zero }
}

/// A code the TV asked for.
public struct CodeRequest: Hashable, Sendable {
    public var format: CodeFormat
    /// 1 for the first code, higher after a wrong code (the TV then shows a new one).
    public var attempt: Int

    public init(format: CodeFormat, attempt: Int) {
        self.format = format
        self.attempt = attempt
    }

    /// The previous code was wrong.
    public var followsWrongCode: Bool { attempt > 1 }
}
