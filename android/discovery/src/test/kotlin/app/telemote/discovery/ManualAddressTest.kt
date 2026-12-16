// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/ManualAddressTests.swift, with the typed
// address cases of FuzzTests.swift, RandomInputTests.swift and OversizedInputTests.swift.
package app.telemote.discovery

import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualAddressTest {
    private fun accepted(input: String, allowsLoopback: Boolean = false): ManualAddress {
        val result = ManualAddress.parse(input, allowsLoopback)
        return (result as? ManualAddressResult.Accepted)?.address ?: throw AssertionError("refused \"$input\": $result")
    }

    @Test
    fun acceptsLocalIPv4() {
        val cases = listOf(
            "192.168.1.20" to "192.168.1.20",
            " 10.0.0.5\n" to "10.0.0.5",
            "172.16.0.1" to "172.16.0.1",
            "172.31.255.254" to "172.31.255.254",
            "169.254.10.20" to "169.254.10.20",
            "١٩٢٫١٦٨٫١٫٢٠" to "192.168.1.20",
            "192,168,1,20" to "192.168.1.20",
            "::ffff:192.168.1.20" to "192.168.1.20",
            "[::ffff:10.1.2.3]" to "10.1.2.3",
        )
        for ((input, host) in cases) {
            val address = accepted(input)
            assertEquals(input, host, address.host)
            assertFalse(input, address.isIPv6)
        }
    }

    @Test
    fun acceptsLinkLocalAndUniqueLocalIPv6() {
        val cases = listOf(
            "fe80::1%en0" to "fe80::1%en0",
            "[FE80::ABCD]" to "fe80::abcd",
            "fd12:3456:789a::1" to "fd12:3456:789a::1",
            "fc00::5" to "fc00::5",
            "[fe80::1%en0]" to "fe80::1%en0",
            "fe80::1%wlan0" to "fe80::1%wlan0",
        )
        for ((input, host) in cases) {
            val address = accepted(input)
            assertEquals(input, host, address.host)
            assertTrue(input, address.isIPv6)
        }
    }

    @Test
    fun refusesOtherInput() {
        val cases = listOf(
            "" to ManualAddressError.Empty,
            "   " to ManualAddressError.Empty,
            "tv.local" to ManualAddressError.InvalidFormat,
            "192.168.1" to ManualAddressError.InvalidFormat,
            "192.168.01.20" to ManualAddressError.InvalidFormat,
            "192.168.1.256" to ManualAddressError.InvalidFormat,
            "http://192.168.1.20" to ManualAddressError.InvalidFormat,
            "192.168.1.20:8001" to ManualAddressError.InvalidFormat,
            "fe80::1%" to ManualAddressError.InvalidFormat,
            "fe80::1%en!0" to ManualAddressError.InvalidFormat,
            "fe80::1%e/n" to ManualAddressError.InvalidFormat,
            "fe80::1%en0]" to ManualAddressError.InvalidFormat,
            "fe80::1%]en0" to ManualAddressError.InvalidFormat,
            "8.8.8.8" to ManualAddressError.NotLocal,
            "100.64.0.1" to ManualAddressError.NotLocal,
            "2001:db8::1" to ManualAddressError.NotLocal,
            "0.0.0.0" to ManualAddressError.Reserved,
            "255.255.255.255" to ManualAddressError.Reserved,
            "224.0.0.251" to ManualAddressError.Reserved,
            "127.0.0.1" to ManualAddressError.Reserved,
            "::" to ManualAddressError.Reserved,
            "::1" to ManualAddressError.Reserved,
            "ff02::1" to ManualAddressError.Reserved,
            "::ffff:8.8.8.8" to ManualAddressError.NotLocal,
            "1".repeat(101) to ManualAddressError.InvalidFormat,
        )
        for ((input, error) in cases) {
            assertEquals(input, ManualAddressResult.Refused(error), ManualAddress.parse(input))
            assertNull(input, ManualAddress.parseOrNull(input))
        }
    }

    @Test
    fun loopbackOnlyWhenAllowed() {
        assertEquals("127.0.0.1", accepted("127.0.0.1", allowsLoopback = true).host)
        assertEquals("::1", accepted("::1", allowsLoopback = true).host)
        assertEquals(
            ManualAddressResult.Refused(ManualAddressError.Reserved),
            ManualAddress.parse("127.0.0.1", allowsLoopback = false),
        )
    }

    /** Typed addresses with typos: whatever is accepted reads back as itself. */
    @Test
    fun manualAddressesNormalizeConsistently() = runTest {
        val generator = SeededGenerator(0x5EED_0005)
        val seeds = listOf(
            "192.168.1.20", "10.0.0.5", "172.16.0.1", "169.254.3.4", "fe80::1%en0", "[fd12:3456::1]",
            "[fe80::abcd%en1]", "::ffff:10.0.0.1", "١٠٫٠٫٠٫٥",
        )
        val alphabet = "0123456789abcdefABCDEF:.%[] ,٫١enx-".toList()
        var acceptedCount = 0
        for (iteration in 0 until 5_000) {
            yield()
            val characters = seeds[iteration % seeds.size].toMutableList()
            repeat(generator.nextInt(0, 4)) {
                val position = generator.nextInt(0, characters.size + 1)
                val character = alphabet.pick(generator)
                when (generator.nextInt(0, 3)) {
                    0 -> if (position < characters.size) characters[position] = character else characters.add(position, character)
                    1 -> if (position < characters.size) characters.removeAt(position) else characters.add(position, character)
                    else -> characters.add(position, character)
                }
            }
            val text = characters.joinToString("")
            val address = ManualAddress.parseOrNull(text) ?: continue
            acceptedCount += 1
            assertEquals(text, address, ManualAddress.parseOrNull(address.host))
            assertTrue(text, !address.host.contains('[') && !address.host.contains(']'))
        }
        assertTrue("accepted $acceptedCount", acceptedCount > 500)
    }

    /**
     * Addresses typed in other scripts, with stray spaces, separators and symbols: whatever is
     * accepted is a plain ASCII literal that reads back as itself.
     */
    @Test
    fun typedAddressesInAnyScriptKeepTheirGuarantees() = runTest {
        val generator = SeededGenerator(0x5EED_0105)
        val seeds = listOf("192.168.1.20", "10.0.0.5", "169.254.3.4", "fe80::1%en0", "[fd12:3456::1]", "::ffff:10.0.0.1")
        val zeros = listOf(0x30, 0x0660, 0x06F0, 0x0966, 0xFF10, 0x1D7CE)
        val pieces = listOf(
            " ", " ", "　", "\t", ",", "٫", ".", ":", "%", "[", "]", "́", "‍",
            "‮", "📺", "²", "①", "．", "a", "-", "+", "\u0000", "0",
        )
        var acceptedCount = 0
        for (iteration in 0 until 6_000) {
            yield()
            val text = StringBuilder(Guarantees.written(seeds[iteration % seeds.size], zeros.pick(generator)))
            repeat(generator.nextInt(0, 3)) {
                // Positions fall between code points, as Swift's Characters do here.
                val boundaries = (0..text.length).filter { it == 0 || it == text.length || !Character.isLowSurrogate(text[it]) }
                val position = boundaries.pick(generator)
                val piece = pieces.pick(generator)
                if (position < text.length && generator.nextBoolean()) {
                    val end = position + Character.charCount(text.codePointAt(position))
                    text.replace(position, end, piece)
                } else {
                    text.insert(position, piece)
                }
            }
            val typed = text.toString()
            val address = ManualAddress.parseOrNull(typed) ?: continue
            acceptedCount += 1
            assertTrue(typed, address.host.all { it.code < 128 && !it.isWhitespace() && it != '[' && it != ']' })
            assertEquals(typed, address, ManualAddress.parseOrNull(address.host))
            assertEquals(typed, address.host.contains(':'), address.isIPv6)
        }
        assertTrue("accepted $acceptedCount", acceptedCount > 1_500)
    }

    @Test
    fun longTypedTextIsRefusedUnread() {
        val texts = listOf(
            "1".repeat(1_000_000),
            " ".repeat(2_000) + "192.168.1.20",
            "192.168.1.2" + "́".repeat(500),
            "١".repeat(600),
        )
        for (text in texts) {
            val start = TimeSource.Monotonic.markNow()
            assertEquals(ManualAddressResult.Refused(ManualAddressError.InvalidFormat), ManualAddress.parse(text))
            assertTrue(start.elapsedNow() < 1.seconds)
        }
        val padded = " ".repeat(900) + "192.168.1.20"
        assertEquals("192.168.1.20", ManualAddress.parseOrNull(padded)?.host)
    }

    @Test
    fun digitsOfOtherScriptsButNotLetters() {
        assertEquals("192.168.1.20", ManualAddress.parseOrNull("１９２.१६८.۱.٢٠")?.host)
        assertEquals("10.0.0.1", ManualAddress.parseOrNull("𝟏𝟎.0.0.①")?.host)
        // Java reads letters as digits of higher radixes; a typed address never does.
        assertEquals(ManualAddressResult.Refused(ManualAddressError.InvalidFormat), ManualAddress.parse("a.b.c.d"))
        assertEquals(ManualAddressResult.Refused(ManualAddressError.InvalidFormat), ManualAddress.parse("ａ.0.0.1"))
    }
}
