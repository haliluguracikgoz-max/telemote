import Foundation
import RemoteCore

/// Turns a `Command` into the control messages to send, from what the session negotiated
/// (§7.4-§7.7). Pure: the controller sends the result. Anything the TV cannot do throws
/// `TVError.unsupported`.
enum CommandEncoder {
    /// The longest text sent in one edit, in UTF-8 bytes (one frame stays far below the limit).
    static let maximumTextBytes = 16_384

    /// False for commands Remote v2 has no message for, whatever the TV: absolute volume, inputs,
    /// channels, screen off, the pointer, and keys outside `TvKeys.h`.
    static func isEverSupported(_ command: Command) -> Bool {
        switch command {
        case .key(let key, _):
            AndroidKeyCode.code(for: key) != nil
        case .text, .deleteBackward, .submitText, .setMute, .launchApp, .powerOn, .powerOff:
            true
        case .setVolume, .switchInput, .openChannel, .screenOff, .pointerMove, .pointerClick, .pointerScroll:
            false
        }
    }

    static func messages(for command: Command, in session: RemoteSession) throws -> [RemoteMessage] {
        let features = session.negotiated
        switch command {
        case .key(let key, let action):
            try require(.key, in: features)
            guard let code = AndroidKeyCode.code(for: key) else { throw TVError.unsupported }
            return [keyInject(code, direction(for: action))]
        case .text(let text):
            try require(.ime, in: features)
            return try textEdit(text, counters: session.ime)
        case .deleteBackward(let count):
            try require(.key, in: features)
            let presses = min(max(count, 0), Command.Limits.maximumDeleteCount)
            return Array(repeating: keyInject(AndroidKeyCode.delete, .short), count: presses)
        case .submitText:
            try require(.key, in: features)
            return [keyInject(AndroidKeyCode.enter, .short)]
        case .setMute(let muted):
            try require(.key, in: features)
            guard let isMuted = session.volume?.isMuted else { throw TVError.unsupported }
            return isMuted == muted ? [] : [keyInject(AndroidKeyCode.volumeMute, .short)]
        case .launchApp(let id, let deepLink):
            try require(.appLink, in: features)
            return try [appLink(id: id, deepLink: deepLink)]
        case .powerOn, .powerOff:
            try require(.key, in: features)
            guard let isOn = session.isPoweredOn else { throw TVError.unsupported }
            return isOn == (command == .powerOn) ? [] : [keyInject(AndroidKeyCode.power, .short)]
        case .setVolume, .switchInput, .openChannel, .screenOff, .pointerMove, .pointerClick, .pointerScroll:
            throw TVError.unsupported
        }
    }

    /// SHORT for a tap; START_LONG and END_LONG for a native long press (§7.4).
    static func direction(for action: KeyAction) -> RemoteDirection {
        switch action {
        case .tap: .short
        case .down: .startLong
        case .up: .endLong
        }
    }

    static func keyInject(_ code: Int32, _ direction: RemoteDirection) -> RemoteMessage {
        RemoteMessage(keyInject: RemoteKeyInject(keyCode: code, direction: direction.rawValue))
    }

    /// One batch edit that inserts `text` at the cursor (§7.5). `start` and `end` are the text's
    /// length in UTF-16 code units, the unit of Android's text fields.
    static func textEdit(_ text: String, counters: ImeCounters) throws -> [RemoteMessage] {
        guard text.count <= Command.Limits.maximumTextLength, text.utf8.count <= maximumTextBytes else {
            throw TVError.unsupported
        }
        guard !text.isEmpty else { return [] }
        let cursor = Int32(clamping: text.utf16.count)
        let edit = RemoteEditInfo(insert: 1, textFieldStatus: RemoteImeObject(start: cursor, end: cursor, value: text))
        let batch = RemoteImeBatchEdit(
            imeCounter: counters.imeCounter,
            fieldCounter: counters.fieldCounter,
            editInfo: [edit]
        )
        return [RemoteMessage(imeBatchEdit: batch)]
    }

    /// The deep link when there is one; else the id when it is a link itself; else the Play Store
    /// launch link for a package name, which many apps ignore since a 2026 Play change (§7.6).
    static func appLink(id: String, deepLink: String?) throws -> RemoteMessage {
        let link: String
        if let deepLink {
            link = deepLink
        } else if id.contains("://") {
            link = id
        } else {
            guard !id.isEmpty else { throw TVError.unsupported }
            link = "market://launch?id=" + id
        }
        guard !link.isEmpty, link.utf8.count <= Command.Limits.maximumIdentifierLength else {
            throw TVError.unsupported
        }
        return RemoteMessage(appLinkLaunchRequest: RemoteAppLinkLaunchRequest(appLink: link))
    }

    private static func require(_ feature: RemoteFeatures, in features: RemoteFeatures) throws {
        guard features.contains(feature) else { throw TVError.unsupported }
    }
}
