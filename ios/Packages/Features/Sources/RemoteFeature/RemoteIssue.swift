import Foundation
import RemoteCore

/// Why a command failed, grouped the way the screen explains it.
public enum RemoteIssue: Hashable, Sendable {
    /// Unreachable, refused or timed out: the TV is off, asleep or on another network.
    case unreachable
    /// The TV asked whether to allow this phone and no one answered in time. The TV stays paired;
    /// the session does not ask again by itself, so Try Again makes the TV ask once more (#21).
    case unansweredPrompt
    /// The TV refused this phone's stored pairing, or there is none: only pairing again helps.
    /// The same errors as `SessionState.needsPairing`.
    case pairingLost
    /// The TV rejected this command.
    case unsupported
    /// Roku "Control by mobile apps" is set to Limited.
    case limitedMode
    /// The TV's certificate changed since it was paired.
    case certificateChanged
    /// The TV's address is not on the local network.
    case untrustedHost
    /// The TV answered something we could not understand.
    case unexpectedReply
    /// Control of this kind of TV is paused while a TV update is looked into.
    case pausedRemotely

    /// nil for errors the user does not need to see (cancellation).
    public init?(_ error: TVError) {
        switch error {
        case .unreachable, .connectionRefused, .timedOut:
            self = .unreachable
        case .unauthorized, .pairingRequired, .pairingRejected:
            self = .pairingLost
        case .pairingTimedOut:
            self = .unansweredPrompt
        case .invalidPairingCode:
            // Only the pairing screen asks for a code; should one fail here, Try Again still fits.
            self = .unreachable
        case .unsupported:
            self = .unsupported
        case .limitedMode:
            self = .limitedMode
        case .certificateChanged:
            self = .certificateChanged
        case .untrustedHost:
            self = .untrustedHost
        case .protocolViolation:
            self = .unexpectedReply
        case .disabledRemotely:
            self = .pausedRemotely
        case .cancelled:
            return nil
        }
    }

    /// What the toast offers for this issue.
    public var action: RemoteIssueAction? {
        switch self {
        case .unreachable, .unansweredPrompt, .limitedMode, .certificateChanged, .untrustedHost, .unexpectedReply:
            .troubleshoot
        case .pairingLost:
            .pairAgain
        case .unsupported, .pausedRemotely:
            nil
        }
    }

    /// Trying again may work: the panel offers Try Again first and help second.
    var retries: Bool {
        self == .unreachable || self == .unexpectedReply || self == .unansweredPrompt
    }

    /// The TV cannot take commands at all right now: drop the presses queued behind this one
    /// instead of replaying them later.
    var dropsQueuedCommands: Bool {
        switch self {
        case .unreachable, .unansweredPrompt, .pairingLost, .pausedRemotely:
            true
        case .limitedMode, .certificateChanged, .untrustedHost:
            true
        case .unsupported, .unexpectedReply:
            false
        }
    }
}

/// What the user can do about an issue.
public enum RemoteIssueAction: Hashable, Sendable {
    /// Open the troubleshooting center for this TV and error.
    case troubleshoot
    /// Pair this TV again.
    case pairAgain
}

/// What a toast says: its issue's message, or one about the command that failed.
public enum RemoteToastMessage: Hashable, Sendable {
    /// The issue's own message.
    case issue(RemoteIssue)
    /// The TV refused the input chosen in the Source list (#27): it did not switch to it.
    case inputNotSwitched
}

/// The inline message about a failed command.
public struct RemoteToast: Identifiable, Hashable, Sendable {
    /// What failed, where that changes what the toast says.
    public enum Origin: Hashable, Sendable {
        /// A key, or any other command.
        case command
        /// A switch to an input chosen in the Source list (#27).
        case inputSwitch
    }

    /// Stays the same while the same message repeats, so the toast is not announced again for
    /// every failed press; a different message gets a new id.
    public let id: Int
    public let issue: RemoteIssue
    /// The error behind it, passed on to troubleshooting.
    public let error: TVError
    public let origin: Origin

    public init(id: Int, issue: RemoteIssue, error: TVError, origin: Origin = .command) {
        self.id = id
        self.issue = issue
        self.error = error
        self.origin = origin
    }

    /// What it says. An input the TV refused gets its own message, not the one about a button the
    /// TV does not support; a switch that failed in any other way says what any command would.
    public var message: RemoteToastMessage {
        origin == .inputSwitch && issue == .unsupported ? .inputNotSwitched : .issue(issue)
    }

    /// The toast's button, if any.
    public var action: RemoteIssueAction? { issue.action }
}

/// Where the remote sends the user; the app's navigation shows it.
public enum RemoteRoute: Hashable, Sendable {
    /// The troubleshooting center for this TV's protocol, with the error that led there
    /// (`TroubleshootingContext(entryPoint: .remote, tvProtocol:issue:)`).
    case troubleshooting(TVProtocol, TVError?)
    /// Pairing for this TV, from the start.
    case pairAgain(DeviceID)
}
