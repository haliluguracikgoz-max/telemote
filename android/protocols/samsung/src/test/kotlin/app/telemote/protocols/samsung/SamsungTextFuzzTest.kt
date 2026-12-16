// Ported from ios/Packages/Protocols/Tests/SamsungTizenTests/SamsungInfoFuzzTests.swift (text part).
package app.telemote.protocols.samsung

import app.telemote.core.MacAddress
import app.telemote.protocols.support.JsonValue
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Base64
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * Fixed-seed fuzz of the text the adapter takes from the TV: names and model codes, device ids, model
 * years and flags, the MAC for Wake-on-LAN, the token written back into the channel URL and the
 * base64 field text.
 */
class SamsungTextFuzzTest {
    /** Names and model codes from the TV are always safe to show, whatever they hold, and clean text within the limit comes out unchanged. */
    @Test
    fun textFromTheTvIsSafeToShow() {
        val random = SplitMix64(0x0000_7E87_5AFE)
        val findings = FuzzFindings()
        for (attempt in 0 until 3_000) {
            val limit = listOf(1, 40, 100)[attempt % 3]
            val text = FuzzText.string(random, maximumLength = 400)
            val shown = SamsungText.displayText(text, limit)
            if (shown != null && !SamsungParserRules.isShowable(shown, limit)) findings.note("shown", text)
            val clean = cleanText(random)
            findings.note(if (SamsungText.displayText(clean, 100) == clean) null else "changed", clean)
        }
        assertTrue(findings.isEmpty, findings.summary)
    }

    /**
     * Ids, model codes and flags read from random text keep their rules, and real ids in any case,
     * with or without `uuid:`, come out lower-cased.
     */
    @Test
    fun idsAndModelCodesFollowTheRules() {
        val random = SplitMix64(0x0000_1D50_0000)
        val findings = FuzzFindings()
        repeat(3_000) {
            val text = FuzzText.string(random, maximumLength = 80)
            val uuid = SamsungDeviceInfo.uuid(text)
            if (uuid != null && !isUuid(uuid)) findings.note("uuid", text)
            val year = SamsungDeviceInfo.modelYear(text)
            if (year != null && year !in 2_000..2_099) findings.note("model year", text)
            val flag = SamsungDeviceInfo.flag(JsonValue.Str(text))
            findings.note(if (flag == (text.lowercase() == "true")) null else "flag", text)
            SamsungDeviceInfo.needsEncryptedPairing(text)
        }
        val digits = "0123456789abcdefABCDEF-".toList()
        repeat(1_000) {
            val id = String(CharArray(8 + random.below(57)) { random.pick(digits) })
            val text = random.pick(listOf("", "uuid:", "UUID:", " uuid:")) + id + random.pick(listOf("", " "))
            findings.note(if (SamsungDeviceInfo.uuid(text) == id.lowercase()) null else "real id", text)
        }
        assertTrue(findings.isEmpty, findings.summary)
    }

    /**
     * Every usable address comes back from each written form, in any case and with spaces around;
     * any other text gives null or a usable address that reads back the same.
     */
    @Test
    fun macAddressesRoundTrip() {
        val random = SplitMix64(0x0000_3AC0_FFEE)
        val findings = FuzzFindings()
        repeat(2_000) {
            val bytes = ByteArray(6) { random.byte() }
            val uppercase = random.below(2) == 0
            val separator = random.pick(listOf(":", "-", ""))
            val written = bytes.joinToString(separator) { hex(it, uppercase) }
            val text = random.pick(listOf("", " ", "\n")) + written + random.pick(listOf("", "\t"))
            val expected = MacAddress.of(bytes)?.takeIf(::isUsable)
            findings.note(if (SamsungWakeOnLan.parseMac(text) == expected) null else "written form", text)
            val noise = FuzzText.damage(text, random)
            val noisy = SamsungWakeOnLan.parseMac(noise)
            if (noisy != null && (!isUsable(noisy) || SamsungWakeOnLan.parseMac(noisy.toString()) != noisy)) {
                findings.note("noise", noise)
            }
        }
        assertNull(SamsungWakeOnLan.parseMac("00:00:00:00:00:00"))
        assertNull(SamsungWakeOnLan.parseMac("FF-FF-FF-FF-FF-FF"))
        assertTrue(findings.isEmpty, findings.summary)
    }

    /**
     * A token from the TV goes back into the channel URL intact, whatever printable characters it
     * holds, beside the base64 client name; the URL for port 8001 never carries it.
     */
    @Test
    fun tokensGoBackIntoTheUrlIntact() {
        val random = SplitMix64(0x0000_70CE_0000)
        val findings = FuzzFindings()
        repeat(1_000) {
            val token = String(CharArray(random.below(SamsungEvent.MAXIMUM_TOKEN_LENGTH) + 1) { (0x21 + random.below(0x5E)).toChar() })
            val name = FuzzText.string(random, maximumLength = 40)
            findings.note(if (SamsungEvent.normalizedToken(JsonValue.Str(token)) == token) null else "normalised", token)
            findings.note(urlProblem(token, name), token)
        }
        assertTrue(findings.isEmpty, findings.summary)
    }

    /**
     * Field text survives the base64 round trip, and only canonical base64 of UTF-8 is taken: what
     * decodes encodes back to the same text, on every platform.
     */
    @Test
    fun onlyCanonicalBase64IsTaken() {
        val random = SplitMix64(0x0000_B640_0000)
        val findings = FuzzFindings()
        repeat(2_000) {
            val text = FuzzText.string(random, maximumLength = 60)
            val encoded = Base64.getEncoder().encodeToString(SamsungText.utf8(text))
            findings.note(if (SamsungEvent.decodeBase64Utf8(encoded) == text) null else "round trip", text)
            val damaged = damageBase64(encoded, random)
            val decoded = SamsungEvent.decodeBase64Utf8(damaged)
            if (decoded != null && Base64.getEncoder().encodeToString(SamsungText.utf8(decoded)) != damaged) {
                findings.note("not canonical", damaged)
            }
            val bytes = ByteArray(random.below(24)) { random.byte() }
            val taken = SamsungEvent.decodeBase64Utf8(Base64.getEncoder().encodeToString(bytes)) != null
            findings.note(if (taken == (strictUtf8(bytes) != null)) null else "UTF-8", bytes.contentToString())
        }
        assertTrue(findings.isEmpty, findings.summary)
    }

    companion object {
        /** 8 to 64 lower-case hex digits or dashes. */
        fun isUuid(text: String): Boolean =
            text.length in 8..64 && text.all { it in '0'..'9' || it in 'a'..'f' || it == '-' }

        /** Six bytes, neither all zero nor broadcast. */
        fun isUsable(mac: MacAddress): Boolean {
            val bytes = mac.bytes
            return bytes.size == 6 && bytes.any { it != 0x00.toByte() } && bytes.any { it != 0xFF.toByte() }
        }

        /** [bytes] as strict UTF-8, or null. */
        fun strictUtf8(bytes: ByteArray): String? = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            null
        }

        private fun hex(byte: Byte, uppercase: Boolean): String {
            val digits = if (uppercase) "0123456789ABCDEF" else "0123456789abcdef"
            val value = byte.toInt() and 0xFF
            return "${digits[value ushr 4]}${digits[value and 0x0F]}"
        }

        /** Words of letters, digits and symbols from several scripts, one space apart: nothing to clean. */
        private fun cleanText(random: SplitMix64): String {
            val letters = "abcXYZ019çğıİöşüßж中文٣€😀".codePoints().toArray().map { String(Character.toChars(it)) }
            return List(random.below(6) + 1) {
                List(random.below(8) + 1) { random.pick(letters) }.joinToString("")
            }.joinToString(" ")
        }

        /** What the channel URLs get wrong about [token] and [name], or null. */
        private fun urlProblem(token: String, name: String): String? {
            val host = SamsungTestTv.HOST
            val secure = SamsungMessages.channelUrl(host = host, secure = true, clientName = name, token = token)
            val plain = SamsungMessages.channelUrl(host = host, secure = false, clientName = name, token = token)
            if (secure == null || plain == null) return "no URL"
            val items = queryItems(secure)
            val values = LinkedHashMap<String, String?>()
            for ((key, value) in items) values.putIfAbsent(key, value)
            if (items.size != 2 || values["token"] != token || values["name"] != SamsungMessages.base64(name)) {
                return "secure URL"
            }
            return if (plain.toString().contains("token=")) "token on port 8001" else null
        }

        /** The decoded `name=value` pairs of [uri]'s query, as `URLComponents.queryItems` reads them. */
        private fun queryItems(uri: URI): List<Pair<String, String?>> {
            val query = uri.rawQuery ?: return emptyList()
            return query.split('&').map { item ->
                val equals = item.indexOf('=')
                if (equals < 0) percentDecoded(item) to null else percentDecoded(item.substring(0, equals)) to percentDecoded(item.substring(equals + 1))
            }
        }

        private fun percentDecoded(text: String): String {
            val out = ByteArrayOutputStream()
            var index = 0
            while (index < text.length) {
                val escaped = if (text[index] == '%' && index + 2 < text.length) {
                    text.substring(index + 1, index + 3).toIntOrNull(16)
                } else {
                    null
                }
                if (escaped != null) {
                    out.write(escaped)
                    index += 3
                } else {
                    out.write(SamsungText.utf8(text[index].toString()))
                    index += 1
                }
            }
            return String(out.toByteArray(), Charsets.UTF_8)
        }

        /** One to three characters of base64 replaced or inserted, padding and strangers included. */
        private fun damageBase64(text: String, random: SplitMix64): String {
            val alphabet = "ABQRSYZabcwxyz0189+/=%-_ \n".toList()
            val characters = text.toMutableList()
            repeat(random.below(3) + 1) {
                val index = random.below(characters.size + 1)
                val character = random.pick(alphabet)
                if (index < characters.size && random.below(3) > 0) characters[index] = character else characters.add(index, character)
            }
            return String(characters.toCharArray())
        }
    }
}
