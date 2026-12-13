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
    /// The TV shows its own prompt asking whether to allow this phone (during a reconnect, for
    /// example). Once the user chooses this button on the TV, the connection completes.
    case acceptOnTV(TVPromptButton)
    /// The TV explicitly refused this phone's stored pairing: pair again.
    case pairingLost
    /// Control of this kind of TV is paused remotely.
    case paused
    /// The TV does not answer.
    case unreachable
    /// Another problem: its explanation, then the troubleshooting center, or Try Again when trying
    /// again may work.
    case problem(RemoteIssue)

    /// The panel's main button (`RemoteScreenModel.performPanelAction()`).
    public var action: ConnectionChip.Action? {
        switch self {
        case .connecting, .acceptOnTV, .paused: nil
        case .asleep(let canWake): canWake ? .wake : .reconnect
        case .pairingLost: .pairAgain
        case .unreachable: .reconnect
        case .problem(let issue): issue.retries ? .reconnect : .troubleshoot
        }
    }

    /// The panel also offers the troubleshooting center (`RemoteScreenModel.troubleshoot()`).
    public var offersHelp: Bool {
        switch self {
        case .asleep, .acceptOnTV, .pairingLost, .unreachable: true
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

    private static func panel(for error: TVError) -> RemotePanel {
        switch RemoteIssue(error) {
        case .pausedRemotely: .paused
        case .pairingLost: .pairingLost
        case .unreachable, nil: .unreachable
        case .some(let issue): .problem(issue)
        }
    }
}
