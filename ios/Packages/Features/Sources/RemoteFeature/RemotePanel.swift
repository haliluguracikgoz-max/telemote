import Foundation
import RemoteCore

/// The button the TV's own prompt asks the user to choose.
public enum TVPromptButton: Hashable, Sendable {
    /// Samsung's prompt.
    case allow
    /// LG's prompt, and the wording for any other TV.
    case accept

    public init(_ tvProtocol: TVProtocol) {
        self = tvProtocol == .samsungTizen ? .allow : .accept
    }
}

/// What the remote shows in place of its controls while they cannot be used.
public enum RemotePanel: Hashable, Sendable {
    /// No controls are known yet: the first connection to a TV the app knows nothing about, or a
    /// pairing code being entered on the pairing screen.
    case connecting
    /// The TV is off or asleep. `canWake`: this phone can turn it on.
    case asleep(canWake: Bool)
    /// Reconnecting and waiting for the TV to answer: it may show its own prompt asking whether to
    /// allow this phone, or nothing at all while it is slow. The text names the button to choose if
    /// it asks; once the user chooses it on the TV, the connection completes (#21).
    case acceptOnTV(TVPromptButton)
    /// The TV explicitly refused this phone's stored pairing: pair again.
    case pairingLost
    /// Control of this kind of TV is paused remotely.
    case paused
    /// The TV is on this network (it announces itself) but does not answer this phone (#28). Only
    /// restarting the TV helps, and the text says how; the session then connects by itself.
    case unreachable
    /// No one answered the TV's prompt in time (`.pairingTimedOut`): Try Again makes the TV ask once
    /// more, and the text names the button to choose on it.
    case unansweredPrompt(TVPromptButton)
    /// Another problem: its explanation, then the troubleshooting center, or Try Again when trying
    /// again may work.
    case problem(RemoteIssue)

    /// The panel's main button (`RemoteScreenModel.performPanelAction()`).
    public var action: ConnectionChip.Action? {
        switch self {
        case .connecting, .acceptOnTV, .paused: nil
        case .asleep(let canWake): canWake ? .wake : .reconnect
        case .pairingLost: .pairAgain
        case .unreachable, .unansweredPrompt: .reconnect
        case .problem(let issue): issue.retries ? .reconnect : .troubleshoot
        }
    }

    /// The panel also offers the troubleshooting center (`RemoteScreenModel.troubleshoot()`).
    public var offersHelp: Bool {
        switch self {
        case .asleep, .acceptOnTV, .pairingLost, .unreachable, .unansweredPrompt: true
        case .problem(let issue): issue.retries
        case .connecting, .paused: false
        }
    }
}

extension RemoteScreenModel {
    /// What to show in place of the controls, or nil to show the controls.
    public var panel: RemotePanel? {
        switch state.connection {
        case .connected, .connecting, .reconnecting, .disconnected:
            controls.isEmpty ? .connecting : nil
        case .asleep:
            .asleep(canWake: canWake)
        case .pairing(.acceptOnTV):
            .acceptOnTV(TVPromptButton(device.tvProtocol))
        case .pairing:
            // A code typed on the pairing screen, which is in front of the remote meanwhile.
            .connecting
        case .failed(.pairingTimedOut):
            .unansweredPrompt(TVPromptButton(device.tvProtocol))
        case .failed(let error):
            Self.panel(for: error)
        }
    }

    /// A wake or a reconnect the user asked for is running: show the panel's button as busy.
    public var isBusy: Bool {
        isWaking || isReconnecting
    }

    /// The panel's main button: wake, reconnect, pair again or troubleshoot. While the TV prompts,
    /// there is none: the user answers on the TV.
    public func performPanelAction() {
        switch panel?.action {
        case .wake: wakeTV()
        case .reconnect: reconnect()
        case .pairAgain: onRoute?(.pairAgain(device.id))
        case .troubleshoot: troubleshoot()
        case nil: break
        }
    }

    /// Opens the troubleshooting center for this TV and its current failure.
    public func troubleshoot() {
        onRoute?(.troubleshooting(device.tvProtocol, state.connection.failure))
    }

    /// The toast to show. Beside the panel that says to restart the TV, the toast about the same
    /// failure would contradict it ("Make sure it's on..."), so it stays hidden; `toast` still says
    /// what failed.
    public var visibleToast: RemoteToast? {
        panel == .unreachable && toast?.issue == .unreachable ? nil : toast
    }

    private static func panel(for error: TVError) -> RemotePanel {
        switch RemoteIssue(error) {
        case .pausedRemotely: .paused
        case .pairingLost: .pairingLost
        // The session says `.unreachable` of a TV it knows to be on this network. The other errors
        // of a TV that gives no answer do not say that, so they do not ask for a restart.
        case .unreachable where error == .unreachable: .unreachable
        case .some(let issue): .problem(issue)
        case nil: .problem(.unreachable)
        }
    }
}
