// Ported from ios/Packages/Transport/Tests/TransportTests/DERTests.swift.
package app.telemote.transport

import app.telemote.core.Bytes
import app.telemote.core.encodeUtf8
import app.telemote.transport.testing.Fixtures
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

class DerTest {
    @Nested
    inner class Encoding {
        @ParameterizedTest(name = "{0}: {1}")
        @MethodSource("app.telemote.transport.DerTest#integers")
        fun integers(value: Long, hex: String) {
            assertEquals(hex, Der.integer(value).hex())
        }

        @Test
        fun unsignedIntegersStayPositive() {
            assertEquals("020100", Der.unsignedInteger(Bytes.wrap(ByteArray(0))).hex())
            assertEquals("02017f", Der.unsignedInteger(Bytes.of(0, 0, 0x7F)).hex())
            assertEquals("02020080", Der.unsignedInteger(Bytes.of(0x80)).hex())
            assertEquals("020300ff01", Der.unsignedInteger(Bytes.of(0x00, 0xFF, 0x01)).hex())
        }

        @ParameterizedTest(name = "{0}: {1}")
        @MethodSource("app.telemote.transport.DerTest#lengths")
        fun lengths(count: Int, hex: String) {
            assertEquals(hex, Der.length(count).hex())
        }

        @Test
        fun elementsAndStrings() {
            assertEquals("0500", Der.NULL.hex())
            assertEquals("0101ff", Der.boolean(true).hex())
            assertEquals("04020102", Der.octetString(Bytes.of(1, 2)).hex())
            assertEquals("030200ab", Der.bitString(Bytes.of(0xAB)).hex())
            assertEquals("0c025476", Der.utf8String("Tv").hex())
            assertEquals("a003020102", Der.explicit(0, Der.integer(2)).hex())
            assertEquals("30050500010100", Der.sequence(listOf(Der.NULL, Der.boolean(false))).hex())
            val long = Der.octetString(Bytes.wrap(ByteArray(200) { 7 }))
            assertEquals(Bytes.of(0x04, 0x81, 0xC8), long.copyOfRange(0, 3))
            assertEquals(203, long.size)
        }

        @Test
        fun setsAreSortedForDer() {
            val set = Der.set(listOf(Der.integer(3), Der.integer(1), Der.boolean(true)))
            assertEquals("3109" + "0101ff" + "020101" + "020103", set.hex())
        }

        @Test
        fun objectIdentifiers() {
            assertEquals("06092a864886f70d010101", Asn1ObjectIdentifier.RSA_ENCRYPTION.der.hex())
            assertEquals("06092a864886f70d01010b", Asn1ObjectIdentifier.SHA256_WITH_RSA_ENCRYPTION.der.hex())
            assertEquals("0603550403", Asn1ObjectIdentifier.COMMON_NAME.der.hex())
            val parsed = assertNotNull(Asn1ObjectIdentifier.parse("1.2.840.113549.1.1.11"))
            assertEquals(Asn1ObjectIdentifier.SHA256_WITH_RSA_ENCRYPTION, parsed)
            assertEquals("1.2.840.113549.1.1.11", parsed.toString())
            assertEquals("0603883703", assertNotNull(Asn1ObjectIdentifier.parse("2.999.3")).der.hex())
        }

        @ParameterizedTest(name = "\"{0}\"")
        @ValueSource(strings = ["", "1", "3.1", "1.40", "1..2", "1.2.", "a.b", "1.-2", "1.2.99999999999999999999999"])
        fun invalidObjectIdentifiers(text: String) {
            assertNull(Asn1ObjectIdentifier.parse(text))
        }
    }

    @Nested
    inner class Reader {
        @Test
        fun readsNestedElements() {
            val encoded = Der.sequence(listOf(Der.integer(5), Der.utf8String("x"), Der.explicit(1, Der.NULL)))
            val outer = DerReader(encoded)
            val inner = outer.readConstructed()
            outer.finish()
            assertEquals(Bytes.of(5), inner.read(Der.Tag.INTEGER).content)
            assertNull(inner.readIfPresent(Der.Tag.INTEGER))
            assertEquals("x".encodeUtf8(), inner.read(Der.Tag.UTF8_STRING).content)
            val tagged = assertNotNull(inner.readIfPresent(Der.Tag.contextSpecific(1)))
            assertEquals(Bytes.of(0xA1, 0x02, 0x05, 0x00), tagged.encoded)
            assertTrue(inner.isAtEnd)
            inner.finish()
        }

        @Test
        fun acceptsLongFormLengths() {
            assertEquals(Bytes.of(0xAA), DerReader(Bytes.of(0x04, 0x81, 0x01, 0xAA)).next().content)
        }

        @ParameterizedTest(name = "{0}: {1}")
        @MethodSource("app.telemote.transport.DerTest#malformedInput")
        fun rejectsMalformedInput(hex: String, error: DerError) {
            val input = Fixtures.hexBytes(hex)
            val reader = DerReader(input)
            assertEquals(error, assertFailsWith<DerError> { reader.next() })
            // A failed read does not move the reader.
            assertEquals(if (input.isEmpty()) null else input.unsigned(0), reader.nextTag)
        }

        @Test
        fun checksTagsAndTrailingData() {
            val reader = DerReader(Fixtures.hexBytes("020101 0500"))
            val unexpected = DerError.UnexpectedTag(expected = Der.Tag.SEQUENCE, found = Der.Tag.INTEGER)
            assertEquals(unexpected, assertFailsWith<DerError> { reader.readConstructed() })
            assertEquals(DerError.TrailingData, assertFailsWith<DerError> { reader.finish() })
        }

        @Test
        fun unsignedIntegerMagnitudes() {
            val reader = DerReader(Fixtures.hexBytes("020100 02020080 0201ff 0101ff"))
            assertEquals(Bytes.of(0), reader.next().unsignedIntegerMagnitude)
            assertEquals(Bytes.of(0x80), reader.next().unsignedIntegerMagnitude)
            assertNull(reader.next().unsignedIntegerMagnitude)
            assertNull(reader.next().unsignedIntegerMagnitude)
        }

        @Test
        fun survivesRandomInput() {
            val fuzzer = Fuzzer(seed = 0x5241_4E44)
            repeat(2_000) {
                val bytes = Bytes.wrap(fuzzer.bytes(fuzzer.int(0..64)))
                val reader = DerReader(bytes)
                var steps = 0
                while (!reader.isAtEnd && steps < 100 && readOrNull(reader) != null) steps++
                expectDerErrorOrValue { X509.rsaPublicKey(bytes) }
                expectDerErrorOrValue { RsaPublicKey.fromPkcs1Der(bytes) }
            }
        }

        private fun readOrNull(reader: DerReader): DerReader.Element? = try {
            reader.next()
        } catch (_: DerError) {
            null
        }

        private fun expectDerErrorOrValue(parse: () -> Unit) {
            try {
                parse()
            } catch (_: DerError) {
                // Refused: what the parser must do with garbage.
            }
        }
    }

    companion object {
        @JvmStatic
        fun integers(): List<Arguments> = listOf(
            0L to "020100", 127L to "02017f", 128L to "02020080", 256L to "02020100", -1L to "0201ff",
            -128L to "020180", -129L to "0202ff7f", 2L to "020102", 65_537L to "0203010001",
        ).map { (value, hex) -> Arguments.of(value, hex) }

        @JvmStatic
        fun lengths(): List<Arguments> = listOf(
            0 to "00", 127 to "7f", 128 to "8180", 255 to "81ff", 256 to "820100", 65_536 to "83010000",
        ).map { (count, hex) -> Arguments.of(count, hex) }

        @JvmStatic
        fun malformedInput(): List<Arguments> = listOf(
            "" to DerError.Truncated,
            "02" to DerError.Truncated,
            "0203 0100" to DerError.Truncated,
            "0482 01" to DerError.Truncated,
            "0484 ffffffff 00" to DerError.Truncated,
            "0480 0000" to DerError.IndefiniteLength,
            "0485 0000000001 00" to DerError.Unsupported,
            "1f01 00" to DerError.Unsupported,
        ).map { (hex, error) -> Arguments.of(hex, error) }
    }
}
