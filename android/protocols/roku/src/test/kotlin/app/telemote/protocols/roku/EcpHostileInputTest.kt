// Ported from ios/Packages/Protocols/Tests/RokuECPTests/ECPHostileInputTests.swift.
//
// Hostile ECP answers beyond the random mutations of EcpFuzzTest: every cut of a real answer, values
// of the wrong type in the typed fields, hostile shapes near the 1 MiB limit, and the byte checks on
// answers (the Limited marker, icon signatures). A parser accepts or throws
// TVError.ProtocolViolation, never crashes and finishes in linear time. Seeded, so a failure repeats
// exactly.
package app.telemote.protocols.roku

import app.telemote.core.Bytes
import app.telemote.core.TVError
import app.telemote.core.encodeUtf8
import java.util.Base64
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail

private fun base64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

/** Every parser reads its answer through [EcpXml.parse], so what holds here holds for all of them. */
class EcpTruncationTest {
    /**
     * A cut answer is refused, or read exactly like the whole one when the cut falls in the whitespace
     * after the root: a partial answer is never taken for a smaller complete one.
     */
    @Test
    fun cutAnswersAreNeverTakenForWholeOnes() = runTest {
        val generator = SplitMix64(0x5EED_0006)
        var checked = 0
        for (seed in EcpFuzzTest.seeds()) {
            val whole = try {
                EcpXml.parse(Bytes.of(seed))
            } catch (error: TVError) {
                continue
            }
            checked += 1
            for (cut in cuts(seed.size, generator)) {
                cutFailure(seed.copyOf(cut), whole)?.let { fail(it) }
            }
            yield()
        }
        assertTrue(checked >= 40, "checked $checked")
    }

    /** Every cut of a short answer; of a longer one, the first and last 32 and 128 more at random. */
    private fun cuts(count: Int, generator: SplitMix64): List<Int> {
        if (count <= 192) {
            return (0 until count).toList()
        }
        val random = List(128) { generator.nextInt(32, count - 32) }
        return (0 until 32).toList() + random + ((count - 32) until count).toList()
    }

    private fun cutFailure(prefix: ByteArray, whole: EcpXmlElement): String? = try {
        val element = EcpXml.parse(Bytes.of(prefix))
        if (element == whole) null else "took a cut answer for a whole one: ${base64(prefix)}"
    } catch (error: TVError.ProtocolViolation) {
        null
    } catch (error: Throwable) {
        "threw $error for ${base64(prefix)}"
    }
}

/**
 * Typed fields holding values of the wrong type read as missing (or their default), never as a
 * guess: booleans, volume levels, durations, MAC addresses, power modes and list entries.
 */
class EcpWrongTypeTest {
    @Test
    fun valuesOfTheWrongTypeReadAsMissing() = runTest {
        val checks: List<(List<String>) -> String?> = listOf(
            { deviceInfoFailure(it) },
            { audioDeviceFailure(it) },
            { mediaPlayerFailure(it) },
            { listFailure(it) },
        )
        val generator = SplitMix64(0x5EED_0007)
        repeat(1_000) {
            val values = List(4) { randomValue(generator) }
            checks.firstNotNullOfOrNull { it(values) }?.let { fail(it) }
            yield()
        }
    }

    private companion object {
        /**
         * Pieces of values of the wrong type: signs, digits of other scripts, units, hexadecimal,
         * separators, Unicode spaces, words, markup characters and digit runs past 15 digits.
         */
        val VALUE_PIECES = listOf(
            "0", "1", "7", "42", "100", "101", "-", "+", ".", "e", "x", "ms", "MS", "true", "TRUE", "false", "yes",
            "null", " ", "\t", "\n", " ", "　", "﻿", ":", "ff", "0A", "zz", "٣", "３",
            "𝟙", "9999999999999999", "02:1a:2b:3c:4d:5e", "02-1A-2B-3C-4D-5E", "é", "😀",
            "<", ">", "&", "\"", "'", "PowerOn", "Ready", "enabled", "limited", "play", "Pause",
        )

        fun randomValue(generator: SplitMix64): String {
            val value = StringBuilder()
            repeat(generator.nextInt(0, 5)) { value.append(generator.pick(VALUE_PIECES) ?: "") }
            return value.toString()
        }

        /** [text] as XML character data or attribute value, scalar by scalar. */
        fun escaped(text: String): String {
            val result = StringBuilder()
            for (scalar in text.codePoints().toArray()) {
                when (scalar) {
                    '&'.code -> result.append("&amp;")
                    '<'.code -> result.append("&lt;")
                    '>'.code -> result.append("&gt;")
                    '"'.code -> result.append("&quot;")
                    '\''.code -> result.append("&apos;")
                    else -> result.appendCodePoint(scalar)
                }
            }
            return result.toString()
        }

        fun element(name: String, value: String): String = "<$name>${escaped(value)}</$name>"

        fun deviceInfoFailure(values: List<String>): String? {
            val fields = listOf(
                element("user-device-name", values[0]),
                element("is-tv", values[1]),
                element("wifi-mac", values[2]),
                element("power-mode", values[3]),
                element("supports-tv-power-control", values[0]),
            )
            val body = "<device-info>" + fields.joinToString("") + "</device-info>"
            val info = try {
                EcpParser.deviceInfo(body.encodeUtf8())
            } catch (error: TVError) {
                return "device-info refused $body"
            }
            val name = EcpText.trimmed(values[0])
            val checks = listOf(
                info.displayName == name.ifEmpty { "Roku" },
                info.isTv == (expectedBool(values[1]) ?: false),
                info.wifiMac == expectedMac(values[2]),
                info.isPoweredOn == (EcpText.trimmed(values[3]) == "PowerOn"),
                info.supportsTvPowerControl == expectedBool(values[0]),
            )
            return if (checks.all { it }) null else "device-info read $info from $body"
        }

        fun audioDeviceFailure(values: List<String>): String? {
            val global = element("volume", values[0]) + element("muted", values[1])
            val body = "<audio-device><global>$global</global></audio-device>"
            val audio = try {
                EcpParser.audioDevice(body.encodeUtf8())
            } catch (error: TVError) {
                return "audio-device refused $body"
            }
            if (audio.volume != expectedLevel(values[0]) || audio.muted != expectedBool(values[1])) {
                return "audio-device read $audio from $body"
            }
            return null
        }

        fun mediaPlayerFailure(values: List<String>): String? {
            val attributes = "state=\"${escaped(values[0])}\" error=\"${escaped(values[1])}\""
            val fields = listOf(
                element("position", values[2]),
                element("duration", values[3]),
                element("is_live", values[1]),
                "<plugin id=\"${escaped(values[2])}\"/>",
            )
            val body = "<player $attributes>" + fields.joinToString("") + "</player>"
            val player = try {
                EcpParser.mediaPlayer(body.encodeUtf8())
            } catch (error: TVError) {
                return "media-player refused $body"
            }
            val state = RokuMediaPlayer.State.of(EcpText.trimmed(values[0]).lowercase()) ?: RokuMediaPlayer.State.Unknown
            val checks = listOf(
                player.state == state,
                player.error == (expectedBool(values[1]) ?: false),
                player.positionMs == expectedMilliseconds(values[2]),
                player.durationMs == expectedMilliseconds(values[3]),
                player.isLive == (expectedBool(values[1]) ?: false),
                player.appId == EcpText.nonEmpty(EcpText.trimmed(values[2])),
            )
            return if (checks.all { it }) null else "media-player read $player from $body"
        }

        /** An app and a channel: an entry without an id or number is left out, the rest is read as is. */
        fun listFailure(values: List<String>): String? {
            val app = "<app id=\"${escaped(values[0])}\" type=\"${escaped(values[1])}\">${escaped(values[2])}</app>"
            val channel = element("number", values[0]) + element("name", values[2]) + element("user-hidden", values[3])
            val (apps, channels) = try {
                EcpParser.apps("<apps>$app</apps>".encodeUtf8()) to
                    EcpParser.tvChannels("<tv-channels><channel>$channel</channel></tv-channels>".encodeUtf8())
            } catch (error: TVError) {
                return "a list was refused for $values"
            }
            val id = EcpText.nonEmpty(EcpText.trimmed(values[0]))
            val name = EcpText.trimmed(values[2])
            val type = EcpText.nonEmpty(EcpText.trimmed(values[1]))
            val hidden = expectedBool(values[3]) ?: false
            val expectedApps = if (id == null) emptyList() else listOf(RokuApp(id, name, type))
            val expectedChannels =
                if (id == null) emptyList() else listOf(RokuTVChannel(id, EcpText.nonEmpty(name), hidden))
            if (apps != expectedApps || channels != expectedChannels) {
                return "lists read $apps and $channels for $values"
            }
            return null
        }

        /** `true` or `false` in any case, around whitespace; null for anything else. */
        fun expectedBool(value: String): Boolean? = when (EcpText.trimmed(value).lowercase()) {
            "true" -> true
            "false" -> false
            else -> null
        }

        fun isAsciiDigit(scalar: Int): Boolean = scalar in 0x30..0x39

        fun scalars(text: String): IntArray = text.codePoints().toArray()

        /** A level from 0 to 100, written as an optional minus sign and 1 to 15 ASCII digits. */
        fun expectedLevel(value: String): Int? {
            val scalars = scalars(EcpText.trimmed(value))
            val isNegative = scalars.firstOrNull() == '-'.code
            val digits = if (isNegative) scalars.drop(1) else scalars.toList()
            if (digits.size !in 1..15 || !digits.all(::isAsciiDigit)) {
                return null
            }
            val magnitude = digits.fold(0L) { total, digit -> total * 10 + (digit - 0x30) }
            val level = if (isNegative) -magnitude else magnitude
            return if (level in 0L..100L) level.toInt() else null
        }

        /** 1 to 15 ASCII digits, then optionally whitespace and `ms` in any case. */
        fun expectedMilliseconds(value: String): Long? {
            val scalars = scalars(EcpText.trimmed(value))
            val digits = scalars.takeWhile(::isAsciiDigit)
            val rest = scalars.drop(digits.size)
            val unit = EcpText.trimmed(String(rest.toIntArray(), 0, rest.size))
            if (digits.size !in 1..15 || (unit.isNotEmpty() && unit.lowercase() != "ms")) {
                return null
            }
            return digits.fold(0L) { total, digit -> total * 10 + (digit - 0x30) }
        }

        /** Six two-digit hexadecimal groups with one kind of separator, lowercased with colons. */
        fun expectedMac(value: String): String? {
            val scalars = scalars(EcpText.trimmed(value))
            if (scalars.size != 17 || (scalars[2] != ':'.code && scalars[2] != '-'.code)) {
                return null
            }
            for ((offset, scalar) in scalars.withIndex()) {
                val isRight = if (offset % 3 == 2) scalar == scalars[2] else EcpText.isAsciiHexDigit(scalar)
                if (!isRight) {
                    return null
                }
            }
            val normalized = scalars.map { if (it == '-'.code) ':'.code else it }.toIntArray()
            return String(normalized, 0, normalized.size).lowercase()
        }
    }
}

/** Hostile shapes near the 1 MiB limit, and the byte checks the adapter makes on answers. */
class EcpLargeAnswerTest {
    /** A hostile answer and the check its reading must pass. */
    private class LargeShape(val name: String, val body: String, val isRight: (Bytes) -> Boolean)

    /**
     * Each shape is read or refused in linear time. A quadratic step would take hours at this size,
     * so the generous time budget only catches real hangs.
     */
    @Test
    fun largeHostileAnswersAreReadOrRefusedQuickly() {
        for (shape in acceptedShapes() + refusedShapes()) {
            val body = shape.body.encodeUtf8()
            var isRight = false
            val elapsed = measureTime { isRight = shape.isRight(body) }
            assertTrue(isRight, shape.name)
            assertTrue(elapsed < 20.seconds, "${shape.name} took $elapsed")
        }
    }

    private fun acceptedShapes(): List<LargeShape> {
        val apps = (0 until 12_000).joinToString("") { "<app id=\"$it\" type=\"appl\">Channel $it</app>" }
        val siblings = "<x/>".repeat(150_000)
        val ampersands = "&amp;".repeat(120_000)
        val comments = "<!--c-->".repeat(75_000)
        val deep = "<a>".repeat(64) + "x".repeat(600_000)
        val padding = " ".repeat(EcpXml.MAXIMUM_BYTES - 7)
        return listOf(
            LargeShape("12,000 apps", "<apps>$apps</apps>") { parsedOrNull { EcpParser.apps(it) }?.size == 12_000 },
            LargeShape("150,000 siblings", "<device-info>$siblings$NAME_ELEMENT</device-info>") {
                parsedOrNull { EcpParser.deviceInfo(it) }?.displayName == "Den"
            },
            LargeShape("120,000 entities", deviceName(ampersands)) {
                parsedOrNull { EcpParser.deviceInfo(it) }?.displayName == "&".repeat(120_000)
            },
            LargeShape("30,000 attributes", "<device-info $MANY_ATTRIBUTES/>") {
                parsedOrNull { EcpXml.parse(it) }?.attributes?.size == 30_000
            },
            LargeShape("75,000 comments", "<device-info>$comments$NAME_ELEMENT</device-info>") {
                parsedOrNull { EcpParser.deviceInfo(it) }?.displayName == "Den"
            },
            LargeShape("deepest nesting", deep + "</a>".repeat(64)) { parsedOrNull { EcpXml.parse(it) } != null },
            LargeShape("exactly 1 MiB", "<apps/>$padding") {
                it.size == EcpXml.MAXIMUM_BYTES && parsedOrNull { EcpParser.apps(it) }?.isEmpty() == true
            },
        )
    }

    private fun refusedShapes(): List<LargeShape> {
        val run = 600_000
        val shapes = listOf(
            "a repeated attribute" to "<device-info $MANY_ATTRIBUTES a0=\"w\"/>",
            "an unclosed comment" to "<device-info><!--" + "-".repeat(run),
            "an unclosed CDATA section" to "<device-info><![CDATA[" + "]".repeat(run),
            "an unclosed declaration" to "<?xml" + "?".repeat(run),
            "an unclosed attribute value" to "<device-info a=\"" + "x".repeat(run),
            "only tag openers" to "<".repeat(run),
            "bare ampersands" to deviceName("&".repeat(run)),
            "one level too deep" to "<a>".repeat(65) + "x".repeat(run),
            "one byte over 1 MiB" to "<apps/>" + " ".repeat(EcpXml.MAXIMUM_BYTES - 6),
        )
        return shapes.map { (name, body) -> LargeShape(name, body) { isRefused(it) } }
    }

    /**
     * The Limited marker is found in any ASCII case and only there, and icons are recognized by their
     * signature alone, whatever surrounds them.
     */
    @Test
    fun refusalMarkerAndIconSignaturesFollowTheirRules() = runTest {
        val generator = SplitMix64(0x5EED_0008)
        repeat(2_000) {
            val body = randomAnswerBytes(generator)
            val status = generator.pick(STATUSES) ?: 200
            val outcome = EcpOutcome.classify(status, Bytes.of(body))
            if (outcome != expectedOutcome(status, body)) {
                fail("$status ${base64(body)} classified as $outcome")
            }
            if (EcpImage.isImage(Bytes.of(body)) != hasImageSignature(body)) {
                fail("icon check wrong for ${base64(body)}")
            }
            yield()
        }
    }

    private companion object {
        const val NAME_ELEMENT = "<user-device-name>Den</user-device-name>"

        val MANY_ATTRIBUTES: String = (0 until 30_000).joinToString(" ") { "a$it=\"v\"" }

        val STATUSES = listOf(200, 202, 204, 299, 300, 400, 401, 403, 403, 403, 404, 405, 500, 503, 0, -1)

        /**
         * Pieces of refusal bodies and icon headers: the marker in mixed case, near misses, lookalikes
         * outside ASCII, and image signatures whole and cut short.
         */
        val ANSWER_PIECES: List<ByteArray> = listOf(
            "limited mode", "LIMITED MODE", "LiMiTeD mOdE", "limited  mode", "limitedmode", "limited mod",
            "LİMİTED MODE", "ｌｉｍｉｔ mode", "ECP command not allowed in ",
        ).map { it.toByteArray(Charsets.UTF_8) } + listOf(
            EcpFuzzTest.bytesOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
            EcpFuzzTest.bytesOf(0x89, 0x50, 0x4E, 0x47),
            EcpFuzzTest.bytesOf(0xFF, 0xD8, 0xFF),
            EcpFuzzTest.bytesOf(0xFF, 0xD8),
            "GIF89a".toByteArray(Charsets.US_ASCII),
            "GIF".toByteArray(Charsets.US_ASCII),
            "RIFF".toByteArray(Charsets.US_ASCII),
            "WEBP".toByteArray(Charsets.US_ASCII),
            EcpFuzzTest.bytesOf(0x00),
            EcpFuzzTest.bytesOf(0xFF),
        )

        fun deviceName(raw: String): String = "<device-info><user-device-name>$raw</user-device-name></device-info>"

        /** The parsed value, or null when the parser refused the body. */
        fun <T> parsedOrNull(parse: () -> T): T? = try {
            parse()
        } catch (error: TVError) {
            null
        }

        fun isRefused(body: Bytes): Boolean = try {
            EcpXml.parse(body)
            false
        } catch (error: TVError) {
            error.isProtocolViolation
        }

        fun randomAnswerBytes(generator: SplitMix64): ByteArray {
            val bytes = ArrayList<Byte>()
            repeat(generator.nextInt(0, 13)) {
                if (generator.nextBoolean()) {
                    bytes.addAll((generator.pick(ANSWER_PIECES) ?: ByteArray(0)).asList())
                } else {
                    repeat(generator.nextInt(1, 9)) { bytes.add(generator.nextInt(256).toByte()) }
                }
            }
            return bytes.toByteArray()
        }

        fun expectedOutcome(status: Int, body: ByteArray): EcpOutcome = when (status) {
            in 200..299 -> EcpOutcome.Ok
            401 -> EcpOutcome.ControlDisabled
            403 -> {
                val lowered = body.map { if (it in 0x41..0x5A) (it + 0x20).toByte() else it }
                val marker = "limited mode".toByteArray(Charsets.US_ASCII).asList()
                val found = (0..lowered.size - marker.size).any { lowered.subList(it, it + marker.size) == marker }
                if (found) EcpOutcome.LimitedMode else EcpOutcome.Forbidden
            }
            404 -> EcpOutcome.NotFound
            400 -> EcpOutcome.BadRequest
            else -> EcpOutcome.OtherError
        }

        fun hasImageSignature(bytes: ByteArray): Boolean {
            val signatures = listOf(
                EcpFuzzTest.bytesOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
                EcpFuzzTest.bytesOf(0xFF, 0xD8, 0xFF),
                "GIF8".toByteArray(Charsets.US_ASCII),
            )
            fun startsWith(prefix: ByteArray, at: Int = 0) =
                bytes.size >= at + prefix.size && prefix.indices.all { bytes[at + it] == prefix[it] }
            if (signatures.any { startsWith(it) }) {
                return true
            }
            return startsWith("RIFF".toByteArray(Charsets.US_ASCII)) && bytes.size >= 12 &&
                startsWith("WEBP".toByteArray(Charsets.US_ASCII), 8)
        }
    }
}
