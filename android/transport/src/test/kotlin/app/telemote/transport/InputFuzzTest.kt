// Ported from ios/Packages/Transport/Tests/TransportTests/InputFuzzTests.swift.
// Fuzz tests for the rest of what Transport checks: response bodies against their limit, header names
// and values, the URLs it dials, and the host literals Wake-on-LAN turns into broadcast addresses.
// Seeded: a failing case repeats exactly, and each message names the case.
package app.telemote.transport

import app.telemote.core.Bytes
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class InputFuzzTest {
    /**
     * Random limits, declared lengths, bytes and chunks: a body never passes its limit, a refused append
     * keeps nothing, and a declared length is refused exactly when it is over the limit.
     */
    @Test
    fun responseBodiesStopAtTheirLimit() {
        val fuzzer = Fuzzer(seed = 0x424F_4459)
        repeat(1_000) { index ->
            val limit = fuzzer.int(-8..2_048)
            val body = ResponseBodyAccumulator(limit)
            assertEquals(maxOf(0, limit), body.limit, "case $index")
            val declared = fuzzer.int(-1..4_096).toLong()
            assertEquals(declared <= body.limit, succeeds { body.checkDeclaredLength(declared) }, "case $index")
            val expected = ByteArrayOutputStream()
            repeat(fuzzer.int(0..12)) {
                val single = fuzzer.int(0..3) == 0
                val chunk = fuzzer.bytes(if (single) 1 else fuzzer.int(0..700))
                val fits = expected.size() + chunk.size <= body.limit
                val appended = if (single) {
                    succeeds { body.appendByte(chunk[0].toInt() and 0xFF) }
                } else {
                    succeeds { body.append(chunk) }
                }
                assertEquals(fits, appended, "case $index")
                if (fits) expected.write(chunk)
                assertEquals(Bytes.wrap(expected.toByteArray()), body.body, "case $index")
            }
        }
    }

    /**
     * Header names and values from a mixed alphabet (controls, CR LF, DEL, non-ASCII): accepted exactly
     * as RFC 9110 tokens and framing-safe values; validate and normalized agree.
     */
    @Test
    fun headerRulesMatchRfc9110() {
        val alphabet = "aZ09-_.!#\$%&'*+^`|~ :;,\"()/<=>?@[\\]{}\t\r\n\u0000\u001F\u007Fé€😀".toList()
        val fuzzer = Fuzzer(seed = 0x4844_5253)
        repeat(3_000) { index ->
            val headers = LinkedHashMap<String, String>()
            repeat(fuzzer.int(0..3)) {
                val name = fuzzer.string(alphabet, maxCount = 8)
                val value = fuzzer.string(alphabet, maxCount = 12)
                val nameIsValid = name.isNotEmpty() && name.toByteArray().all { (it.toInt() and 0xFF) in TOKEN_BYTES }
                val valueIsValid = value.toByteArray().all { val octet = it.toInt() and 0xFF; octet == 0x09 || (octet >= 0x20 && octet != 0x7F) }
                assertEquals(nameIsValid, HttpHeaderRules.isValidName(name), "case $index: ${name.escaped()}")
                assertEquals(valueIsValid, HttpHeaderRules.isValidValue(value), "case $index: ${value.escaped()}")
                headers[name] = value
            }
            val allValid = headers.all { (name, value) -> HttpHeaderRules.isValidName(name) && HttpHeaderRules.isValidValue(value) }
            assertEquals(allValid, succeeds { HttpHeaderRules.validate(headers) }, "case $index")
            val normalized = HttpHeaderRules.normalized(headers)
            assertTrue(normalized.size <= headers.size, "case $index")
            for ((name, value) in headers) {
                if (value.isNotEmpty()) {
                    assertTrue(normalized[name.lowercase(Locale.ROOT)]?.contains(value) == true, "case $index")
                }
            }
        }
    }

    /**
     * URLs built from good and bad pieces: an endpoint comes back only for its own two schemes, with a
     * host and a port from 1 to 65535; anything else is InvalidUrl, never a crash.
     */
    @Test
    fun urlEndpointsAcceptOnlyWhatTheyCanDial() {
        val schemes = listOf("ws", "wss", "WS", "Wss", "http", "https", "HTTP", "ftp", "", "ws2", "wss+unix")
        val hosts = listOf(
            "192.168.1.20", "[fe80::1%25en0]", "[::1]", "tv.local", "%31%39%32.168.1.1", "", "[]", "a b", "[fe80::1",
        )
        val ports = listOf("", ":0", ":1", ":8001", ":65535", ":65536", ":99999999999999999999", ":-1", ":", ":8a")
        val paths = listOf("", "/", "/api/v2/channels/samsung.remote.control?name=VGVsZW1vdGU", "/%00", "#frag", "?q=%F0")
        val fuzzer = Fuzzer(seed = 0x5552_4C31)
        var dialable = 0
        repeat(2_000) { index ->
            val text = fuzzer.pick(schemes) + "://" + fuzzer.pick(hosts) + fuzzer.pick(ports) + fuzzer.pick(paths)
            val url = try {
                URI(text)
            } catch (_: URISyntaxException) {
                return@repeat
            }
            val scheme = url.scheme?.lowercase(Locale.ROOT)
            for ((plain, secure) in listOf("ws" to "wss", "http" to "https")) {
                try {
                    val endpoint = if (plain == "ws") UrlEndpoint.webSocket(url) else UrlEndpoint.http(url)
                    assertTrue(scheme == plain || scheme == secure, "case $index: $text")
                    assertEquals(scheme == secure, endpoint.usesTls, "case $index: $text")
                    assertTrue(endpoint.host.isNotEmpty() && endpoint.port in 1..65_535, "case $index: $text")
                    dialable++
                } catch (error: TransportError) {
                    assertEquals(TransportError.InvalidUrl, error, "case $index: $text")
                }
            }
        }
        assertTrue(dialable > 100, "only $dialable dialable URLs: the pieces miss the parser")
    }

    /**
     * Edited host literals and random interfaces: a broadcast address only for a private, non-loopback
     * IPv4 TV on an interface's subnet, and then that subnet's broadcast address.
     */
    @Test
    fun broadcastOnlyForPrivateTvsOnALocalSubnet() {
        val hosts = listOf(
            "192.168.1.20", "10.0.0.5", "172.16.4.9", "172.31.0.2", "169.254.3.3", "127.0.0.1", "8.8.8.8",
            "100.64.0.1", "172.32.0.1", "fe80::1", "::ffff:192.168.1.20", "tv.local",
        )
        val alphabet = "0123456789.:abcdef%x -".toList()
        val fuzzer = Fuzzer(seed = 0x574F_4C31)
        var found = 0
        repeat(3_000) { index ->
            val seed = fuzzer.pick(hosts)
            val host = fuzzer.edit(seed, alphabet)
            val interfaces = List(fuzzer.int(0..3)) { interfaceNear(host, fuzzer) }
            val broadcast = DirectedBroadcast.address(host, interfaces)
            assertEquals(expectedBroadcast(host, interfaces), broadcast, "case $index: $host")
            if (broadcast != null) found++
        }
        assertTrue(found > 50, "only $found broadcast addresses: the cases miss the subnet rule")
    }

    /** Random addresses and netmasks: a broadcast address exactly for contiguous /8 to /30 masks, on the subnet; dotted text round-trips. */
    @Test
    fun netmasksGiveABroadcastOnlyWhenContiguous() {
        val fuzzer = Fuzzer(seed = 0x4D41_534B)
        repeat(3_000) { index ->
            val address = fuzzer.int32()
            val netmask = if (fuzzer.int(0..1) == 0) Ipv4Math.mask(fuzzer.int(0..32)) else fuzzer.int32()
            val local = Ipv4InterfaceAddress(address, netmask)
            assertEquals(isUsable(netmask), local.broadcastAddress != null, "case $index")
            local.broadcastAddress?.let { broadcast ->
                assertEquals(address or netmask.inv(), Ipv4Math.value(broadcast), "case $index")
                assertTrue(local.contains(broadcast), "case $index")
            }
            val text = Ipv4Math.text(address)
            assertEquals(address, Ipv4Math.value(text), "case $index: $text")
            assertEquals(local, Ipv4InterfaceAddress.parse(text, Ipv4Math.text(netmask)), "case $index")
        }
    }

    private companion object {
        /** The RFC 9110 token characters, spelled out apart from HttpHeaderRules. */
        val TOKEN_BYTES: Set<Int> =
            ("!#\$%&'*+-.^_`|~0123456789" + "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz").map { it.code }.toSet()

        /** True when [action] returns, false when it throws a [TransportError]. */
        inline fun succeeds(action: () -> Unit): Boolean = try {
            action()
            true
        } catch (_: TransportError) {
            false
        }

        fun String.escaped(): String = map { if (it < ' ' || it > '~') "\\u%04x".format(it.code) else "$it" }.joinToString("")

        /**
         * An interface on or near [host]'s subnet (its address with low bits changed), or at a random
         * address, with a prefix netmask or a random one.
         */
        fun interfaceNear(host: String, fuzzer: Fuzzer): Ipv4InterfaceAddress {
            val noise = fuzzer.int(0..255)
            val random = fuzzer.int32()
            val address = Ipv4Math.value(host)?.let { it xor noise } ?: random
            val netmask = if (fuzzer.int(0..4) == 0) fuzzer.int32() else Ipv4Math.mask(fuzzer.int(0..32))
            return Ipv4InterfaceAddress(address, netmask)
        }

        /**
         * The broadcast address DirectedBroadcast must pick, worked out apart from it: only for a
         * private IPv4 literal (10/8, 172.16/12, 192.168/16, 169.254/16), from the first interface whose
         * netmask is usable and whose subnet holds the TV.
         */
        fun expectedBroadcast(host: String, interfaces: List<Ipv4InterfaceAddress>): String? {
            val octets = HostAddress.ipv4Octets(host) ?: return null
            if (!isPrivate(octets)) return null
            val value = octets.fold(0) { all, octet -> (all shl 8) or octet }
            val subnet = interfaces.firstOrNull {
                isUsable(it.netmask) && (value and it.netmask) == (it.address and it.netmask)
            } ?: return null
            val broadcast = subnet.address or subnet.netmask.inv()
            return listOf(24, 16, 8, 0).joinToString(".") { ((broadcast ushr it) and 0xFF).toString() }
        }

        fun isPrivate(octets: List<Int>): Boolean = when {
            octets[0] == 10 -> true
            octets[0] == 192 && octets[1] == 168 -> true
            octets[0] == 169 && octets[1] == 254 -> true
            else -> octets[0] == 172 && octets[1] in 16..31
        }

        /** True for a contiguous netmask with a /8 to /30 prefix: the ones a broadcast address exists for. */
        fun isUsable(netmask: Int): Boolean {
            val inverse = netmask.inv()
            return (inverse and (inverse + 1)) == 0 && Integer.bitCount(netmask) in 8..30
        }
    }
}
