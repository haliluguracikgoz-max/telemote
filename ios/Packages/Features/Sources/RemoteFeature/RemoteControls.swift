import Foundation
import RemoteCore

/// Which controls the remote screen shows, from the keys the TV accepts
/// (`ControllerState.supportedKeys`, or `TVDevice.supportedKeys` before it reports them) and, for
/// the Source key, the capabilities it reports. The UI is capability-driven: it never shows a
/// disabled or broken control. A group appears only when the TV accepts all of its keys (all four
/// arrows, both volume keys, all ten digits).
public struct RemoteControls: Hashable, Sendable {
    /// What the power button sends: `.power` (toggle) when the TV accepts it, else `.powerOff`.
    public let powerKey: RemoteKey?
    /// The four arrows.
    public let hasDPad: Bool
    /// OK, in the middle of the D-pad.
    public let hasSelect: Bool
    /// Back, Home and Menu, in that order, as far as the TV accepts them.
    public let navigationKeys: [RemoteKey]
    public let hasVolume: Bool
    public let hasMute: Bool
    public let hasChannel: Bool
    public let hasNumberPad: Bool
    public let hasPreviousChannel: Bool
    /// The main transport row in physical order: rewind, play/pause (or play and pause), fast
    /// forward.
    public let transportKeys: [RemoteKey]
    /// The smaller transport row: skip back, stop, record, skip forward.
    public let secondaryTransportKeys: [RemoteKey]
    /// The Source key (#27): the TV's own Source key, or the list of its inputs.
    public let source: SourceButton?
    /// Every key a visible control sends. Presses of other keys are ignored.
    public let visibleKeys: Set<RemoteKey>

    /// No controls at all.
    public static let empty = RemoteControls(supportedKeys: [])

    public init(supportedKeys keys: Set<RemoteKey>, capabilities: Set<Capability> = []) {
        if keys.contains(.power) {
            powerKey = .power
        } else if keys.contains(.powerOff) {
            powerKey = .powerOff
        } else {
            powerKey = nil
        }
        let arrows: Set<RemoteKey> = [.up, .down, .left, .right]
        let digits = Set((0...9).compactMap { RemoteKey.digit($0) })
        hasDPad = keys.isSuperset(of: arrows)
        hasSelect = keys.contains(.select)
        navigationKeys = [RemoteKey.back, .home, .menu].filter { keys.contains($0) }
        hasVolume = keys.isSuperset(of: [.volumeUp, .volumeDown])
        hasMute = keys.contains(.mute)
        hasChannel = keys.isSuperset(of: [.channelUp, .channelDown])
        hasNumberPad = digits.count == 10 && keys.isSuperset(of: digits)
        hasPreviousChannel = keys.contains(.previousChannel)
        var transport: [RemoteKey] = []
        if keys.contains(.rewind) {
            transport.append(.rewind)
        }
        if keys.contains(.playPause) {
            transport.append(.playPause)
        } else {
            transport += [RemoteKey.play, .pause].filter { keys.contains($0) }
        }
        if keys.contains(.fastForward) {
            transport.append(.fastForward)
        }
        transportKeys = transport
        secondaryTransportKeys = [RemoteKey.skipBackward, .stop, .record, .skipForward].filter { keys.contains($0) }
        source = SourceButton(keys: keys, capabilities: capabilities)

        var visible = Set(navigationKeys + transport + secondaryTransportKeys)
        if let powerKey {
            visible.insert(powerKey)
        }
        let groups: [(isShown: Bool, keys: Set<RemoteKey>)] = [
            (hasDPad, arrows),
            (hasSelect, [.select]),
            (hasVolume, [.volumeUp, .volumeDown]),
            (hasMute, [.mute]),
            (hasChannel, [.channelUp, .channelDown]),
            (hasNumberPad, digits),
            (hasPreviousChannel, [.previousChannel]),
            // The Source key sends it, or the input list offers it for the TV's own menu.
            (keys.contains(.input), [.input]),
        ]
        for group in groups where group.isShown {
            visible.formUnion(group.keys)
        }
        visibleKeys = visible
    }

    /// Whether a visible control sends `key`.
    public func shows(_ key: RemoteKey) -> Bool {
        visibleKeys.contains(key)
    }

    /// True when the TV reported nothing the remote can show.
    public var isEmpty: Bool {
        visibleKeys.isEmpty
    }

    /// Keys a TV with these stored capabilities (`TVDevice.capabilities`) is expected to accept.
    /// Draws a saved TV's remote at once at launch, before it reconnects; the live key list
    /// replaces it as soon as the TV reports one.
    public static func impliedKeys(for capabilities: Set<Capability>) -> Set<RemoteKey> {
        var keys: Set<RemoteKey> = []
        if capabilities.contains(.dpad) {
            keys.formUnion([.up, .down, .left, .right, .select, .back, .home])
        }
        if capabilities.contains(.volume) {
            keys.formUnion([.volumeUp, .volumeDown])
        }
        if capabilities.contains(.mute) {
            keys.insert(.mute)
        }
        if capabilities.contains(.channel) {
            keys.formUnion([.channelUp, .channelDown])
        }
        if capabilities.contains(.numberPad) {
            keys.formUnion((0...9).compactMap { RemoteKey.digit($0) })
        }
        if capabilities.contains(.mediaTransport) {
            keys.formUnion([.rewind, .playPause, .fastForward])
        }
        if capabilities.contains(.power) {
            keys.insert(.power)
        }
        return keys
    }
}

/// How a key reacts to a press, decided from the key and the TV.
public enum PressBehavior: Hashable, Sendable {
    /// Sent once when the press completes (the finger lifts on the key), like a standard button;
    /// sliding off cancels it. Home, digits, play/pause, and power always.
    case tap
    /// Pressed the moment the finger lands and released when it lifts: the engine sends one tap
    /// at once, then repeats while held (or holds natively). Arrows, volume, channels, rewind
    /// and fast forward.
    case repeating
    /// A tap when released before `RemoteTiming.longPressDelay`, else a native long press that
    /// lasts until the finger lifts (keys in `ControllerState.holdableKeys`, such as OK on
    /// Android TV).
    case longPress

    public init(key: RemoteKey, holdableKeys: Set<RemoteKey>) {
        if key.repeatsWhileHeld {
            self = .repeating
        } else if holdableKeys.contains(key), !key.isPowerKey {
            self = .longPress
        } else {
            self = .tap
        }
    }
}

extension RemoteKey {
    /// Power keys act on a completed tap only: sliding off the button never switches the TV off.
    var isPowerKey: Bool {
        self == .power || self == .powerOff || self == .powerOn
    }
}
