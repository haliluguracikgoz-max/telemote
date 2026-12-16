// Ported from ios/Packages/Protocols/Sources/RokuECP/ECPRequest.swift.
package app.telemote.protocols.roku

import app.telemote.core.Bytes
import app.telemote.core.Command
import app.telemote.core.KeyAction
import app.telemote.core.TVError
import app.telemote.transport.HttpRequest
import java.io.ByteArrayOutputStream
import java.text.Normalizer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** One launch parameter (`contentId`, `mediaType`, `ch`...). */
internal data class EcpParameter(val name: String, val value: String)

/**
 * ECP request targets (path and query), percent-encoded exactly as the fixtures' `encoding` cases
 * expect (docs/protocols/roku.md sections 5.10, 5.11 and 6).
 */
internal object EcpTarget {
    const val DEVICE_INFO = "/query/device-info"
    const val APPS = "/query/apps"
    const val ACTIVE_APP = "/query/active-app"
    const val MEDIA_PLAYER = "/query/media-player"
    const val TV_CHANNELS = "/query/tv-channels"
    const val AUDIO_DEVICE = "/query/audio-device"

    private const val MAXIMUM_LAUNCH_PARAMETERS = 16
    private const val HEX_DIGITS = "0123456789ABCDEF"
    private const val REPLACEMENT_CHARACTER = 0xFFFD

    /** `/keypress/Home` for a tap, `/keydown/Right` and `/keyup/Right` for a hold. */
    fun key(name: String, action: KeyAction): String = "/${command(action)}/${percentEncoded(name)}"

    fun command(action: KeyAction): String = when (action) {
        KeyAction.Tap -> "keypress"
        KeyAction.Down -> "keydown"
        KeyAction.Up -> "keyup"
    }

    /**
     * One `/keypress/Lit_<character>` per Unicode scalar of the NFC form of [text], in order;
     * control characters (C0, DEL, C1) are dropped: "é€" -> `Lit_%C3%A9`, `Lit_%E2%82%AC`.
     */
    fun literals(text: String): List<String> {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFC)
        val targets = ArrayList<String>()
        forEachScalar(normalized) { scalar ->
            if (!isControl(scalar)) {
                targets.add("/keypress/Lit_" + percentEncoded(scalar))
            }
        }
        return targets
    }

    /** `/launch/<appId>`, with `?name=value&...` when there are parameters. */
    fun launch(appId: String, parameters: List<EcpParameter> = emptyList()): String {
        val path = "/launch/" + percentEncoded(appId)
        if (parameters.isEmpty()) {
            return path
        }
        return path + "?" + parameters.joinToString("&") { percentEncoded(it.name) + "=" + percentEncoded(it.value) }
    }

    fun icon(appId: String): String = "/query/icon/" + percentEncoded(appId)

    /**
     * The launch parameters for [Command.LaunchApp]'s deep link: query-style pairs
     * (`contentId=abc&mediaType=episode`; values may be percent-encoded, a leading `?` is ignored)
     * or, without any `=`, a bare content id. Null when the link is too long, has an empty name or
     * more than 16 parameters.
     */
    fun launchParameters(deepLink: String?): List<EcpParameter>? {
        if (deepLink == null) {
            return emptyList()
        }
        if (deepLink.length > Command.Limits.MAXIMUM_IDENTIFIER_LENGTH) {
            return null
        }
        val link = deepLink.removePrefix("?")
        if (link.isEmpty()) {
            return emptyList()
        }
        if ('=' !in link) {
            return listOf(EcpParameter("contentId", link))
        }
        val parameters = ArrayList<EcpParameter>()
        for (pair in link.split('&')) {
            if (pair.isEmpty()) continue
            val parts = pair.split('=', limit = 2)
            val name = decoded(parts[0])
            if (name.isEmpty()) {
                return null
            }
            parameters.add(EcpParameter(name, if (parts.size > 1) decoded(parts[1]) else ""))
        }
        return parameters.takeIf { it.size in 1..MAXIMUM_LAUNCH_PARAMETERS }
    }

    /**
     * Percent-encodes every UTF-8 byte except ASCII letters, digits and `- . _ ~`, with uppercase
     * hexadecimal digits (a space is `%20`, never `+`).
     */
    fun percentEncoded(value: String): String {
        val out = StringBuilder(value.length)
        forEachScalar(value) { appendEncoded(out, it) }
        return out.toString()
    }

    /**
     * One scalar, percent-encoded. A lone surrogate (only a Kotlin string can hold one) is sent as
     * U+FFFD, as the reference client does.
     */
    fun percentEncoded(scalar: Int): String {
        val out = StringBuilder(12)
        appendEncoded(out, scalar)
        return out.toString()
    }

    private fun appendEncoded(out: StringBuilder, scalar: Int) {
        if (isUnreserved(scalar)) {
            out.append(scalar.toChar())
            return
        }
        val value = if (scalar in 0xD800..0xDFFF) REPLACEMENT_CHARACTER else scalar
        for (byte in StringBuilder().appendCodePoint(value).toString().toByteArray(Charsets.UTF_8)) {
            val bits = byte.toInt() and 0xFF
            out.append('%').append(HEX_DIGITS[bits shr 4]).append(HEX_DIGITS[bits and 0x0F])
        }
    }

    private inline fun forEachScalar(text: String, action: (Int) -> Unit) {
        var offset = 0
        while (offset < text.length) {
            val scalar = text.codePointAt(offset)
            offset += Character.charCount(scalar)
            action(scalar)
        }
    }

    private fun isUnreserved(scalar: Int): Boolean = when (scalar) {
        in 0x30..0x39, in 0x41..0x5A, in 0x61..0x7A, 0x2D, 0x2E, 0x5F, 0x7E -> true
        else -> false
    }

    /** C0 controls, DEL and C1 controls: nothing an on-screen keyboard can type. */
    private fun isControl(scalar: Int): Boolean = scalar <= 0x1F || scalar in 0x7F..0x9F

    /**
     * [component] with its percent escapes decoded; unchanged when an escape is invalid or the
     * bytes are not UTF-8 (as Swift's `removingPercentEncoding ?? text`). `+` stays `+`.
     */
    private fun decoded(component: String): String {
        if ('%' !in component) {
            return component
        }
        val input = component.toByteArray(Charsets.UTF_8)
        val output = ByteArrayOutputStream(input.size)
        var index = 0
        while (index < input.size) {
            val byte = input[index].toInt() and 0xFF
            if (byte != '%'.code) {
                output.write(byte)
                index += 1
                continue
            }
            if (index + 2 >= input.size) {
                return component
            }
            val high = hexValue(input[index + 1])
            val low = hexValue(input[index + 2])
            if (high == null || low == null) {
                return component
            }
            output.write(high * 16 + low)
            index += 3
        }
        return EcpXml.decodeUtf8Strictly(output.toByteArray()) ?: component
    }

    private fun hexValue(byte: Byte): Int? = when (val code = byte.toInt()) {
        in '0'.code..'9'.code -> code - '0'.code
        in 'A'.code..'F'.code -> code - 'A'.code + 10
        in 'a'.code..'f'.code -> code - 'a'.code + 10
        else -> null
    }
}

/** The timeout and answer size limit of one request. */
internal data class EcpBudget(val timeout: Duration, val limit: Int)

/** Request timeouts and answer size limits (docs/protocols/roku.md section 3). */
internal object EcpTiming {
    val COMMAND: Duration = 2.seconds
    val QUERY: Duration = 3.seconds
    val ICON: Duration = 5.seconds

    /** Command answers are empty; the Limited refusal is 40 bytes. */
    const val COMMAND_RESPONSE_LIMIT: Int = 65_536
    const val ICON_RESPONSE_LIMIT: Int = 2_097_152

    /** Commands, icons, other queries. */
    fun budget(method: HttpRequest.Method, target: String): EcpBudget = when {
        method == HttpRequest.Method.Post -> EcpBudget(COMMAND, COMMAND_RESPONSE_LIMIT)
        target.startsWith("/query/icon/") -> EcpBudget(ICON, ICON_RESPONSE_LIMIT)
        else -> EcpBudget(QUERY, EcpXml.MAXIMUM_BYTES)
    }
}

/**
 * How the adapter classifies an ECP answer: the contract of docs/protocols/roku.md section 9.1 and
 * of the fixtures' `expect.outcome`. The first matching rule wins.
 */
internal enum class EcpOutcome(val rawValue: String) {
    Ok("ok"),
    LimitedMode("limitedMode"),
    ControlDisabled("controlDisabled"),
    Forbidden("forbidden"),
    NotFound("notFound"),
    BadRequest("badRequest"),
    OtherError("otherError"),

    /** No HTTP answer at all; the transport reports it, [classify] never returns it. */
    Unreachable("unreachable"),
    ;

    /**
     * The error the adapter throws for this outcome; null for [Ok]. Disabled and a bare 403 need the
     * same fix as Limited (set "Control by mobile apps" to Enabled, then check the network), so they
     * share [TVError.LimitedMode] and its guide; [RokuEcpController.controlMode] tells them apart.
     */
    val error: TVError?
        get() = when (this) {
            Ok -> null
            LimitedMode, ControlDisabled, Forbidden -> TVError.LimitedMode
            NotFound -> TVError.Unsupported
            BadRequest -> TVError.ProtocolViolation("ECP request refused as malformed")
            OtherError -> TVError.ProtocolViolation("Unexpected ECP status")
            Unreachable -> TVError.Unreachable
        }

    companion object {
        private val LIMITED_MODE_MARKER = "limited mode".toByteArray(Charsets.US_ASCII)

        fun classify(status: Int, body: Bytes): EcpOutcome = when (status) {
            in 200..299 -> Ok
            403 -> if (containsLimitedModeMarker(body)) LimitedMode else Forbidden
            401 -> ControlDisabled
            404 -> NotFound
            400 -> BadRequest
            else -> OtherError
        }

        /** The body contains `limited mode` in any ASCII case. */
        private fun containsLimitedModeMarker(body: Bytes): Boolean {
            val marker = LIMITED_MODE_MARKER
            for (start in 0..(body.size - marker.size)) {
                var matches = true
                for (offset in marker.indices) {
                    val byte = body.unsigned(start + offset)
                    val lowercased = if (byte in 0x41..0x5A) byte + 0x20 else byte
                    if (lowercased != marker[offset].toInt()) {
                        matches = false
                        break
                    }
                }
                if (matches) {
                    return true
                }
            }
            return false
        }
    }
}

/** Image signatures for app icons: decode by content, not by `Content-Type`. */
internal object EcpImage {
    private val PNG = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val JPEG = intArrayOf(0xFF, 0xD8, 0xFF)
    private val GIF = intArrayOf(0x47, 0x49, 0x46, 0x38)
    private val RIFF = intArrayOf(0x52, 0x49, 0x46, 0x46)
    private val WEBP = intArrayOf(0x57, 0x45, 0x42, 0x50)

    fun isImage(data: Bytes): Boolean {
        val isWebP = matches(data, RIFF, 0) && data.size >= 12 && matches(data, WEBP, 8)
        return matches(data, PNG, 0) || matches(data, JPEG, 0) || matches(data, GIF, 0) || isWebP
    }

    private fun matches(data: Bytes, signature: IntArray, at: Int): Boolean {
        if (data.size < at + signature.size) {
            return false
        }
        return signature.indices.all { data.unsigned(at + it) == signature[it] }
    }
}
