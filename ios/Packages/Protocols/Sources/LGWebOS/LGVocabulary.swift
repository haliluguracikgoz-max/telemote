import Foundation
import ProtocolSupport
import RemoteCore

/// SSAP URIs (docs/protocols/lg.md section 7).
enum LGURI {
    static let getSystemInfo = "ssap://system/getSystemInfo"
    static let getServiceList = "ssap://api/getServiceList"
    static let volumeUp = "ssap://audio/volumeUp"
    static let volumeDown = "ssap://audio/volumeDown"
    static let setVolume = "ssap://audio/setVolume"
    static let setMute = "ssap://audio/setMute"
    static let getVolume = "ssap://audio/getVolume"
    static let launch = "ssap://system.launcher/launch"
    static let listLaunchPoints = "ssap://com.webos.applicationManager/listLaunchPoints"
    static let getForegroundAppInfo = "ssap://com.webos.applicationManager/getForegroundAppInfo"
    static let channelUp = "ssap://tv/channelUp"
    static let channelDown = "ssap://tv/channelDown"
    static let openChannel = "ssap://tv/openChannel"
    static let getChannelList = "ssap://tv/getChannelList"
    static let getExternalInputList = "ssap://tv/getExternalInputList"
    static let switchInput = "ssap://tv/switchInput"
    static let turnOff = "ssap://system/turnOff"
    static let getPowerState = "ssap://com.webos.service.tvpower/power/getPowerState"
    static let turnOffScreen = "ssap://com.webos.service.tvpower/power/turnOffScreen"
    static let turnOnScreen = "ssap://com.webos.service.tvpower/power/turnOnScreen"
    /// webOS 4.x screen service, which needs `{"standbyMode":"active"}`.
    static let legacyTurnOffScreen = "ssap://com.webos.service.tv.power/turnOffScreen"
    static let legacyTurnOnScreen = "ssap://com.webos.service.tv.power/turnOnScreen"
    static let registerRemoteKeyboard = "ssap://com.webos.service.ime/registerRemoteKeyboard"
    static let insertText = "ssap://com.webos.service.ime/insertText"
    static let deleteCharacters = "ssap://com.webos.service.ime/deleteCharacters"
    static let sendEnterKey = "ssap://com.webos.service.ime/sendEnterKey"
    static let getPointerInputSocket = "ssap://com.webos.service.networkinput/getPointerInputSocket"
    static let getNetworkInfo = "ssap://com.webos.service.connectionmanager/getinfo"
    static let mediaPlay = "ssap://media.controls/play"
    static let mediaPause = "ssap://media.controls/pause"
    static let mediaStop = "ssap://media.controls/stop"
    static let mediaRewind = "ssap://media.controls/rewind"
    static let mediaFastForward = "ssap://media.controls/fastForward"
}

/// The manifest Telemote registers with: unsigned, listing the permissions an unsigned client is
/// granted (docs/protocols/lg.md section 6; fixture `manifest.json`). It never contains a
/// signature or anything copied from LG's own apps.
enum LGManifest {
    static let permissions = [
        "LAUNCH",
        "LAUNCH_WEBAPP",
        "APP_TO_APP",
        "CLOSE",
        "CONTROL_AUDIO",
        "CONTROL_DISPLAY",
        "CONTROL_INPUT_JOYSTICK",
        "CONTROL_INPUT_MEDIA_PLAYBACK",
        "CONTROL_INPUT_TEXT",
        "CONTROL_INPUT_TV",
        "CONTROL_MOUSE_AND_KEYBOARD",
        "CONTROL_POWER",
        "CONTROL_TV_SCREEN",
        "READ_APP_STATUS",
        "READ_CURRENT_CHANNEL",
        "READ_INPUT_DEVICE_LIST",
        "READ_INSTALLED_APPS",
        "READ_NETWORK_STATE",
        "READ_POWER_STATE",
        "READ_RUNNING_APPS",
        "READ_SETTINGS",
        "READ_TV_CHANNEL_LIST",
        "WRITE_NOTIFICATION_TOAST",
    ]

    static var json: JSONValue {
        [
            "manifestVersion": 1,
            "appVersion": "1.0",
            "permissions": .array(permissions.map { JSONValue.string($0) }),
        ]
    }
}

/// Keys of `DeviceCredentials.extras` this adapter writes. Everything stays in the Keychain.
enum LGCredentialKey {
    /// `wss` once the TV registered over TLS: plain ws is never tried again for it.
    static let transport = "lg.transport"
    /// The TV the stored key belongs to (`deviceUUID` from `hello`).
    static let deviceUUID = "lg.deviceUUID"
    /// Wired and Wi-Fi MAC addresses for Wake-on-LAN, comma separated. Personal data: local only.
    static let macAddresses = "lg.macAddresses"
    /// Set when the TV refused the stored key on a connect without a pairing screen. Until the user
    /// pairs again, such connects do not register, so the app never makes the TV prompt on its
    /// own (issue #21). A successful registration removes it; the key itself always stays.
    static let keyRefused = "lg.keyRefused"

    /// The MAC addresses stored under `macAddresses`.
    static func storedMACAddresses(_ credentials: DeviceCredentials) -> [MACAddress] {
        guard let text = credentials.extras[macAddresses] else { return [] }
        return text.split(separator: ",").prefix(4).compactMap { MACAddress(String($0)) }
    }

    /// The text stored under `macAddresses`.
    static func text(_ addresses: [MACAddress]) -> String {
        addresses.map(\.description).joined(separator: ",")
    }
}

/// What the controller follows on the TV (docs/protocols/lg.md section 8).
enum LGSubscription: CaseIterable, Sendable {
    case power
    case foregroundApp
    case volume
    case inputs
    case launchPoints
    /// Text field focus; followed only once the keyboard is used (section 10).
    case keyboard

    /// Subscribed right after registering, in aiowebostv's order.
    static let atConnect: [LGSubscription] = [.power, .foregroundApp, .volume, .inputs, .launchPoints]

    var uri: String {
        switch self {
        case .power: LGURI.getPowerState
        case .foregroundApp: LGURI.getForegroundAppInfo
        case .volume: LGURI.getVolume
        case .inputs: LGURI.getExternalInputList
        case .launchPoints: LGURI.listLaunchPoints
        case .keyboard: LGURI.registerRemoteKeyboard
        }
    }
}
