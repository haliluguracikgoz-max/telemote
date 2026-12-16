// Ported from ios/Packages/Transport/Tests/TransportTests/HostAddressFieldTests.swift.
// Each field of an IP literal holds only what its kind allows: an IPv4 octet ASCII decimal digits, an
// IPv6 group ASCII hex digits, a zone id an interface name or index. A sign, whitespace, a `0x` prefix
// or a non-ASCII digit is refused wherever it appears.
package app.telemote.transport

import kotlin.random.nextInt
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

class HostAddressFieldTest {
    /** A field (group, octet or zone id) or a one-character separator of a literal. */
    data class Piece(val text: String, val isField: Boolean)

    @ParameterizedTest(name = "{0}")
    @MethodSource("templates")
    fun everyFieldRefusesWhatItCannotHold(template: String) {
        assertTrue(parses(template))
        val pieces = pieces(template)
        for (index in pieces.indices) {
            if (!pieces[index].isField) continue
            assertTrue(parses(host(pieces, index, "1")))
            for (field in BAD_FIELDS) {
                val host = host(pieces, index, field)
                assertFalse(parses(host), "${host.escaped()} parsed")
                assertFalse(HostAddress.isPrivateLiteral(host))
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("corpus")
    fun corpusIsRefused(host: String) {
        assertFalse(parses(host))
        assertFalse(HostAddress.isPrivateLiteral(host))
    }

    @Test
    fun zoneIdsAreInterfaceNamesOrIndexes() {
        val address = HostAddress.ipv6Bytes("fe80::1")
        for (zone in listOf("en0", "bridge100", "utun3", "en0.5", "br-lan", "4", "15", "a".repeat(32))) {
            assertEquals(address, HostAddress.ipv6Bytes("fe80::1%$zone"), "zone $zone")
            assertEquals(address, HostAddress.ipv6Bytes("[fe80::1%$zone]"), "zone $zone")
        }
        assertEquals(null, HostAddress.ipv6Bytes("fe80::1%" + "a".repeat(33)))
    }

    /** Random edits of the templates and the corpus: whatever still parses follows the field rules. */
    @Test
    fun fuzzedLiteralsFollowTheFieldRules() {
        val random = SplitMix64(seed = 0x484F_5354)
        val seeds = TEMPLATES + CORPUS
        val alphabet = "0123456789abcdefABCDEFxXgz:.%[]+- \t\n".toList() + listOf('\u0000', '１', '١', '́')
        var parsed = 0
        repeat(5_000) {
            val characters = seeds[random.nextInt(seeds.indices)].toMutableList()
            repeat(random.nextInt(0..3)) {
                val position = random.nextInt(0..characters.size)
                val character = alphabet[random.nextInt(alphabet.indices)]
                when (random.nextInt(0..2)) {
                    0 -> if (position < characters.size) characters[position] = character else characters.add(position, character)
                    1 -> if (position < characters.size) characters.removeAt(position) else characters.add(position, character)
                    else -> characters.add(position, character)
                }
            }
            val host = characters.joinToString("")
            if (parses(host)) parsed++
            checkFieldRules(host)
        }
        assertTrue(parsed > 100, "only $parsed edited literals parsed")
    }

    companion object {
        /** Literals that parse, covering every kind of field. Each field is replaced in turn. */
        val TEMPLATES = listOf(
            "192.168.1.20", "fe80:0:0:0:0:0:0:1", "fe80::1", "fd12:3456::789a:1", "[fe80::abcd]",
            "::ffff:192.168.0.10", "0:0:0:0:0:ffff:10.0.0.5", "fe80::1%en0", "[fe80::1%bridge100]", "fe80::1%4",
        )

        /** Never a valid field. In a zone id, `0x1` and `1 ` are neither a name nor an index. */
        val BAD_FIELDS = listOf(
            "+1", "-1", "+0", "-0", "+a", " 1", "1 ", "\t1", "1\n", "0x1", "0X1", "1\u0000", "１", "١",
            "1́",
        )

        /** Refused as a whole; with the templates, the starting points of the fuzz test. */
        val CORPUS = listOf(
            "+192.168.1.20", "192.+168.1.20", "192.168.-1.20", "192.168.1. 20", "0x7f.0.0.1", "192.168.1.0x14",
            "127.1", "1e2.0.0.1", "192.168.1.20.", ".192.168.1.20", "１92.168.1.20", "fe80::+1", "fe80::-1",
            "+fe80::1", "fe80::0x1", "0xfe80::1", " fe80::1", "fe80::1 ", "fe80::1\n", "fe80:+0::1", "fe80::12345",
            ":::1", "fe80:::1", "1:2:3:4:5:6:7:8:9", "::+ffff:192.168.0.10", "::ffff:+192.168.0.10",
            "::ffff:192.168.0.+10", "::ffff:192.168.0.0x1", "::ffff:192.168.0.10 ", "[fe80::+1]", "fe80::1%",
            "fe80::1%+1", "fe80::1%-1", "fe80::1%0x1", "fe80::1% en0", "fe80::1%en0 ", "fe80::1%%en0",
            "fe80::1%en0%en1", "fe80::1%-en0", "fe80::1%.en0", "fe80::1%1a", "fe80::1%e/n", "[fe80::1]%en0",
            "[fe80::1%+1]",
        )

        @JvmStatic
        fun templates(): List<String> = TEMPLATES

        @JvmStatic
        fun corpus(): List<String> = CORPUS

        fun parses(host: String): Boolean = HostAddress.ipv4Octets(host) != null || HostAddress.ipv6Bytes(host) != null

        /** [host] cut into fields and the one-character separators between them. */
        fun pieces(host: String): List<Piece> {
            val pieces = mutableListOf<Piece>()
            for (character in host) {
                val last = pieces.lastOrNull()
                when {
                    character in ":.[]%" -> pieces += Piece(character.toString(), isField = false)
                    last != null && last.isField -> pieces[pieces.lastIndex] = last.copy(text = last.text + character)
                    else -> pieces += Piece(character.toString(), isField = true)
                }
            }
            return pieces
        }

        /** The literal [pieces] spell, with the field at [index] replaced by [field]. */
        fun host(pieces: List<Piece>, index: Int, field: String): String =
            pieces.mapIndexed { position, piece -> if (position == index) field else piece.text }.joinToString("")

        /** What any accepted literal satisfies, checked without the parser's own code. */
        fun checkFieldRules(host: String) {
            HostAddress.ipv4Octets(host)?.let { octets ->
                // Only ASCII digits without leading zeros spell exactly the canonical form.
                assertEquals(host, octets.joinToString("."), host.escaped())
            }
            HostAddress.ipv6Bytes(host)?.let { bytes ->
                assertTrue(isPlainIpv6(host), host.escaped())
                val groups = (0 until 16 step 2).map { index -> Integer.toHexString((bytes[index] shl 8) or bytes[index + 1]) }
                assertEquals(bytes, HostAddress.ipv6Bytes(groups.joinToString(":")), host.escaped())
            }
            if (HostAddress.isPrivateLiteral(host)) assertTrue(parses(host), host.escaped())
        }

        /**
         * Only ASCII hex digits, `:` and `.` before the zone id, which is an interface name (a letter
         * first) or an interface index (digits only).
         */
        fun isPlainIpv6(host: String): Boolean {
            var text = host
            if (text.startsWith("[") && text.endsWith("]") && text.length >= 2) text = text.substring(1, text.length - 1)
            val parts = text.split("%", limit = 2)
            val isAsciiHex = { character: Char -> character in '0'..'9' || character in 'a'..'f' || character in 'A'..'F' }
            if (!parts[0].all { isAsciiHex(it) || it == ':' || it == '.' }) return false
            if (parts.size < 2) return true
            val zone = parts[1]
            if (zone.isEmpty() || zone.length > 32 || zone.any { it.code > 0x7F }) return false
            val isDigit = { character: Char -> character in '0'..'9' }
            val isLetter = { character: Char -> character in 'a'..'z' || character in 'A'..'Z' }
            if (isDigit(zone[0])) return zone.all(isDigit)
            return isLetter(zone[0]) && zone.all { isLetter(it) || isDigit(it) || it in "._-" }
        }

        private fun String.escaped(): String =
            map { if (it < ' ' || it > '~') "\\u%04x".format(it.code) else "$it" }.joinToString("")
    }
}
