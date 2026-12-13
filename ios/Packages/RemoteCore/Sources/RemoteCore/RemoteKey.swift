/// Canonical remote keys. Each adapter maps the keys its TV supports to protocol key codes and lists
/// them in `ControllerState.supportedKeys`.
public enum RemoteKey: String, Codable, Sendable, CaseIterable {
    // Navigation
    case up, down, left, right, select, back, home, menu, exit, info, guide
    // Volume and channels
    case volumeUp, volumeDown, mute, channelUp, channelDown, previousChannel
    // Power
    case power, powerOff, powerOn
    // Number pad
    case digit0, digit1, digit2, digit3, digit4, digit5, digit6, digit7, digit8, digit9
    // Media transport
    case play, pause, playPause, stop, rewind, fastForward, skipBackward, skipForward, record
    // Colour keys
    case red, green, yellow, blue
    // Other
    case input, search, captions, settings
    // Game pad
    case buttonA, buttonB, buttonX, buttonY

    /// The number-pad key for a digit from 0 to 9.
    public static func digit(_ value: Int) -> RemoteKey? {
        switch value {
        case 0: .digit0
        case 1: .digit1
        case 2: .digit2
        case 3: .digit3
        case 4: .digit4
        case 5: .digit5
        case 6: .digit6
        case 7: .digit7
        case 8: .digit8
        case 9: .digit9
        default: nil
        }
    }

    /// Keys that repeat while held: the command engine emulates holding them with repeated taps
    /// on TVs without native press-and-hold.
    public var repeatsWhileHeld: Bool {
        switch self {
        case .up, .down, .left, .right, .volumeUp, .volumeDown, .channelUp, .channelDown, .rewind, .fastForward:
            true
        default:
            false
        }
    }
}

/// How a key is pressed.
public enum KeyAction: String, Codable, Sendable {
    /// Press and release.
    case tap
    /// Start of a long press (only for keys in `ControllerState.holdableKeys`).
    case down
    /// End of a long press.
    case up
}
