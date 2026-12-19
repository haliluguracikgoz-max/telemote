import DesignSystem
import RemoteCore
import RemoteFeature
import SwiftUI

// Labels, symbols and tones for the remote screen's model types.

extension RemoteKey {
    /// What VoiceOver calls the key. Digits use their visible number; keys the remote screen
    /// does not show have none.
    var label: LocalizedStringResource? {
        switch self {
        case .power: L10n.Remote.Key.power
        case .powerOff: L10n.Remote.Key.powerOff
        case .powerOn: L10n.Remote.Key.wake
        case .up: L10n.Remote.Key.up
        case .down: L10n.Remote.Key.down
        case .left: L10n.Remote.Key.left
        case .right: L10n.Remote.Key.right
        case .select: L10n.Remote.Key.select
        case .back: L10n.Remote.Key.back
        case .home: L10n.Remote.Key.home
        case .menu: L10n.Remote.Key.menu
        case .volumeUp: L10n.Remote.Key.volumeUp
        case .volumeDown: L10n.Remote.Key.volumeDown
        case .mute: L10n.Remote.Key.mute
        case .channelUp: L10n.Remote.Key.channelUp
        case .channelDown: L10n.Remote.Key.channelDown
        case .previousChannel: L10n.Remote.Key.previousChannel
        case .play: L10n.Remote.Key.play
        case .pause: L10n.Remote.Key.pause
        case .playPause: L10n.Remote.Key.playPause
        case .stop: L10n.Remote.Key.stop
        case .rewind: L10n.Remote.Key.rewind
        case .fastForward: L10n.Remote.Key.fastForward
        case .skipBackward: L10n.Remote.Key.skipBackward
        case .skipForward: L10n.Remote.Key.skipForward
        case .record: L10n.Remote.Key.record
        case .input: L10n.Remote.Key.source
        default: nil
        }
    }

    /// The key's SF Symbol on the remote screen.
    var systemImage: String {
        switch self {
        case .power, .powerOff, .powerOn: "power"
        case .up, .channelUp: "chevron.up"
        case .down, .channelDown: "chevron.down"
        case .left: "chevron.left"
        case .right: "chevron.right"
        case .select: "checkmark"
        case .back: "arrow.uturn.backward"
        case .home: "house.fill"
        case .menu: "line.3.horizontal"
        case .volumeUp: "plus"
        case .volumeDown: "minus"
        case .mute: "speaker.slash.fill"
        case .previousChannel: "clock.arrow.circlepath"
        case .play: "play.fill"
        case .pause: "pause.fill"
        case .playPause: "playpause.fill"
        case .stop: "stop.fill"
        case .rewind: "backward.fill"
        case .fastForward: "forward.fill"
        case .skipBackward: "gobackward"
        case .skipForward: "goforward"
        case .record: "record.circle"
        case .input: "tv.and.mediabox"
        default: "circle"
        }
    }

    /// The accessibility identifier UI tests find the key by.
    var identifier: String {
        "remote.key.\(rawValue)"
    }
}

extension DPadDirection {
    /// The arrow key this segment sends.
    var key: RemoteKey {
        switch self {
        case .up: .up
        case .right: .right
        case .down: .down
        case .left: .left
        }
    }
}

extension ConnectionChip.Status {
    var title: LocalizedStringResource {
        switch self {
        case .connected: L10n.Remote.Status.connected
        case .connecting: L10n.Remote.Status.connecting
        case .reconnecting: L10n.Remote.Status.reconnecting
        case .waking: L10n.Remote.Status.waking
        case .acceptOnTV: L10n.Remote.Status.acceptOnTv
        case .pairing: L10n.Remote.Status.pairing
        case .asleep: L10n.Remote.Status.asleep
        case .disconnected: L10n.Remote.Status.disconnected
        case .paused: L10n.Remote.Status.paused
        case .failed: L10n.Remote.Status.failed
        }
    }
}

extension ConnectionChip.Tone {
    var statusTone: StatusTone {
        switch self {
        case .positive: .positive
        case .progress: .progress
        case .attention: .attention
        case .critical: .critical
        case .inactive: .inactive
        }
    }
}

extension ConnectionChip.Action {
    /// The chip's short button title.
    var title: LocalizedStringResource {
        switch self {
        case .wake: L10n.Remote.Action.wake
        case .reconnect: L10n.Remote.Action.reconnect
        case .pairAgain: L10n.Remote.Action.pairAgain
        case .troubleshoot: L10n.Remote.Action.troubleshoot
        }
    }

    /// The title of the same action as a panel's main button.
    var panelTitle: LocalizedStringResource {
        switch self {
        case .wake: L10n.Remote.Key.wake
        case .reconnect, .pairAgain, .troubleshoot: title
        }
    }
}

extension RemoteIssue {
    var message: LocalizedStringResource {
        switch self {
        case .unreachable: L10n.Remote.Issue.unreachable
        case .unansweredPrompt: L10n.Remote.Issue.unansweredPrompt
        case .pairingLost: L10n.Remote.Issue.pairingLost
        case .unsupported: L10n.Remote.Issue.unsupported
        case .limitedMode: L10n.Remote.Issue.limitedMode
        case .certificateChanged: L10n.Remote.Issue.certificateChanged
        case .untrustedHost: L10n.Remote.Issue.untrustedHost
        case .unexpectedReply: L10n.Remote.Issue.unexpectedReply
        case .pausedRemotely: L10n.Remote.Issue.pausedRemotely
        }
    }
}

extension RemoteToastMessage {
    var text: LocalizedStringResource {
        switch self {
        case .issue(let issue): issue.message
        case .inputNotSwitched: L10n.Remote.Source.notSwitched
        }
    }
}

extension RemoteIssueAction {
    var title: LocalizedStringResource {
        switch self {
        case .troubleshoot: L10n.Remote.Action.troubleshoot
        case .pairAgain: L10n.Remote.Action.pairAgain
        }
    }
}

extension RemotePanel {
    var title: LocalizedStringResource? {
        switch self {
        case .connecting: nil
        case .asleep: L10n.Remote.Panel.asleepTitle
        case .acceptOnTV(let button): button == .allow ? L10n.Remote.Panel.allowTitle : L10n.Remote.Panel.acceptTitle
        case .pairingLost: L10n.Remote.Panel.pairingTitle
        case .paused: L10n.Remote.Panel.pausedTitle
        case .unreachable: L10n.Remote.Panel.failedTitle
        case .unansweredPrompt: L10n.Remote.Panel.unansweredTitle
        case .problem: L10n.Remote.Panel.problemTitle
        }
    }

    var message: LocalizedStringResource? {
        switch self {
        case .connecting: nil
        case .asleep(let canWake): canWake ? L10n.Remote.Panel.asleepWakeBody : L10n.Remote.Panel.asleepBody
        case .acceptOnTV: L10n.Remote.Panel.promptBody
        case .pairingLost: L10n.Remote.Issue.pairingLost
        case .paused: L10n.Remote.Issue.pausedRemotely
        case .unreachable: L10n.Remote.Panel.unreachableBody
        case .unansweredPrompt(let button):
            button == .allow ? L10n.Remote.Panel.unansweredAllowBody : L10n.Remote.Panel.unansweredAcceptBody
        case .problem(let issue): issue.message
        }
    }

    /// A decorative symbol above the title.
    var systemImage: String {
        switch self {
        case .connecting: "antenna.radiowaves.left.and.right"
        case .asleep: "powersleep"
        case .acceptOnTV: "av.remote"
        case .pairingLost: "link"
        case .paused: "pause.circle"
        case .unreachable: "wifi.exclamationmark"
        case .unansweredPrompt: "hourglass"
        case .problem: "exclamationmark.triangle"
        }
    }
}

extension RemoteScreenModel {
    /// The design system action for `key`: the finger going down and up and the button's
    /// activation reach the model, which decides between a tap, a hold and a long press.
    func controlAction(for key: RemoteKey) -> RemoteControlAction {
        RemoteControlAction(
            label: key.label,
            identifier: key.identifier,
            onPressChange: { isPressed in self.press(key, isPressed: isPressed) },
            onActivate: { self.activate(key) }
        )
    }

    /// A key for a `RemoteKeyRow`.
    func keyItem(_ key: RemoteKey) -> RemoteKeyItem {
        RemoteKeyItem(id: key.rawValue, systemImage: key.systemImage, action: controlAction(for: key))
    }
}
