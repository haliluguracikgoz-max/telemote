// Ported from ios/Packages/Protocols/Tests/RokuECPTests/ECPFuzzTests.swift.
package app.telemote.protocols.roku

import app.telemote.core.Bytes
import app.telemote.core.TVError
import java.net.URI
import java.net.URISyntaxException
import java.text.Normalizer
import java.util.Base64
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail

/**
 * Hostile input never crashes a parser or an encoder: parsers accept it or throw
 * [TVError.ProtocolViolation], encoders always build a valid request target. The generator is
 * seeded, so a failure repeats exactly; the failing input is reported in base64.
 */
class EcpFuzzTest {
    @Test
    fun mutatedAnswersNeverCrashTheParsers() = runTest {
        val seeds = seeds()
        assertTrue(seeds.size >= 20)
        val generator = SplitMix64(0x5EED_0001)
        repeat(1_500) {
            val seed = generator.pick(seeds) ?: ByteArray(0)
            unexpectedFailure(mutate(seed, generator))?.let { fail(it) }
            yield()
        }
    }

    @Test
    fun randomBytesNeverCrashTheParsers() = runTest {
        val generator = SplitMix64(0x5EED_0002)
        repeat(1_000) {
            val body = ByteArray(generator.nextInt(0, 257)) { generator.nextInt(256).toByte() }
            unexpectedFailure(body)?.let { fail(it) }
            yield()
        }
    }

    @Test
    fun tokenSoupNeverCrashesTheParsers() = runTest {
        val generator = SplitMix64(0x5EED_0003)
        repeat(1_500) {
            val bytes = ArrayList<Byte>()
            repeat(generator.nextInt(1, 49)) {
                bytes.addAll((generator.pick(TOKENS) ?: ByteArray(0)).asList())
            }
            unexpectedFailure(bytes.toByteArray())?.let { fail(it) }
            yield()
        }
    }

    @Test
    fun anyTextBecomesOneValidLiteralPerCharacter() = runTest {
        val generator = SplitMix64(0x5EED_0004)
        repeat(1_000) {
            literalFailure(randomText(generator))?.let { fail(it) }
            yield()
        }
    }

    @Test
    fun anyDeepLinkGivesAValidLaunchTargetOrNone() = runTest {
        val generator = SplitMix64(0x5EED_0005)
        repeat(1_000) {
            val deepLink = StringBuilder()
            repeat(generator.nextInt(0, 25)) {
                deepLink.append(generator.pick(DEEP_LINK_PIECES) ?: "")
            }
            val appId = randomText(generator)
            deepLinkFailure(deepLink.toString(), appId.ifEmpty { "12" })?.let { fail(it) }
            yield()
        }
    }

    internal companion object {
        private val MARKUP = listOf(
            "<", ">", "</", "/>", "<?", "?>", "<!--", "-->", "<![CDATA[", "]]>", "<!DOCTYPE a>", "&", "&amp;", "&#",
            "&#x", "&#x110000;", "&#55296;", ";", "=", "\"", "'", " ", "\t", "\n", "\r", "\u0000", "\u000B",
            "﻿", "￿", "é", "😀", "<a>", "</a>", "<app id=\"1\">", "</app>", "<device-info>",
            "</device-info>", "<a b='c'>", "<is-tv>true</is-tv>",
        )

        /** A lone lead byte, a bad continuation, an encoded surrogate, a code point past U+10FFFF, 0xFF. */
        private val BROKEN_UTF8 = listOf(
            bytesOf(0xC3),
            bytesOf(0xC3, 0x28),
            bytesOf(0xED, 0xA0, 0x80),
            bytesOf(0xF4, 0x90, 0x80, 0x80),
            bytesOf(0xFF),
        )

        /** Pieces of XML and broken UTF-8 that parsers must survive anywhere. */
        val TOKENS: List<ByteArray> = MARKUP.map { it.toByteArray(Charsets.UTF_8) } + BROKEN_UTF8

        private val DEEP_LINK_PIECES = listOf(
            "contentId", "mediaType", "ch", "=", "=", "&", "&", "?", "%", "%2", "%41", "%E2%82%AC", "%ZZ", "%00", "a",
            "1", " ", "é", "#", "/", "+", ";", "😀", "\u0000", "‮",
        )

        /** The origin the URL checks put in front of a target. */
        private const val ORIGIN = "http://192.168.1.134:8060"

        fun bytesOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

        /** Bodies the reference accepts: mutations of real answers reach deep into the parsers. */
        fun seeds(): List<ByteArray> {
            val manifest = RokuFixtures.manifest
            val bodies = ArrayList<ByteArray>()
            for (fixture in manifest.http) {
                if (fixture.parser != null) bodies.add(fixture.responseBody().toByteArray())
            }
            for (fixture in manifest.parsing) {
                if (fixture.result == "accept" && fixture.generate == null) bodies.add(fixture.bodyData().toByteArray())
            }
            return bodies
        }

        /** Runs every parser on [body]; describes the first failure that is not a protocol violation. */
        fun unexpectedFailure(body: ByteArray): String? {
            for (parser in ParsedValues.PARSER_NAMES) {
                try {
                    ParsedValues.parse(parser, Bytes.of(body))
                } catch (error: TVError.ProtocolViolation) {
                    continue
                } catch (error: Throwable) {
                    return "$parser threw $error for ${Base64.getEncoder().encodeToString(body)}"
                }
            }
            return null
        }

        /** One to four random edits: overwrite, insert or delete bytes, insert a token, repeat a slice. */
        fun mutate(body: ByteArray, generator: SplitMix64): ByteArray {
            val bytes = body.toMutableList()
            repeat(generator.nextInt(1, 5)) {
                val position = generator.nextInt(0, bytes.size + 1)
                val choice = generator.nextInt(5)
                when {
                    choice == 0 && position < bytes.size -> bytes[position] = generator.nextInt(256).toByte()
                    choice == 1 -> bytes.addAll(position, (generator.pick(TOKENS) ?: ByteArray(0)).asList())
                    choice == 2 -> {
                        val end = minOf(bytes.size, position + generator.nextInt(1, 17))
                        bytes.subList(position, end).clear()
                    }
                    choice == 3 -> {
                        val end = minOf(bytes.size, position + generator.nextInt(1, 65))
                        bytes.addAll(position, bytes.subList(position, end).toList())
                    }
                    else -> bytes.add(position, generator.nextInt(256).toByte())
                }
            }
            return bytes.toByteArray()
        }

        /**
         * Text from every corner of Unicode: controls, combining marks, right-to-left scripts, emoji,
         * noncharacters, tags and URL syntax.
         */
        fun randomText(generator: SplitMix64): String {
            val ranges = listOf(
                0x00..0x7F, 0x20..0x7E, 0x80..0xFF, 0x11E..0x131, 0x300..0x36F, 0x600..0x6FF, 0x2000..0x206F,
                0x4E00..0x4E40, 0xFE00..0xFFFF, 0x1_F600..0x1_F64F, 0xE_0000..0xE_007F, 0x10_FFF0..0x10_FFFF,
            )
            val text = StringBuilder()
            repeat(generator.nextInt(0, 25)) {
                val range = generator.pick(ranges) ?: 0x20..0x7E
                text.appendCodePoint(generator.nextInt(range.first, range.last + 1))
            }
            return text.toString()
        }

        private fun isControl(scalar: Int): Boolean = scalar < 0x20 || scalar in 0x7F..0x9F

        /** Percent-decodes byte by byte and validates the UTF-8. */
        fun percentDecoded(text: String): String? {
            val input = text.toByteArray(Charsets.UTF_8)
            val bytes = ArrayList<Byte>()
            var index = 0
            while (index < input.size) {
                val byte = input[index]
                index += 1
                if (byte != '%'.code.toByte()) {
                    bytes.add(byte)
                    continue
                }
                val high = hexValue(input.getOrNull(index)) ?: return null
                val low = hexValue(input.getOrNull(index + 1)) ?: return null
                index += 2
                bytes.add((high shl 4 or low).toByte())
            }
            return EcpXml.decodeUtf8Strictly(bytes.toByteArray())
        }

        /** The value of a hexadecimal digit (either case); null for anything else. */
        private fun hexValue(byte: Byte?): Int? = when (val value = byte?.toInt()) {
            null -> null
            in 0x30..0x39 -> value - 0x30
            in 0x41..0x46 -> value - 0x37
            in 0x61..0x66 -> value - 0x57
            else -> null
        }

        fun isValidUrl(target: String): Boolean = try {
            URI(ORIGIN + target)
            true
        } catch (error: URISyntaxException) {
            false
        }

        private fun scalars(text: String): List<Int> = text.codePoints().toArray().asList()

        /** Checks one text: a valid `Lit_` target per character, in order, controls left out. */
        private fun literalFailure(text: String): String? {
            val targets = EcpTarget.literals(text)
            val decoded = ArrayList<Int>()
            for (target in targets) {
                val prefix = "/keypress/Lit_"
                val character = if (target.startsWith(prefix)) target.substring(prefix.length) else ""
                val characterScalars = percentDecoded(character)?.let(::scalars) ?: emptyList()
                if (!isValidUrl(target) || characterScalars.size != 1) {
                    return "bad target $target"
                }
                decoded.addAll(characterScalars)
            }
            val expected = scalars(Normalizer.normalize(text, Normalizer.Form.NFC)).filter { !isControl(it) }
            if (decoded != expected) {
                return "$targets does not spell ${scalars(text)}"
            }
            return null
        }

        /** Checks one deep link: launch parameters that round-trip and form a valid URL, or none. */
        private fun deepLinkFailure(deepLink: String, appId: String): String? {
            val parameters = EcpTarget.launchParameters(deepLink) ?: return null
            if (parameters.size > 16 || parameters.any { it.name.isEmpty() }) {
                return "bad parameters $parameters for $deepLink"
            }
            val roundTrips = parameters.all { parameter ->
                percentDecoded(EcpTarget.percentEncoded(parameter.value)) == parameter.value &&
                    percentDecoded(EcpTarget.percentEncoded(parameter.name)) == parameter.name
            }
            val target = EcpTarget.launch(appId, parameters)
            if (!roundTrips || !isValidUrl(target)) {
                return "bad target $target for $deepLink"
            }
            return null
        }
    }
}
