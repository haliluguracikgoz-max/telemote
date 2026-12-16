package app.telemote.features.onboarding.discovery

import app.telemote.discovery.ManualAddress
import app.telemote.discovery.ManualAddressResult
import org.junit.Assert.assertEquals
import org.junit.Test

/** Port of the iOS suite "Manual IP entry: parsing". */
class ManualHostParserTest {
    private fun parse(text: String, loopback: Boolean = false): ManualHostParseResult =
        ManualHostParser.parse(text, allowsLoopback = loopback)

    private fun host(address: String, family: ManualHost.Family = ManualHost.Family.IPv4): ManualHostParseResult =
        ManualHostParseResult.Valid(ManualHost(address, family))

    private fun failure(error: ManualHostError): ManualHostParseResult = ManualHostParseResult.Invalid(error)

    @Test
    fun acceptsPrivateIPv4() {
        for (text in listOf("192.168.1.20", "10.0.0.5", "172.16.0.1", "172.31.255.254", "169.254.10.20")) {
            assertEquals(text, host(text), parse(text))
        }
    }

    @Test
    fun normalizesWhatKeyboardsType() {
        val inputs = listOf(
            " 192.168.1.20 ",
            "192,168,1,20",
            "192.168.001.020",
            "192 .168. 1.20",
            "١٩٢٫١٦٨٫١٫٢٠",
            "１９２.１６８.１.２０",
            "۱۹۲.۱۶۸.۱.۲۰",
        )
        for (text in inputs) {
            assertEquals(text, host("192.168.1.20"), parse(text))
        }
    }

    @Test
    fun reportsEmptyInput() {
        for (text in listOf("", "   ", "\n", "\u00A0")) {
            assertEquals(failure(ManualHostError.Empty), parse(text))
        }
    }

    @Test
    fun rejectsMalformedAddresses() {
        val inputs = listOf(
            "192.168.1",
            "192.168.1.256",
            "192.168.1.20.5",
            "tv.local",
            "192.168.1.-1",
            "+192.168.1.20",
            "1234.1.1.1",
            "192..1.20",
            "192.168.1.20:8060",
            "fe80::1::2",
            "fe80::12345",
            "fe80::1%",
            "[fe80::1",
            "gggg::1",
            "fe80::1%en 0/",
            "1:2:3:4:5:6:7:8:9",
            "fe80::+1",
            "fe80::-0",
            "[]",
        )
        for (text in inputs) {
            assertEquals(text, failure(ManualHostError.InvalidFormat), parse(text))
        }
    }

    @Test
    fun rejectsAddressesOutsideTheLocalNetwork() {
        for (text in listOf("8.8.8.8", "100.64.0.1", "172.32.0.1", "192.169.0.1", "2001:db8::1")) {
            assertEquals(text, failure(ManualHostError.NotLocal), parse(text))
        }
    }

    @Test
    fun rejectsAddressesNoTVCanHave() {
        for (text in listOf("0.0.0.0", "255.255.255.255", "224.0.0.251", "127.0.0.1", "::", "::1", "ff02::1")) {
            assertEquals(text, failure(ManualHostError.Reserved), parse(text))
        }
    }

    @Test
    fun acceptsLoopbackOnlyWhenAllowed() {
        assertEquals(host("127.0.0.1"), parse("127.0.0.1", loopback = true))
        assertEquals(host("::1", ManualHost.Family.IPv6), parse("::1", loopback = true))
    }

    @Test
    fun acceptsLocalIPv6() {
        assertEquals(host("fe80::1", ManualHost.Family.IPv6), parse("fe80::1"))
        assertEquals(host("fe80::1%wlan0", ManualHost.Family.IPv6), parse("fe80::1%wlan0"))
        assertEquals(host("fd12:3456:789a::1", ManualHost.Family.IPv6), parse("[FD12:3456:789A::1]"))
        assertEquals(host("fe80:0:0:0:0:0:0:1", ManualHost.Family.IPv6), parse("fe80:0:0:0:0:0:0:1"))
    }

    @Test
    fun readsIPv4MappedAddressesAsIPv4() {
        assertEquals(host("192.168.1.20"), parse("::ffff:192.168.1.20"))
        assertEquals(failure(ManualHostError.NotLocal), parse("::ffff:8.8.8.8"))
    }

    @Test
    fun capsTheInputLength() {
        assertEquals(failure(ManualHostError.InvalidFormat), parse("1".repeat(65)))
    }

    @Test
    fun theExampleIsAValidAddress() {
        assertEquals(host(ManualHostParser.EXAMPLE), parse(ManualHostParser.EXAMPLE))
    }

    /**
     * The manual check sends the parsed address to `DiscoveryService.identify`, which reads it again
     * with [ManualAddress]: every accepted address must read back as itself, there and here.
     */
    @Test
    fun everyAcceptedAddressIsOneDiscoveryAccepts() {
        val inputs = listOf(
            "192.168.001.020",
            "192,168,1,20",
            "１９２．１６８．１．２０",
            "010.000.000.001",
            "[FD12:3456:789A::1]",
            "fe80::1%wlan0",
            "::ffff:192.168.1.20",
            "127.0.0.1",
        )
        for (text in inputs) {
            val parsed = parse(text, loopback = true)
            check(parsed is ManualHostParseResult.Valid) { text }
            assertEquals(text, parsed, parse(parsed.host.address, loopback = true))
            val again = ManualAddress.parse(parsed.host.address, allowsLoopback = true)
            check(again is ManualAddressResult.Accepted) { text }
            assertEquals(text, parsed.host.address, again.address.host)
            assertEquals(text, parsed.host.family == ManualHost.Family.IPv6, again.address.isIPv6)
        }
    }

    @Test
    fun readsPaddedPartsAsDecimal() {
        assertEquals(host("10.0.0.1"), parse("010.000.000.001"))
        assertEquals(host("192.168.0.8"), parse("192.168.000.008"))
    }

    @Test
    fun survivesArbitraryInput() {
        // Defensive parsing: random text of every kind returns a result and never throws.
        val random = java.util.Random(41)
        val alphabet = "0123456789abcdefABCDEF.:,[]%/- ٫．٠٩📺\u202E\n"
        repeat(2_000) {
            val length = random.nextInt(80)
            val text = buildString { repeat(length) { append(alphabet[random.nextInt(alphabet.length)]) } }
            parse(text)
            parse(text, loopback = true)
        }
    }
}
