package app.telemote.protocols.samsung

import app.telemote.core.TVError
import app.telemote.protocols.support.JsonLimits
import app.telemote.protocols.support.JsonValue
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Base64
import kotlin.math.floor

/** An app as listed by `ed.installedApp.get`. */
internal data class SamsungApp(val id: String, val name: String, val launchType: SamsungLaunchType)

/**
 * A message from the TV (docs/protocols/samsung.md §4.5), decoded by the "Decoder rules" in
 * `shared/protocol-fixtures/samsung/README.md`. Whether an event matters depends on the context
 * (handshake or session); [SamsungHandshake] and the controller apply it.
 */
internal sealed interface SamsungEvent {
    /** `ms.channel.connect`, with the normalised token when the TV sent a usable one. */
    data class Connected(val token: String?) : SamsungEvent {
        override fun toString(): String = "Connected(token=${if (token == null) "null" else "<redacted>"})"
    }

    /** `ms.channel.unauthorized`: denied now or earlier, or the port refuses this client. */
    data object Unauthorized : SamsungEvent

    /** `ms.channel.timeOut`: the prompt timed out, or the TV refused without a prompt. */
    data object PairingTimedOut : SamsungEvent

    /** `ms.error`, with `data.message` when it is a string. */
    data class Error(val message: String?) : SamsungEvent

    data class InstalledApps(val apps: List<SamsungApp>) : SamsungEvent

    /** `ed.installedApp.get` whose `data.data` is not an array. */
    data object InvalidInstalledApps : SamsungEvent

    /** `ed.apps.launch`: true only for `200` or `"200"`. */
    data class LaunchResult(val succeeded: Boolean) : SamsungEvent

    data object TextInputStarted : SamsungEvent

    data object TextInputEnded : SamsungEvent

    /** `ms.remote.imeUpdate`: the focused field's current text (never logged). */
    data class TextInputUpdated(val text: String) : SamsungEvent {
        override fun toString(): String = "TextInputUpdated(<${text.length} chars>)"
    }

    data object TouchEnabled : SamsungEvent

    data object TouchDisabled : SamsungEvent

    /** `ed.edenTV.update`: the installed apps changed. */
    data object AppsChanged : SamsungEvent

    /** Anything else, including `ms.remote.imeUpdate` with data that is not base64 UTF-8. */
    data object Ignored : SamsungEvent

    companion object {
        /** Larger messages are rejected (the transport closes with 1009). */
        const val MAXIMUM_MESSAGE_BYTES: Int = 1_048_576
        const val MAXIMUM_TOKEN_LENGTH: Int = 256
        const val MAXIMUM_APP_ID_LENGTH: Int = 128
        const val MAXIMUM_APP_NAME_LENGTH: Int = 256

        /** The error for a message over [MAXIMUM_MESSAGE_BYTES] (the fixtures' `reject-oversized`). */
        val MESSAGE_TOO_LARGE: TVError = TVError.ProtocolViolation("Message too large")

        /** Reply keys for pending replies: the event name the TV answers with. */
        const val INSTALLED_APPS_EVENT: String = "ed.installedApp.get"
        const val LAUNCH_EVENT: String = "ed.apps.launch"

        private const val MAXIMUM_SAFE_INTEGER = 9_007_199_254_740_991.0
        private val LIMITS = JsonLimits(maximumBytes = MAXIMUM_MESSAGE_BYTES, maximumDepth = 32)

        private val SIMPLE_EVENTS: Map<String, SamsungEvent> = mapOf(
            "ms.remote.imeStart" to TextInputStarted,
            "ms.remote.imeEnd" to TextInputEnded,
            "ms.remote.touchEnable" to TouchEnabled,
            "ms.remote.touchDisable" to TouchDisabled,
            "ed.edenTV.update" to AppsChanged,
        )

        /**
         * Decodes one text frame. Throws [MESSAGE_TOO_LARGE] for a message over
         * [MAXIMUM_MESSAGE_BYTES] UTF-8 bytes, and another [TVError.ProtocolViolation] for text that
         * is not a JSON object or an object without a string `event`.
         */
        fun decode(text: String): SamsungEvent {
            // UTF-8 needs at least one byte per UTF-16 unit: a longer text is refused unencoded.
            if (text.length > MAXIMUM_MESSAGE_BYTES || SamsungText.utf8Length(text) > MAXIMUM_MESSAGE_BYTES) {
                throw MESSAGE_TOO_LARGE
            }
            val message = JsonValue.parse(SamsungText.utf8(text), LIMITS)
            val members = message.objectValue ?: throw TVError.ProtocolViolation("Not an event")
            val event = members["event"]?.stringValue ?: throw TVError.ProtocolViolation("Not an event")
            val data = members["data"]
            return when (event) {
                "ms.channel.connect" -> Connected(connectToken(data))
                "ms.channel.unauthorized" -> Unauthorized
                "ms.channel.timeOut" -> PairingTimedOut
                "ms.error" -> Error(data?.get("message")?.stringValue)
                INSTALLED_APPS_EVENT -> decodeInstalledApps(data)
                LAUNCH_EVENT -> LaunchResult(data == JsonValue.Num(200) || data == JsonValue.Str("200"))
                "ms.remote.imeUpdate" -> decodeBase64Utf8(data?.stringValue)?.let(::TextInputUpdated) ?: Ignored
                else -> SIMPLE_EVENTS[event] ?: Ignored
            }
        }

        /**
         * `data.token` when present and not null; else `attributes.token` of our own entry in
         * `data.clients` (the one whose `id` equals `data.id`); else null. A reconnect with a valid
         * token may carry no `data.token` (docs §4.2).
         */
        fun connectToken(data: JsonValue?): String? {
            val members = data?.objectValue ?: return null
            val token = members["token"]
            if (token != null && token != JsonValue.Null) return normalizedToken(token)
            val clients = members["clients"]?.arrayValue ?: return null
            val ownId = members["id"] ?: return null
            for (client in clients) {
                val entry = client.objectValue ?: continue
                if (entry["id"] != ownId) continue
                val attributes = entry["attributes"]?.objectValue ?: return null
                return normalizedToken(attributes["token"])
            }
            return null
        }

        /**
         * A token is 1 to 256 printable ASCII characters, or a safe non-negative integer kept as its
         * decimal string. Anything else counts as no token.
         */
        fun normalizedToken(value: JsonValue?): String? = when (value) {
            is JsonValue.Str -> value.value.takeIf { text ->
                text.length in 1..MAXIMUM_TOKEN_LENGTH && text.all { it.code in 0x21..0x7E }
            }
            is JsonValue.Num -> {
                val number = value.value
                if (number >= 0 && number <= MAXIMUM_SAFE_INTEGER && number == floor(number)) {
                    number.toLong().toString()
                } else {
                    null
                }
            }
            else -> null
        }

        /**
         * Keeps entries whose `appId` has 1 to 128 and whose `name` has 1 to 256 UTF-16 code units.
         * The name is shown, so it is cleaned like the TV's own name ([SamsungText.displayText]) and
         * an entry whose name is left empty is skipped. `app_type` 4 (a number or a digit string)
         * launches with `NATIVE_LAUNCH`, anything else with `DEEP_LINK`.
         */
        fun decodeInstalledApps(data: JsonValue?): SamsungEvent {
            val entries = data?.get("data")?.arrayValue ?: return InvalidInstalledApps
            val apps = ArrayList<SamsungApp>()
            for (entry in entries) {
                val fields = entry.objectValue ?: continue
                val id = fields["appId"]?.stringValue ?: continue
                if (id.length !in 1..MAXIMUM_APP_ID_LENGTH) continue
                val raw = fields["name"]?.stringValue ?: continue
                if (raw.length !in 1..MAXIMUM_APP_NAME_LENGTH) continue
                val name = SamsungText.displayText(raw, MAXIMUM_APP_NAME_LENGTH) ?: continue
                val native = appType(fields["app_type"]) == 4.0
                apps.add(SamsungApp(id, name, if (native) SamsungLaunchType.NativeLaunch else SamsungLaunchType.DeepLink))
            }
            return InstalledApps(apps)
        }

        private fun appType(value: JsonValue?): Double? = when (value) {
            is JsonValue.Num -> value.value
            is JsonValue.Str -> value.value.takeIf { text -> text.isNotEmpty() && text.all { it in '0'..'9' } }
                ?.toDouble()
            else -> null
        }

        /** Strict, canonical base64 (standard alphabet, padded) holding valid UTF-8; null for anything else. */
        fun decodeBase64Utf8(text: String?): String? {
            if (text == null) return null
            // Every valid character is ASCII, so a text with any other character fails below; the
            // UTF-16 length then equals the UTF-8 length.
            if (text.length % 4 != 0) return null
            if (text.isEmpty()) return ""
            var padding = 0
            for ((index, char) in text.withIndex()) {
                if (char == '=') {
                    if (index < text.length - 2) return null
                    padding += 1
                } else if (padding > 0 || !isBase64Character(char)) {
                    return null
                }
            }
            val bytes = try {
                Base64.getDecoder().decode(text)
            } catch (_: IllegalArgumentException) {
                return null
            }
            // A strict UTF-8 check that keeps a leading U+FEFF. Re-encoding must give the same text,
            // so set unused bits in the last group (non-canonical base64) are refused.
            val decoded = strictUtf8(bytes) ?: return null
            return decoded.takeIf { Base64.getEncoder().encodeToString(bytes) == text }
        }

        private fun strictUtf8(bytes: ByteArray): String? {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return try {
                decoder.decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: CharacterCodingException) {
                null
            }
        }

        private fun isBase64Character(char: Char): Boolean =
            char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char == '+' || char == '/'
    }
}
