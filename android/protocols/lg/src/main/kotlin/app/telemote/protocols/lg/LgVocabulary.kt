// Ported from ios/Packages/Protocols/Sources/LGWebOS/LGVocabulary.swift.
package app.telemote.protocols.lg

import app.telemote.core.DeviceCredentials
import app.telemote.core.MacAddress
import app.telemote.protocols.support.JsonValue

/** SSAP URIs (docs/protocols/lg.md section 7). */
internal object LgUri {
    const val GET_SYSTEM_INFO = "ssap://system/getSystemInfo"
    const val GET_SERVICE_LIST = "ssap://api/getServiceList"
    const val VOLUME_UP = "ssap://audio/volumeUp"
    const val VOLUME_DOWN = "ssap://audio/volumeDown"
    const val SET_VOLUME = "ssap://audio/setVolume"
    const val SET_MUTE = "ssap://audio/setMute"
    const val GET_VOLUME = "ssap://audio/getVolume"
    const val LAUNCH = "ssap://system.launcher/launch"
    const val LIST_LAUNCH_POINTS = "ssap://com.webos.applicationManager/listLaunchPoints"
    const val GET_FOREGROUND_APP_INFO = "ssap://com.webos.applicationManager/getForegroundAppInfo"
    const val CHANNEL_UP = "ssap://tv/channelUp"
    const val CHANNEL_DOWN = "ssap://tv/channelDown"
    const val OPEN_CHANNEL = "ssap://tv/openChannel"
    const val GET_CHANNEL_LIST = "ssap://tv/getChannelList"
    const val GET_EXTERNAL_INPUT_LIST = "ssap://tv/getExternalInputList"
    const val SWITCH_INPUT = "ssap://tv/switchInput"
    const val TURN_OFF = "ssap://system/turnOff"
    const val GET_POWER_STATE = "ssap://com.webos.service.tvpower/power/getPowerState"
    const val TURN_OFF_SCREEN = "ssap://com.webos.service.tvpower/power/turnOffScreen"
    const val TURN_ON_SCREEN = "ssap://com.webos.service.tvpower/power/turnOnScreen"

    /** webOS 4.x screen service, which needs `{"standbyMode":"active"}`. */
    const val LEGACY_TURN_OFF_SCREEN = "ssap://com.webos.service.tv.power/turnOffScreen"
    const val LEGACY_TURN_ON_SCREEN = "ssap://com.webos.service.tv.power/turnOnScreen"
    const val REGISTER_REMOTE_KEYBOARD = "ssap://com.webos.service.ime/registerRemoteKeyboard"
    const val INSERT_TEXT = "ssap://com.webos.service.ime/insertText"
    const val DELETE_CHARACTERS = "ssap://com.webos.service.ime/deleteCharacters"
    const val SEND_ENTER_KEY = "ssap://com.webos.service.ime/sendEnterKey"
    const val GET_POINTER_INPUT_SOCKET = "ssap://com.webos.service.networkinput/getPointerInputSocket"
    const val GET_NETWORK_INFO = "ssap://com.webos.service.connectionmanager/getinfo"
    const val MEDIA_PLAY = "ssap://media.controls/play"
    const val MEDIA_PAUSE = "ssap://media.controls/pause"
    const val MEDIA_STOP = "ssap://media.controls/stop"
    const val MEDIA_REWIND = "ssap://media.controls/rewind"
    const val MEDIA_FAST_FORWARD = "ssap://media.controls/fastForward"
}

/**
 * The manifest Telemote registers with: unsigned, listing the permissions an unsigned client is
 * granted (docs/protocols/lg.md section 6; fixture `manifest.json`). It never contains a signature
 * or anything copied from LG's own apps.
 */
internal object LgManifest {
    val PERMISSIONS: List<String> = listOf(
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
    )

    val json: JsonValue.Obj = JsonValue.Obj(
        mapOf(
            "manifestVersion" to JsonValue.Num(1),
            "appVersion" to JsonValue.Str("1.0"),
            "permissions" to JsonValue.Arr(PERMISSIONS.map { JsonValue.Str(it) }),
        ),
    )
}

/** Keys of `DeviceCredentials.extras` this adapter writes. Everything stays in the Keystore-backed store. */
internal object LgCredentialKey {
    /** `wss` once the TV registered over TLS: plain ws is never tried again for it. */
    const val TRANSPORT = "lg.transport"

    /** The TV the stored key belongs to (`deviceUUID` from `hello`). */
    const val DEVICE_UUID = "lg.deviceUUID"

    /** Wired and Wi-Fi MAC addresses for Wake-on-LAN, comma separated. Personal data: local only. */
    const val MAC_ADDRESSES = "lg.macAddresses"

    /**
     * Set when the TV refused the stored key on a connect without a pairing screen. Until the user
     * pairs again, such connects do not register, so the app never makes the TV prompt on its own
     * (issue #21). A successful registration removes it; the key itself always stays.
     */
    const val KEY_REFUSED = "lg.keyRefused"

    /** The MAC addresses stored under [MAC_ADDRESSES]. */
    fun storedMacAddresses(credentials: DeviceCredentials): List<MacAddress> {
        val text = credentials.extras[MAC_ADDRESSES] ?: return emptyList()
        return text.split(',').filter { it.isNotEmpty() }.take(4).mapNotNull(MacAddress::parse)
    }

    /** The text stored under [MAC_ADDRESSES]. */
    fun text(addresses: List<MacAddress>): String = addresses.joinToString(",")
}

/** What the controller follows on the TV (docs/protocols/lg.md section 8). */
internal enum class LgSubscription(val uri: String) {
    Power(LgUri.GET_POWER_STATE),
    ForegroundApp(LgUri.GET_FOREGROUND_APP_INFO),
    Volume(LgUri.GET_VOLUME),
    Inputs(LgUri.GET_EXTERNAL_INPUT_LIST),
    LaunchPoints(LgUri.LIST_LAUNCH_POINTS),

    /** Text field focus; followed only once the keyboard is used (section 10). */
    Keyboard(LgUri.REGISTER_REMOTE_KEYBOARD),
    ;

    companion object {
        /** Subscribed right after registering, in aiowebostv's order. */
        val AT_CONNECT: List<LgSubscription> = listOf(Power, ForegroundApp, Volume, Inputs, LaunchPoints)
    }
}
