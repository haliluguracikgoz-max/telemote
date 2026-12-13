import RemoteCore

/// `RemoteKey`s mapped to Samsung key names (docs/protocols/samsung.md §4.6, `keys.json`). Only keys
/// that two or more Tizen-era projects send ([V2]) are mapped, so the remote never shows a button the
/// TV may ignore. Key names come from MIT-licensed lists (samsung-tv-control, samsungctl).
enum SamsungKeys {
    static let power = "KEY_POWER"
    static let enter = "KEY_ENTER"

    /// The Samsung key name for `key`, or nil when the adapter does not send it.
    static func code(for key: RemoteKey) -> String? {
        switch key {
        case .up: "KEY_UP"
        case .down: "KEY_DOWN"
        case .left: "KEY_LEFT"
        case .right: "KEY_RIGHT"
        case .select: enter
        case .back: "KEY_RETURN"
        case .home: "KEY_HOME"
        case .menu: "KEY_MENU"
        case .info: "KEY_INFO"
        case .guide: "KEY_GUIDE"
        case .input: "KEY_SOURCE"
        case .volumeUp: "KEY_VOLUP"
        case .volumeDown: "KEY_VOLDOWN"
        case .mute: "KEY_MUTE"
        case .channelUp: "KEY_CHUP"
        case .channelDown: "KEY_CHDOWN"
        case .power: power
        case .play: "KEY_PLAY"
        case .pause: "KEY_PAUSE"
        case .rewind: "KEY_REWIND"
        case .fastForward: "KEY_FF"
        default: digitCode(for: key)
        }
    }

    /// Every key the adapter sends. All of them accept Press and Release, so all are holdable.
    static let supported: Set<RemoteKey> = Set(RemoteKey.allCases.filter { code(for: $0) != nil })

    /// `KEY_0` ... `KEY_9` for the number pad.
    private static func digitCode(for key: RemoteKey) -> String? {
        for value in 0...9 where RemoteKey.digit(value) == key {
            return "KEY_\(value)"
        }
        return nil
    }
}
