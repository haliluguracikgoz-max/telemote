import Foundation
import RemoteCore

/// What the remote shows in place of its controls while they cannot be used.
public enum RemotePanel: Hashable, Sendable {
    /// No controls are known yet: the first connection to a TV the app knows nothing about.
    case connecting
    /// The TV is off or asleep. `canWake`: this phone can turn it on.
    case asleep(canWake: Bool)
    /// The TV asks to be paired (again).
    case pairing
    /// Control of this kind of TV is paused remotely.
    case paused
    /// The TV does not answer.
    case unreachable
    /// Another problem: its explanation and the troubleshooting center.
    case problem(RemoteIssue)

    /// The panel's main button (`RemoteScreenModel.performPanelAction()`).
    public var action: ConnectionChip.Action? {
        switch self {
        case .connecting, .paused: nil
        case .asleep(let canWake): canWake ? .wake : .reconnect
        case .pairing: .pairAgain
        case .unreachable: .reconnect
        case .problem: .troubleshoot
        }
    }

    /// The panel also offers the troubleshooting center (`RemoteScreenModel.troubleshoot()`).
    public var offersHelp: Bool {
        switch self {
        case .asleep, .unreachable: true
        case .connecting, .pairing, .paused, .problem: false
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
        case .pairing:
            .pairing
        case .failed(let error):
            Self.panel(for: error)
        }
    }

    /// A wake or a reconnect the user asked for is running: show the panel's button as busy.
    public var isBusy: Bool {
        isWaking || isReconnecting
    }

    /// The panel's main button: wake, reconnect, pair again or troubleshoot.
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
        case .pairingNeeded: .pairing
        case .unreachable, nil: .unreachable
        case .some(let issue): .problem(issue)
        }
    }
}
