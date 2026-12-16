// Ported from ios/Packages/Protocols/Sources/RokuECP/ECPParser.swift.
package app.telemote.protocols.roku

import app.telemote.core.Bytes
import app.telemote.core.TVError

/**
 * Parsers for ECP answers (docs/protocols/roku.md sections 5 and 9.3). Each one takes the raw body,
 * applies the XML rules of [EcpXml], checks the root element and returns the fields the adapter
 * uses; anything malformed throws [TVError.ProtocolViolation]. The outputs match the `expect`
 * blocks of `shared/protocol-fixtures/roku/manifest.json` field for field.
 */
internal object EcpParser {
    /** Where the display name comes from, in this order. */
    private val NAME_SOURCES = listOf(
        "user-device-name",
        "friendly-device-name",
        "default-device-name",
        "friendly-model-name",
        "model-name",
    )

    fun deviceInfo(data: Bytes): RokuDeviceInfo {
        val root = document(data, "device-info")
        fun text(name: String): String? = EcpText.nonEmpty(root.childText(name))
        val powerMode = text("power-mode")
        return RokuDeviceInfo(
            serialNumber = text("serial-number"),
            deviceId = text("device-id"),
            udn = text("udn"),
            vendorName = text("vendor-name"),
            modelName = text("model-name"),
            modelNumber = text("model-number"),
            displayName = NAME_SOURCES.firstNotNullOfOrNull { text(it) } ?: "Roku",
            userDeviceLocation = text("user-device-location"),
            isTv = EcpValue.bool(text("is-tv")) ?: false,
            softwareVersion = text("software-version"),
            softwareBuild = text("software-build"),
            networkType = text("network-type"),
            wifiMac = EcpValue.mac(text("wifi-mac")),
            ethernetMac = EcpValue.mac(text("ethernet-mac")),
            powerMode = powerMode,
            isPoweredOn = powerMode == "PowerOn",
            ecpSettingMode = text("ecp-setting-mode")?.lowercase(),
            supportsWakeOnWlan = EcpValue.bool(text("supports-wake-on-wlan")) ?: false,
            supportsFindRemote = EcpValue.bool(text("supports-find-remote")) ?: false,
            supportsTvPowerControl = EcpValue.bool(text("supports-tv-power-control")),
            supportsAudioVolumeControl = EcpValue.bool(text("supports-audio-volume-control")),
        )
    }

    /** `<app id type>name</app>` entries; entries without an id are dropped and a repeated id keeps its first entry. */
    fun apps(data: Bytes): List<RokuApp> {
        val root = document(data, "apps")
        val seen = HashSet<String>()
        val apps = ArrayList<RokuApp>()
        for (element in root.children) {
            if (element.name != "app") continue
            val fields = appFields(element)
            val id = fields.id ?: continue
            if (!seen.add(id)) continue
            apps.add(RokuApp(id, fields.name, fields.type))
        }
        return apps
    }

    fun activeApp(data: Bytes): RokuActiveApp {
        val root = document(data, "active-app")
        val app = root.child("app")?.let { appFields(it) }
        return RokuActiveApp(
            appId = app?.id,
            name = EcpText.nonEmpty(app?.name),
            type = app?.type,
            isHome = app?.id == null,
            screensaverActive = root.child("screensaver") != null,
        )
    }

    fun mediaPlayer(data: Bytes): RokuMediaPlayer {
        val root = document(data, "player")
        val state = root.attribute("state")?.let { RokuMediaPlayer.State.of(it.lowercase()) }
        return RokuMediaPlayer(
            state = state ?: RokuMediaPlayer.State.Unknown,
            error = EcpValue.bool(root.attributes["error"]) ?: false,
            appId = EcpText.nonEmpty(root.child("plugin")?.attribute("id")),
            positionMs = EcpValue.milliseconds(root.childText("position")),
            durationMs = EcpValue.milliseconds(root.childText("duration")),
            isLive = EcpValue.bool(root.childText("is_live")) ?: false,
        )
    }

    /** Channels without a number are dropped. */
    fun tvChannels(data: Bytes): List<RokuTVChannel> {
        val root = document(data, "tv-channels")
        val channels = ArrayList<RokuTVChannel>()
        for (element in root.children) {
            if (element.name != "channel") continue
            val number = EcpText.nonEmpty(element.childText("number")) ?: continue
            channels.add(
                RokuTVChannel(
                    number = number,
                    name = EcpText.nonEmpty(element.childText("name")),
                    userHidden = EcpValue.bool(element.childText("user-hidden")) ?: false,
                ),
            )
        }
        return channels
    }

    /** Null when there is no channel with a number. */
    fun tvActiveChannel(data: Bytes): RokuTVActiveChannel? {
        val root = document(data, "tv-channel")
        val channel = root.child("channel") ?: return null
        val number = EcpText.nonEmpty(channel.childText("number")) ?: return null
        return RokuTVActiveChannel(
            number = number,
            name = EcpText.nonEmpty(channel.childText("name")),
            activeInput = EcpValue.bool(channel.childText("active-input")) ?: false,
            programTitle = EcpText.nonEmpty(channel.childText("program-title")),
        )
    }

    /** The `global` level and mute; a level outside 0..100 is null. */
    fun audioDevice(data: Bytes): RokuAudioDevice {
        val root = document(data, "audio-device")
        val global = root.child("global")
        val volume = EcpValue.integer(global?.childText("volume"))
        return RokuAudioDevice(
            volume = volume?.takeIf { it in 0L..100L }?.toInt(),
            muted = EcpValue.bool(global?.childText("muted")),
        )
    }

    fun rootDescription(data: Bytes): RokuRootDescription {
        val root = document(data, "root")
        val device = root.child("device") ?: throw TVError.ProtocolViolation("No device in the root description")
        fun text(name: String): String? = EcpText.nonEmpty(device.childText(name))
        return RokuRootDescription(
            isRokuEcp = text("deviceType") == "urn:roku-com:device:player:1-0",
            friendlyName = text("friendlyName"),
            manufacturer = text("manufacturer"),
            modelName = text("modelName"),
            serialNumber = text("serialNumber"),
            udn = text("UDN"),
        )
    }

    private fun document(data: Bytes, rootName: String): EcpXmlElement {
        val root = EcpXml.parse(data)
        if (root.name != rootName) {
            throw TVError.ProtocolViolation("Unexpected XML root element")
        }
        return root
    }

    /** An `<app>` element's id and type (trimmed, null when empty) and name (trimmed text). */
    private fun appFields(element: EcpXmlElement): AppFields = AppFields(
        id = EcpText.nonEmpty(element.attribute("id")),
        name = EcpText.trimmed(element.text),
        type = EcpText.nonEmpty(element.attribute("type")),
    )

    private data class AppFields(val id: String?, val name: String, val type: String?)
}

/** Value rules shared by the parsers, as in the reference client. */
internal object EcpValue {
    private const val MAXIMUM_DIGITS = 15

    /** `true` or `false` in any case; anything else, empty or missing is null. */
    fun bool(text: String?): Boolean? = when (text?.let { EcpText.trimmed(it).lowercase() }) {
        "true" -> true
        "false" -> false
        else -> null
    }

    /** An optionally negative decimal integer of 1 to 15 ASCII digits. */
    fun integer(text: String?): Long? {
        val value = EcpText.trimmed(text ?: return null)
        val digits = if (value.startsWith("-")) value.substring(1) else value
        if (digits.length !in 1..MAXIMUM_DIGITS || !digits.all { EcpText.isAsciiDigit(it.code) }) {
            return null
        }
        return value.toLongOrNull()
    }

    /** `"6916 ms"` or `"6916"`: 1 to 15 ASCII digits, optionally followed by `ms` in any case. */
    fun milliseconds(text: String?): Long? {
        val value = EcpText.trimmed(text ?: return null)
        val digitCount = value.takeWhile { EcpText.isAsciiDigit(it.code) }.length
        if (digitCount !in 1..MAXIMUM_DIGITS) {
            return null
        }
        val unit = value.substring(digitCount).trimStart { EcpText.isWhitespace(it.code) }
        if (unit.isNotEmpty() && unit.lowercase() != "ms") {
            return null
        }
        return value.substring(0, digitCount).toLongOrNull()
    }

    /**
     * Six two-digit hexadecimal groups with one kind of separator (`:` or `-`), normalized to
     * lowercase `aa:bb:cc:dd:ee:ff`.
     */
    fun mac(text: String?): String? {
        val value = EcpText.trimmed(text ?: return null)
        if (value.length != 17 || (value[2] != ':' && value[2] != '-')) {
            return null
        }
        val separator = value[2]
        val isWellFormed = value.indices.all { offset ->
            if (offset % 3 == 2) value[offset] == separator else EcpText.isAsciiHexDigit(value[offset].code)
        }
        if (!isWellFormed) {
            return null
        }
        return value.replace('-', ':').lowercase()
    }
}
