// Decoders for SSAP payloads (docs/protocols/lg.md sections 5 and 7). Pure and defensive: a field
// with the wrong type or out of range is left out, never trusted.
// Ported from ios/Packages/Protocols/Sources/LGWebOS/LGPayloads.swift.
package app.telemote.protocols.lg

import app.telemote.core.MacAddress
import app.telemote.core.TVError
import app.telemote.protocols.support.JsonValue
import app.telemote.transport.HostAddress
import java.net.URI
import java.net.URISyntaxException
import java.text.BreakIterator
import java.util.Locale

/** Text from the TV: display names are cleaned, identifiers that go back to the TV are checked. */
internal object LgText {
    /** Display names are cut to this many characters. */
    const val MAXIMUM_NAME_LENGTH: Int = 128

    /** Identifiers (app, input, channel ids) longer than this many UTF-8 bytes are refused. */
    const val MAXIMUM_IDENTIFIER_BYTES: Int = 512

    /**
     * A name to show: control characters, bidirectional controls and line separators removed,
     * whitespace trimmed, cut to [MAXIMUM_NAME_LENGTH] characters. Null when nothing is left.
     */
    fun displayName(raw: String?): String? {
        if (raw == null) return null
        val kept = StringBuilder()
        var index = 0
        var scalars = 0
        while (index < raw.length && scalars < MAXIMUM_NAME_LENGTH * 4) {
            val codePoint = raw.codePointAt(index)
            index += Character.charCount(codePoint)
            scalars += 1
            if (isDisplayable(codePoint)) {
                kept.appendCodePoint(codePoint)
            }
        }
        return prefix(kept.toString().trim(), MAXIMUM_NAME_LENGTH).ifEmpty { null }
    }

    /**
     * An identifier the TV gave and gets back unchanged: null when empty, too long or containing
     * control characters.
     */
    fun identifier(raw: String?): String? {
        if (raw.isNullOrEmpty() || utf8Length(raw) > MAXIMUM_IDENTIFIER_BYTES) return null
        return if (raw.any { Character.getType(it) == Character.CONTROL.toInt() }) null else raw
    }

    /** The first [maximum] user-perceived characters (grapheme clusters) of [text], as Swift's `prefix`. */
    fun prefix(text: String, maximum: Int): String {
        if (text.length <= maximum) return text
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        var end = 0
        repeat(maximum) {
            val next = iterator.next()
            if (next == BreakIterator.DONE) return text
            end = next
        }
        return text.substring(0, end)
    }

    /** The number of user-perceived characters (grapheme clusters) in [text], as Swift's `count`. */
    fun characterCount(text: String): Int {
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        var count = 0
        while (iterator.next() != BreakIterator.DONE) {
            count += 1
        }
        return count
    }

    /** The UTF-8 size of [text], counted without encoding it; an unpaired surrogate counts as U+FFFD. */
    fun utf8Length(text: String): Long {
        var count = 0L
        var index = 0
        while (index < text.length) {
            val char = text[index]
            count += when {
                char.code < 0x80 -> 1
                char.code < 0x800 -> 2
                char.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate() -> {
                    index += 1
                    4
                }
                else -> 3
            }
            index += 1
        }
        return count
    }

    /**
     * Swift's `Int(text)` for short numbers: an optional sign, then 1 to 9 ASCII digits. Null for
     * anything else, so a non-ASCII digit or a longer number is never read.
     */
    fun smallInteger(text: String): Int? {
        val digits = if (text.startsWith('+') || text.startsWith('-')) text.substring(1) else text
        if (digits.isEmpty() || digits.length > 9 || !digits.all { it in '0'..'9' }) return null
        val value = digits.toInt()
        return if (text.startsWith('-')) -value else value
    }

    private val HIDDEN_TYPES = setOf(
        Character.CONTROL.toInt(),
        Character.SURROGATE.toInt(),
        Character.LINE_SEPARATOR.toInt(),
        Character.PARAGRAPH_SEPARATOR.toInt(),
    )

    private fun isDisplayable(codePoint: Int): Boolean {
        // Bidirectional marks, embeddings, overrides and isolates.
        if (codePoint == 0x200E || codePoint == 0x200F || codePoint in 0x202A..0x202E || codePoint in 0x2066..0x2069) {
            return false
        }
        return Character.getType(codePoint) !in HIDDEN_TYPES
    }
}

/** Host comparisons for URLs the TV reports. */
internal object LgHost {
    /** True when [host] is the same address as [tvHost] (brackets, zone and case ignored). */
    fun isSame(host: String, tvHost: String): Boolean {
        val lhs4 = HostAddress.ipv4Octets(host)
        val rhs4 = HostAddress.ipv4Octets(tvHost)
        if (lhs4 != null && rhs4 != null) return lhs4 == rhs4
        val lhs6 = HostAddress.ipv6Bytes(host)
        val rhs6 = HostAddress.ipv6Bytes(tvHost)
        if (lhs6 != null && rhs6 != null) return lhs6 == rhs6
        return host.isNotEmpty() && host.lowercase(Locale.ROOT) == tvHost.lowercase(Locale.ROOT)
    }

    /** Parses [text] as a URI reference; null when it is not one. */
    fun parseUri(text: String): URI? =
        try {
            URI(text)
        } catch (_: URISyntaxException) {
            null
        }
}

/** Icon URLs the app may load: http or https on the TV itself (icons are served on port 3000). */
internal object LgIcons {
    const val MAXIMUM_LENGTH: Int = 2_048

    fun url(raw: String?, tvHost: String): String? {
        if (raw == null || LgText.utf8Length(raw) > MAXIMUM_LENGTH) return null
        val uri = LgHost.parseUri(raw) ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host ?: return null
        if (!LgHost.isSame(host, tvHost) || uri.rawUserInfo != null) return null
        return uri.toString()
    }
}

/** What `hello` says about the TV (docs/protocols/lg.md section 5.1). */
internal data class LgHelloInfo(
    /** The TV's stable identity: the stored key belongs to it. A device identifier: never logged. */
    val deviceUuid: String? = null,
    /** The major number of `deviceOSReleaseVersion` (11 on webOS 26-generation firmware). */
    val releaseMajor: Int? = null,
) {
    companion object {
        fun from(payload: Map<String, JsonValue>): LgHelloInfo = LgHelloInfo(
            deviceUuid = LgText.identifier(payload["deviceUUID"]?.stringValue),
            releaseMajor = payload["deviceOSReleaseVersion"]?.stringValue?.let(::majorVersion),
        )

        /** `"11.2.0"` gives 11; null for anything that does not start with a small number. */
        fun majorVersion(text: String): Int? {
            val first = text.split('.').firstOrNull { it.isNotEmpty() } ?: return null
            if (first.length > 3) return null
            return LgText.smallInteger(first)?.takeIf { it >= 0 }
        }
    }
}

/** The client key in a `registered` payload (docs/protocols/lg.md section 5.3). */
internal object LgClientKey {
    /** Keys are 32 hex characters in practice; treat them as opaque up to this length. */
    const val MAXIMUM_LENGTH: Int = 256

    /**
     * The new key; null when the TV sent none (keep the stored one). A key that is not a short,
     * printable ASCII string fails the registration.
     */
    fun parse(payload: Map<String, JsonValue>): String? {
        val value = payload["client-key"]
        if (value == null || value == JsonValue.Null) return null
        val key = value.stringValue ?: throw TVError.ProtocolViolation("Client key is not a string")
        if (!isUsable(key)) throw TVError.ProtocolViolation("Unusable client key")
        return key
    }

    fun isUsable(key: String): Boolean =
        key.isNotEmpty() && key.length <= MAXIMUM_LENGTH && key.all { it.code in 0x21..0x7E }
}

/**
 * The volume as the TV reports it (docs/protocols/lg.md section 7.1): the `volumeStatus` shape of
 * webOS 5 and later, or the flat shape of webOS 3.5.
 */
internal data class LgVolumeStatus(
    /** 0..100; null when the TV reports none (-1 while the sound goes to an ARC soundbar). */
    val level: Int?,
    val isMuted: Boolean?,
    /** `setVolume` works: false for external speakers that only step. */
    val acceptsLevel: Boolean,
) {
    companion object {
        /** Null when the payload has neither a usable level nor a mute state. */
        fun parse(payload: Map<String, JsonValue>): LgVolumeStatus? {
            val status = payload["volumeStatus"]?.objectValue
            val level: Int?
            val isMuted: Boolean?
            val adjustable: Boolean
            if (status != null) {
                level = parseLevel(status["volume"], status["maxVolume"])
                isMuted = status["muteStatus"]?.boolValue
                adjustable = status["adjustVolume"]?.boolValue ?: true
            } else {
                level = parseLevel(payload["volume"], payload["volumeMax"])
                isMuted = payload["muted"]?.boolValue ?: payload["mute"]?.boolValue
                adjustable = true
            }
            if (level == null && isMuted == null) return null
            return LgVolumeStatus(level = level, isMuted = isMuted, acceptsLevel = level != null && adjustable)
        }

        /** A whole number in 0..100, not above the reported maximum (`-0.0` is not a level). */
        private fun parseLevel(value: JsonValue?, maximum: JsonValue?): Int? {
            val number = value?.doubleValue ?: return null
            if (number.toRawBits() < 0) return null
            val volume = value.intValue?.takeIf { it in 0..100 } ?: return null
            val limit = maximum?.intValue
            if (limit != null && limit > 0 && volume > limit) return null
            return volume
        }
    }
}

/** The TV's power state (docs/protocols/lg.md section 7.4). */
internal data class LgPowerState(val state: String, val processing: String? = null) {
    /** The screen is off while the TV stays on (`turnOffScreen`). */
    val isScreenOff: Boolean
        get() = state == "Screen Off"

    /** Off or shutting down, by aiowebostv's rule. */
    val isTurningOff: Boolean
        get() {
            if (state in OFF_STATES) return true
            val processing = processing?.lowercase(Locale.ROOT) ?: return false
            return OFF_PROCESSING.any { processing.contains(it) }
        }

    companion object {
        private val OFF_STATES = setOf("Power Off", "Suspend", "Active Standby")
        private val OFF_PROCESSING = listOf("power off", "active standby", "suspend")

        fun parse(payload: Map<String, JsonValue>): LgPowerState? {
            val state = payload["state"]?.stringValue ?: return null
            if (LgText.utf8Length(state) > 64) return null
            return LgPowerState(state, payload["processing"]?.stringValue?.let { LgText.prefix(it, 64) })
        }
    }
}

/** The app in front (`getForegroundAppInfo`). */
internal object LgForegroundApp {
    const val LIVE_TV: String = "com.webos.app.livetv"

    /** The app id; null on the home screen (some firmware sends an empty id). */
    fun appId(payload: Map<String, JsonValue>): String? = LgText.identifier(payload["appId"]?.stringValue)
}

/** Service names from `api/getServiceList`. */
internal object LgServices {
    fun names(payload: Map<String, JsonValue>): Set<String> =
        payload["services"]?.arrayValue.orEmpty().take(256).mapNotNull { it["name"]?.stringValue }.toSet()
}

/** MAC addresses from `connectionmanager/getinfo` (docs/protocols/lg.md section 11). */
internal object LgNetworkInfo {
    /** The wired and Wi-Fi addresses, in that order (Wi-Fi Direct cannot wake the TV). */
    fun macAddresses(payload: Map<String, JsonValue>): List<MacAddress> {
        val result = ArrayList<MacAddress>()
        for (key in listOf("wiredInfo", "wifiInfo")) {
            val text = payload[key]?.get("macAddress")?.stringValue ?: continue
            if (LgText.utf8Length(text) > 32) continue
            val mac = MacAddress.parse(text) ?: continue
            if (isUsable(mac) && mac !in result) {
                result.add(mac)
            }
        }
        return result
    }

    /** All zeros, broadcast and multicast addresses cannot wake anything. */
    private fun isUsable(mac: MacAddress): Boolean {
        val bytes = mac.bytes
        return bytes.any { it.toInt() != 0 } && (bytes[0].toInt() and 0x01) == 0
    }
}

/** Text field focus from `registerRemoteKeyboard` updates (docs/protocols/lg.md section 7.5). */
internal object LgKeyboard {
    /** Null when the update says nothing about focus. */
    fun isFocused(payload: Map<String, JsonValue>): Boolean? = payload["currentWidget"]?.get("focus")?.boolValue
}
