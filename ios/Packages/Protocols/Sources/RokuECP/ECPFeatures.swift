import RemoteCore

/// Roku key names for the canonical keys (docs/protocols/roku.md section 5.10). Keys Roku does not
/// have stay unmapped: there is no number pad, no colour key, no Pause (`Play` toggles), no Stop.
/// `.power` has no name of its own: the controller sends `PowerOn` or `PowerOff`.
/// `Search` is left out on purpose: it is Roku Voice's hold-to-talk key, and the phone has no
/// microphone path to the TV, so the button could not work.
enum ECPKeyMap {
    static func name(for key: RemoteKey) -> String? {
        switch key {
        case .up:
            return "Up"
        case .down:
            return "Down"
        case .left:
            return "Left"
        case .right:
            return "Right"
        case .select:
            return "Select"
        case .back:
            return "Back"
        case .home:
            return "Home"
        case .info:
            return "Info"
        case .playPause:
            return "Play"
        case .rewind:
            return "Rev"
        case .fastForward:
            return "Fwd"
        case .skipBackward:
            return "InstantReplay"
        case .volumeUp:
            return "VolumeUp"
        case .volumeDown:
            return "VolumeDown"
        case .mute:
            return "VolumeMute"
        case .channelUp:
            return "ChannelUp"
        case .channelDown:
            return "ChannelDown"
        case .powerOff:
            return "PowerOff"
        case .powerOn:
            return "PowerOn"
        default:
            return nil
        }
    }
}

/// What a connected Roku supports, from device-info, the app list and the channel list
/// (docs/protocols/roku.md section 8). Never assumed: a control appears only when the device says
/// it can work.
struct ECPFeatures: Hashable, Sendable {
    /// The Live TV input of Roku TVs; channel commands go through it.
    static let tunerID = "tvinput.dtv"
    /// The prefix of every input id (`tvinput.hdmi1`, `tvinput.dtv`).
    static let inputPrefix = "tvinput."

    /// `appID` when it names an input of a TV that lists inputs (`.inputList`); nil for an app, the
    /// home screen or a player. Feeds `ControllerState.currentInputID`.
    static func inputID(_ appID: String?, capabilities: Set<Capability>) -> String? {
        guard let appID, appID.hasPrefix(inputPrefix), capabilities.contains(.inputList) else {
            return nil
        }
        return appID
    }

    static let navigationKeys: Set<RemoteKey> = [.up, .down, .left, .right, .select, .back, .home, .info]
    static let transportKeys: Set<RemoteKey> = [.playPause, .rewind, .fastForward, .skipBackward]
    static let volumeKeys: Set<RemoteKey> = [.volumeUp, .volumeDown, .mute]
    static let powerKeys: Set<RemoteKey> = [.power, .powerOff, .powerOn]
    static let channelKeys: Set<RemoteKey> = [.channelUp, .channelDown]
    /// Keys Roku repeats while held between `keydown` and `keyup`, like its own remote.
    static let holdKeys: Set<RemoteKey> = [
        .up, .down, .left, .right, .volumeUp, .volumeDown, .channelUp, .channelDown, .rewind, .fastForward,
    ]

    var capabilities: Set<Capability> = []
    var supportedKeys: Set<RemoteKey> = []
    var holdableKeys: Set<RemoteKey> = []

    /// - Parameters:
    ///   - apps: the app list, nil when it could not be read (no launcher then).
    ///   - channels: the channel list of a Roku TV, nil when not read.
    init(deviceInfo: RokuDeviceInfo, apps: [RokuApp]?, channels: [RokuTVChannel]?) {
        add([.dpad, .touchpad, .mediaTransport, .keyboard], keys: Self.navigationKeys.union(Self.transportKeys))
        // Roku TVs act themselves; players only through HDMI-CEC, when the OS 15.0 flags say so.
        if deviceInfo.isTV || deviceInfo.supportsAudioVolumeControl == true {
            add([.volume, .mute], keys: Self.volumeKeys)
        }
        if deviceInfo.isTV || deviceInfo.supportsTVPowerControl == true {
            add([.power, .powerOn], keys: Self.powerKeys)
        }
        if let apps {
            add([.appList, .appLaunch, .appIcons, .deepLink])
            if deviceInfo.isTV, apps.contains(where: \.isInput) {
                add([.inputList, .inputSwitch])
            }
            if deviceInfo.isTV, apps.contains(where: { $0.id == Self.tunerID }) {
                add([.channel], keys: Self.channelKeys)
            }
        }
        if deviceInfo.isTV, let channels, channels.contains(where: { !$0.userHidden }) {
            add([.channelList])
        }
        holdableKeys = supportedKeys.intersection(Self.holdKeys)
    }

    private mutating func add(_ newCapabilities: Set<Capability>, keys: Set<RemoteKey> = []) {
        capabilities.formUnion(newCapabilities)
        supportedKeys.formUnion(keys)
    }
}
