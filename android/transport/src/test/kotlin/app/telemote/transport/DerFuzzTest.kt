// Ported from ios/Packages/Transport/Tests/TransportTests/DERFuzzTests.swift.
// Fuzz tests for the parsers of what a TV presents: its certificate (TOFU pins it; Android TV pairing
// hashes its RSA key). Random, truncated, edited and oversized input either throws a DerError or
// parses to something sound, and never crashes or hangs. Seeded: a failing case repeats exactly, and
// each message names the case.
package app.telemote.transport

import app.telemote.core.Bytes
import java.io.ByteArrayOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class DerFuzzTest {
    /**
     * Random bytes and random runs of elements: every read throws a DerError and leaves the reader in
     * place, or returns the next element from the front of the input.
     */
    @Test
    fun readerWalksRandomInputSafely() {
        val fuzzer = Fuzzer(seed = 0x4445_5231)
        repeat(3_000) { index ->
            val count = fuzzer.int(0..512)
            val input = if (fuzzer.int(0..1) == 0) Bytes.wrap(fuzzer.bytes(count)) else elementRun(fuzzer)
            checkWalk(input, index)
        }
    }

    /** Edited certificates (Telemote's and four TVs') parse to a sound key or throw a DerError. */
    @Test
    fun editedCertificatesParseSoundlyOrThrow() {
        val seeds = certificates()
        val fuzzer = Fuzzer(seed = 0x5835_3039)
        var parsed = 0
        repeat(3_000) { index ->
            val seed = fuzzer.pick(seeds)
            val donor = fuzzer.pick(seeds)
            val input = fuzzer.mutate(seed, donor)
            try {
                checkSound(X509.rsaPublicKey(input), index)
                parsed++
            } catch (_: DerError) {
                // Refused: fine. Any other exception fails the test.
            }
            val info = try {
                X509.subjectPublicKeyInfo(input)
            } catch (_: DerError) {
                null
            }
            if (info != null) {
                val reader = DerReader(info)
                val element = try {
                    reader.next()
                } catch (_: DerError) {
                    null
                }
                assertTrue(element != null && reader.isAtEnd, "case $index")
            }
        }
        assertTrue(parsed > 30, "only $parsed edited certificates parsed: the edits miss the parser")
    }

    /**
     * Oversized input: a length claiming 4 GiB fails at once, 3 MiB of content is read whole, a
     * megabyte of trailing bytes is refused, and a certificate with a 2 MiB name still parses.
     */
    @Test
    fun oversizedInputIsReadOrRefused() {
        val lying = DerReader(Bytes.of(0x04, 0x84, 0xFF, 0xFF, 0xFF, 0xFF, 0x00, 0x01))
        assertEquals(DerError.Truncated, assertFailsWith<DerError> { lying.next() })
        val content = Bytes.wrap(ByteArray(3 shl 20) { 0xA5.toByte() })
        assertEquals(content, DerReader(Der.octetString(content)).next().content)
        val certificate = ClientCertificateVector.load().certificate
        val key = X509.rsaPublicKey(certificate)
        val trailing = certificate + Bytes.wrap(ByteArray(1 shl 20))
        assertEquals(DerError.TrailingData, assertFailsWith<DerError> { X509.rsaPublicKey(trailing) })
        val parts = children(certificate)
        assertEquals(3, parts.size)
        val fields = children(parts[0].encoded).map { it.encoded }.toMutableList()
        // The issuer comes after the version, if any, the serial number and the signature algorithm.
        val issuer = if (fields.first().unsigned(0) == Der.Tag.contextSpecific(0)) 3 else 2
        assertTrue(fields.size > issuer + 3)
        val name = Der.utf8String("x".repeat(2 shl 20))
        fields[issuer] = Der.sequence(listOf(Der.set(listOf(Der.sequence(listOf(Asn1ObjectIdentifier.COMMON_NAME.der, name))))))
        val longNamed = Der.sequence(listOf(Der.sequence(fields), parts[1].encoded, parts[2].encoded))
        assertEquals(key, X509.rsaPublicKey(longNamed))
    }

    /**
     * PKCS #1 keys from random INTEGER contents: accepted exactly when both numbers are positive, with
     * every leading zero octet dropped, and refused with trailing bytes.
     */
    @Test
    fun pkcs1KeysFollowTheIntegerRules() {
        val fuzzer = Fuzzer(seed = 0x504B_4331)
        repeat(3_000) { index ->
            val modulus = integerContent(fuzzer)
            val exponent = integerContent(fuzzer)
            var der = Der.sequence(listOf(Der.element(Der.Tag.INTEGER, modulus), Der.element(Der.Tag.INTEGER, exponent)))
            val trailing = fuzzer.int(0..9) == 0
            if (trailing) der += Bytes.wrap(byteArrayOf(fuzzer.byte()))
            val expected = if (trailing) null else expectedKey(modulus, exponent)
            val parsed = try {
                RsaPublicKey.fromPkcs1Der(der)
            } catch (_: DerError) {
                null
            }
            assertEquals(expected, parsed, "case $index")
        }
    }

    /**
     * Object identifiers from random arcs (some at the edge of ULong) encode without crashing, read
     * back as one element, and survive a round trip through dotted text; random text parses only
     * when it is digits and dots.
     */
    @Test
    fun objectIdentifiersEncodeAndRoundTrip() {
        val max = ULong.MAX_VALUE
        val edges = listOf(0uL, 1uL, 2uL, 39uL, 40uL, 79uL, 80uL, 127uL, 128uL, max - 80u, max - 79u, max)
        val alphabet = "0123456789.-+ x".toList()
        val fuzzer = Fuzzer(seed = 0x4F49_4431)
        var built = 0
        repeat(2_000) { index ->
            val arcs = MutableList(fuzzer.int(0..6)) { if (fuzzer.int(0..1) == 0) fuzzer.pick(edges) else fuzzer.uLong() }
            if (arcs.isNotEmpty() && fuzzer.int(0..1) == 0) arcs[0] = fuzzer.int(0..2).toULong()
            val identifier = Asn1ObjectIdentifier.of(arcs)
            if (identifier != null) {
                val reader = DerReader(identifier.der)
                val element = try {
                    reader.read(Der.Tag.OBJECT_IDENTIFIER)
                } catch (_: DerError) {
                    null
                }
                assertTrue(element != null && reader.isAtEnd, "case $index")
                assertEquals(identifier, Asn1ObjectIdentifier.parse(identifier.toString()), "case $index")
                built++
            }
            val text = fuzzer.string(alphabet, maxCount = 24)
            val parsed = Asn1ObjectIdentifier.parse(text)
            if (parsed != null) {
                assertTrue(text.all { it == '.' || it in '0'..'9' }, "case $index: $text")
                assertEquals(parsed, Asn1ObjectIdentifier.parse(parsed.toString()), "case $index: $text")
            }
        }
        assertTrue(built > 100, "only $built identifiers: the arcs miss the rules")
    }

    private companion object {
        /** Reads [input] element by element and checks every step. */
        fun checkWalk(input: Bytes, index: Int) {
            val reader = DerReader(input)
            val consumed = ByteArrayOutputStream()
            while (!reader.isAtEnd) {
                val tag = reader.nextTag
                val element = try {
                    reader.next()
                } catch (error: DerError) {
                    assertEquals(tag, reader.nextTag, "case $index: a failed read moved the reader")
                    assertEquals(error, assertFailsWith<DerError>("case $index") { reader.next() }, "case $index")
                    break
                }
                assertTrue(element.encoded.size >= 2 && element.encoded.unsigned(0) == element.tag, "case $index")
                val suffix = element.encoded.copyOfRange(element.encoded.size - element.content.size, element.encoded.size)
                assertEquals(element.content, suffix, "case $index")
                element.unsignedIntegerMagnitude?.let { magnitude ->
                    assertTrue(magnitude == Bytes.of(0) || magnitude.unsigned(0) != 0, "case $index")
                }
                consumed.write(element.encoded.toByteArray())
            }
            val prefix = consumed.toByteArray()
            assertEquals(Bytes.wrap(prefix), input.copyOfRange(0, prefix.size), "case $index")
        }

        /**
         * Elements back to back with common tags and short, long, non-minimal, oversized or wrong
         * lengths, so that reads get past the first element.
         */
        fun elementRun(fuzzer: Fuzzer): Bytes {
            val tags = listOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x0C, 0x30, 0x31, 0xA0, 0xA3, 0x1F, 0x00, 0xFF)
            val run = ByteArrayOutputStream()
            repeat(fuzzer.int(1..6)) {
                run.write(fuzzer.pick(tags))
                val count = fuzzer.int(0..40)
                val content = fuzzer.bytes(count)
                val declared = maxOf(0, count + fuzzer.int(-2..2))
                val octets = fuzzer.int(0..5)
                run.write(lengthOctets(declared, octets))
                run.write(content)
            }
            return Bytes.wrap(run.toByteArray())
        }

        /**
         * [length] in the short form ([octets] 0; wrong from 128 up) or in the long form with [octets]
         * octets: non-minimal when more than needed, unsupported above four.
         */
        fun lengthOctets(length: Int, octets: Int): ByteArray {
            if (octets == 0) return byteArrayOf((length and 0x7F).toByte())
            return byteArrayOf((0x80 or octets).toByte()) + ByteArray(octets) { index ->
                val shift = (octets - 1 - index) * 8
                if (shift >= 32) 0 else (length ushr shift).toByte()
            }
        }

        /** A parsed key has no leading zero octet, neither number is zero, and it survives a round trip through PKCS #1. */
        fun checkSound(key: RsaPublicKey, index: Int) {
            assertTrue(!key.modulus.isEmpty() && key.modulus.unsigned(0) != 0, "case $index")
            assertTrue(!key.exponent.isEmpty() && key.exponent.unsigned(0) != 0, "case $index")
            assertEquals(key, RsaPublicKey.fromPkcs1Der(key.pkcs1Der), "case $index")
        }

        /** INTEGER contents: empty, zero, negative, with extra leading zero octets, or plain. */
        fun integerContent(fuzzer: Fuzzer): Bytes {
            var content = fuzzer.bytes(fuzzer.int(0..6))
            if (fuzzer.int(0..2) == 0) content = ByteArray(fuzzer.int(1..3)) + content
            return Bytes.wrap(content)
        }

        /** The key RsaPublicKey.fromPkcs1Der must return for these INTEGER contents, or null. */
        fun expectedKey(modulus: Bytes, exponent: Bytes): RsaPublicKey? {
            val positiveModulus = positiveMagnitude(modulus) ?: return null
            val positiveExponent = positiveMagnitude(exponent) ?: return null
            return RsaPublicKey(positiveModulus, positiveExponent)
        }

        /** The magnitude of a positive INTEGER's content; null for empty, negative and zero. */
        fun positiveMagnitude(content: Bytes): Bytes? {
            if (content.isEmpty() || content.unsigned(0) and 0x80 != 0) return null
            return content.withoutLeadingZeros().takeIf { !it.isEmpty() }
        }

        /** Telemote's client certificate and the four TV certificates from the Android TV fixtures. */
        fun certificates(): List<Bytes> =
            listOf(ClientCertificateVector.load().certificate) +
                pairingVectors().map { assertNotNull(it.base64("server_certificate_der_base64")) }
    }
}
