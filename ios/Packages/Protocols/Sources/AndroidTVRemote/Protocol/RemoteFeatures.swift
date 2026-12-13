import Foundation
import RemoteCore

/// Feature bits in `remote_configure.code1` and `remote_set_active.active` (§7.2). The session uses
/// the bits both sides announce; the UI shows only the controls they unlock.
struct RemoteFeatures: OptionSet, Hashable, Sendable {
    let rawValue: Int32

    static let ping = RemoteFeatures(rawValue: 1)
    static let key = RemoteFeatures(rawValue: 2)
    static let ime = RemoteFeatures(rawValue: 4)
    static let voice = RemoteFeatures(rawValue: 8)
    static let unknown1 = RemoteFeatures(rawValue: 16)
    static let power = RemoteFeatures(rawValue: 32)
    static let volume = RemoteFeatures(rawValue: 64)
    static let appLink = RemoteFeatures(rawValue: 512)

    /// What Telemote asks for: 615, as tronikos does. VOICE (8) stays off until the app streams
    /// microphone audio (§8).
    static let requested: RemoteFeatures = [.ping, .key, .ime, .power, .volume, .appLink]

    /// Controls that need only key events (§7.4). Volume and power change through keys; levels and
    /// the power state are reports from the TV (§7.7).
    private static let keyCapabilities: Set<Capability> = [
        .dpad, .touchpad, .volume, .mute, .channel, .power, .numberPad, .mediaTransport, .colorKeys, .gamepad,
    ]

    /// The capabilities these features give. Remote v2 has no app, channel or input lists, no
    /// absolute volume and no way to turn on a TV that left the network, so those never appear.
    var capabilities: Set<Capability> {
        var result: Set<Capability> = []
        if contains(.key) {
            result.formUnion(Self.keyCapabilities)
        }
        if contains(.ime) {
            result.insert(.keyboard)
        }
        if contains(.appLink) {
            result.formUnion([.appLaunch, .deepLink])
        }
        return result
    }
}
