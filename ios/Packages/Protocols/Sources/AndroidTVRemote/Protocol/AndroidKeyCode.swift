import Foundation
import RemoteCore

/// Android key codes (`KEYCODE_*`) that the TV's Remote Service injects: the 68 codes of AOSP
/// `TvKeys.h` (§7.4). The TV drops any other code, so keys without one here (exit, input, previous
/// channel, discrete power on and off) are never offered.
enum AndroidKeyCode {
    static let power: Int32 = 26
    static let enter: Int32 = 66
    static let delete: Int32 = 67
    /// The TV's sound. `KEYCODE_MUTE` (91) is the microphone mute in Android.
    static let volumeMute: Int32 = 164

    /// Every key the TV can inject.
    static let supportedKeys: Set<RemoteKey> = Set(RemoteKey.allCases.filter { AndroidKeyCode.code(for: $0) != nil })

    /// The key code for `key`, or nil when the TV cannot inject it.
    static func code(for key: RemoteKey) -> Int32? {
        switch key {
        case .up: 19
        case .down: 20
        case .left: 21
        case .right: 22
        case .select: 23
        case .back: 4
        case .home: 3
        case .menu: 82
        case .info: 165
        case .guide: 172
        case .volumeUp: 24
        case .volumeDown: 25
        case .mute: volumeMute
        case .channelUp: 166
        case .channelDown: 167
        case .power: power
        case .digit0: 7
        case .digit1: 8
        case .digit2: 9
        case .digit3: 10
        case .digit4: 11
        case .digit5: 12
        case .digit6: 13
        case .digit7: 14
        case .digit8: 15
        case .digit9: 16
        case .play: 126
        case .pause: 127
        case .playPause: 85
        case .stop: 86
        case .rewind: 89
        case .fastForward: 90
        case .skipBackward: 88
        case .skipForward: 87
        case .record: 130
        case .red: 183
        case .green: 184
        case .yellow: 185
        case .blue: 186
        case .search: 84
        case .captions: 175
        case .settings: 176
        case .buttonA: 96
        case .buttonB: 97
        case .buttonX: 99
        case .buttonY: 100
        case .exit, .previousChannel, .powerOff, .powerOn, .input: nil
        }
    }
}
