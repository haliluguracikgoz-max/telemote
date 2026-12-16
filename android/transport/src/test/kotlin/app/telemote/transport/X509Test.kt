// Ported from ios/Packages/Transport/Tests/TransportTests/X509Tests.swift.
package app.telemote.transport

import app.telemote.core.Bytes
import app.telemote.core.encodeUtf8
import app.telemote.transport.testing.Fixtures
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class X509Test {
    private val vector = ClientCertificateVector.load()

    /** The X.509 client certificate. */
    @Nested
    inner class ClientCertificate {
        @Test
        fun buildsTheVectorCertificateByteForByte() {
            val key = RsaPublicKey.fromPkcs1Der(vector.publicKeyPkcs1)
            assertEquals(vector.publicKeyPkcs1, key.pkcs1Der)
            assertEquals(vector.subjectPublicKeyInfo, key.subjectPublicKeyInfoDer)
            val template = vector.template()
            assertEquals(vector.tbsCertificate, template.tbsCertificateDer)
            assertEquals(vector.certificate, template.certificateDer(vector.signature))
            assertEquals(vector.certificateSha256, Hashing.sha256(vector.certificate))
            assertEquals(vector.subjectPublicKeyInfoSha256, Hashing.sha256(vector.subjectPublicKeyInfo))
            assertEquals(vector.certificateSha256, PeerCertificate(vector.certificate).sha256)
        }

        @Test
        fun readsTheKeyBackOutOfTheCertificate() {
            assertEquals(vector.subjectPublicKeyInfo, X509.subjectPublicKeyInfo(vector.certificate))
            val key = X509.rsaPublicKey(vector.certificate)
            assertEquals(RsaPublicKey.fromPkcs1Der(vector.publicKeyPkcs1), key)
            assertEquals(Bytes.of(0x01, 0x00, 0x01), key.exponent)
            assertEquals(256, key.modulus.size)
        }

        @Test
        fun readsThePairingVectorKeys() {
            val vectors = pairingVectors()
            assertTrue(vectors.size >= 4)
            for (vector in vectors) {
                val client = X509.rsaPublicKey(vector.base64("client_certificate_der_base64"))
                val server = X509.rsaPublicKey(vector.base64("server_certificate_der_base64"))
                assertEquals(vector.hex("client_modulus_hex"), client.modulus)
                assertEquals(vector.hex("client_exponent_hex"), client.exponent)
                assertEquals(vector.hex("server_modulus_hex"), server.modulus)
                assertEquals(vector.hex("server_exponent_hex"), server.exponent)
            }
        }

        @Test
        fun parsesTheMockTvCertificate() {
            val der = Fixtures.pemCertificate("tools/mock-tvs/androidtv/certs/server-a.cert.pem")
            val first = pairingVectors()[0]
            assertEquals(der, first.base64("server_certificate_der_base64"))
            assertEquals(first.hex("server_modulus_hex"), X509.rsaPublicKey(der).modulus)
        }

        @Test
        fun rejectsOtherKeysAndMalformedCertificates() {
            val ecPublicKey = assertNotNull(Asn1ObjectIdentifier.parse("1.2.840.10045.2.1"))
            val ecInfo = Der.sequence(listOf(X509.algorithmIdentifier(ecPublicKey), Der.bitString(Bytes.of(4, 1, 2))))
            assertEquals(DerError.InvalidContent, assertFailsWith<DerError> { RsaPublicKey.fromSubjectPublicKeyInfo(ecInfo) })
            val padded = Der.sequence(
                listOf(
                    X509.algorithmIdentifier(Asn1ObjectIdentifier.RSA_ENCRYPTION),
                    Der.bitString(vector.publicKeyPkcs1, unusedBits = 1),
                ),
            )
            assertEquals(DerError.InvalidContent, assertFailsWith<DerError> { RsaPublicKey.fromSubjectPublicKeyInfo(padded) })
            val trailing = vector.certificate + Bytes.of(0)
            assertEquals(DerError.TrailingData, assertFailsWith<DerError> { X509.rsaPublicKey(trailing) })
            val cut = vector.certificate.copyOfRange(0, vector.certificate.size - 1)
            assertEquals(DerError.Truncated, assertFailsWith<DerError> { X509.rsaPublicKey(cut) })
        }

        @Test
        fun rsaKeysDropLeadingZeros() {
            val key = RsaPublicKey(modulus = Bytes.of(0, 0, 0xC5), exponent = Bytes.of(0, 1, 0, 1))
            assertEquals(Bytes.of(0xC5), key.modulus)
            assertEquals(Bytes.of(1, 0, 1), key.exponent)
            assertEquals("3009020200c50203010001", key.pkcs1Der.hex())
            assertEquals(key, RsaPublicKey.fromPkcs1Der(key.pkcs1Der))
        }

        @Test
        fun clientTemplateStartsADayEarlierForTwentyYears() {
            val key = RsaPublicKey.fromPkcs1Der(vector.publicKeyPkcs1)
            val now = Instant.ofEpochSecond(1_767_312_000, 750_000_000) // 2026-01-02T00:00:00.75Z
            val template = SelfSignedCertificateTemplate.clientCertificate(commonName = "Telemote", publicKey = key, now = now)
            assertEquals(ClientCertificateVector.NOT_BEFORE, template.notBefore)
            assertEquals(ClientCertificateVector.NOT_AFTER, template.notAfter)
            assertEquals("Telemote", template.commonName)
            assertEquals(16, template.serialNumber.size)
        }

        @Test
        fun leapDaysRollToFebruary28() {
            val key = RsaPublicKey(modulus = Bytes.of(0xC5, 0x01), exponent = Bytes.of(0x03))
            // 2080-03-01T12:34:56Z: the certificate starts on 2080-02-29 and ends on 2100-02-28.
            val fromLeapDay = SelfSignedCertificateTemplate.clientCertificate("Telemote", key, Instant.ofEpochSecond(3_476_522_096))
            assertEquals(Instant.ofEpochSecond(3_476_435_696), fromLeapDay.notBefore)
            assertEquals(Instant.ofEpochSecond(4_107_501_296), fromLeapDay.notAfter)
            // 2028-03-01T00:00:00Z: from 2028-02-29 to 2048-02-29, a leap year again.
            val leapToLeap = SelfSignedCertificateTemplate.clientCertificate("Telemote", key, Instant.ofEpochSecond(1_835_481_600))
            assertEquals(Instant.ofEpochSecond(1_835_395_200), leapToLeap.notBefore)
            assertEquals(Instant.ofEpochSecond(2_466_547_200), leapToLeap.notAfter)
        }

        @ParameterizedTest(name = "{0}: {1}")
        @CsvSource(
            "-631152001, G19491231235959Z",
            "-631152000, U500101000000Z",
            "0, U700101000000Z",
            "2524607999, U491231235959Z",
            "2524608000, G20500101000000Z",
        )
        fun certificateTimes(seconds: Long, expected: String) {
            val tag = if (expected.startsWith("U")) Der.Tag.UTC_TIME else Der.Tag.GENERALIZED_TIME
            assertEquals(Der.element(tag, expected.drop(1).encodeUtf8()), X509.time(Instant.ofEpochSecond(seconds)))
        }

        @Test
        fun certificateTimesUseWholeSeconds() {
            val time = X509.time(Instant.ofEpochSecond(-1, 999_999_999)) // 1969-12-31T23:59:59.999999999Z
            assertEquals(Der.element(Der.Tag.UTC_TIME, "691231235959Z".encodeUtf8()), time)
        }

        @Test
        fun commonNamesAreCappedAt64Characters() {
            val key = RsaPublicKey(modulus = Bytes.of(0xC5, 0x01), exponent = Bytes.of(0x03))
            val accents = SelfSignedCertificateTemplate.clientCertificate("é".repeat(80), key)
            assertEquals("é".repeat(64), accents.commonName)
            // A character is what the user sees: an emoji is two UTF-16 units.
            val emoji = SelfSignedCertificateTemplate.clientCertificate("😀".repeat(70), key)
            assertEquals("😀".repeat(64), emoji.commonName)
            val combining = SelfSignedCertificateTemplate.clientCertificate("é".repeat(65), key)
            assertEquals("é".repeat(64), combining.commonName)
            assertEquals("Telemote", SelfSignedCertificateTemplate.clientCertificate("Telemote", key).commonName)
        }

        @Test
        fun serialNumbersArePositiveAndRandom() {
            val serials = List(64) { SelfSignedCertificateTemplate.randomSerialNumber() }
            assertTrue(serials.all { it.size == 16 && it.unsigned(0) and 0x80 == 0 })
            assertEquals(serials.size, serials.toSet().size)
        }
    }

    /**
     * What the Android TV pairing secret needs from certificate parsing: the TV's key exactly as the
     * reference implementations read it, from any certificate a TV may present, and errors, never
     * crashes, for anything else.
     */
    @Nested
    inner class PairingKeys {
        @Test
        fun reproducesThePairingSecrets() {
            val vectors = pairingVectors()
            assertTrue(vectors.size >= 4)
            for (vector in vectors) {
                val client = X509.rsaPublicKey(vector.base64("client_certificate_der_base64"))
                val server = X509.rsaPublicKey(vector.base64("server_certificate_der_base64"))
                val input = client.modulus + client.exponent + server.modulus + server.exponent + vector.hex("nonce_hex")
                assertEquals(vector.hex("secret_hex"), Hashing.sha256(input))
            }
        }

        @Test
        fun readsTheOddSizedEdgeKey() {
            val edge = pairingVectors().first { it["id"]?.stringValue == "edge_2044_bit_modulus_exponent_17" }
            val key = X509.rsaPublicKey(edge.base64("server_certificate_der_base64"))
            assertEquals(256, key.modulus.size)
            assertTrue(key.modulus.unsigned(0) < 0x10)
            assertEquals(Bytes.of(0x11), key.exponent)
        }

        @Test
        fun readsVersion1Certificates() {
            val parts = children(vector.certificate)
            assertEquals(3, parts.size)
            val fields = children(parts[0].encoded)
            assertEquals(Der.Tag.contextSpecific(0), fields.first().tag)
            val tbs = Der.sequence(fields.drop(1).map { it.encoded })
            val version1 = Der.sequence(listOf(tbs, parts[1].encoded, parts[2].encoded))
            assertEquals(RsaPublicKey.fromPkcs1Der(vector.publicKeyPkcs1), X509.rsaPublicKey(version1))
        }

        @Test
        fun dropsEveryLeadingZeroOfBerStyleIntegers() {
            val key = RsaPublicKey.fromPkcs1Der(vector.publicKeyPkcs1)
            val exponent = Bytes.of(0, 0) + key.exponent
            val padded = Der.sequence(
                listOf(
                    Der.element(Der.Tag.INTEGER, Bytes.of(0, 0, 0) + key.modulus),
                    Bytes.of(Der.Tag.INTEGER, 0x81, exponent.size) + exponent,
                ),
            )
            assertEquals(key, RsaPublicKey.fromPkcs1Der(padded))
            val parts = children(vector.certificate)
            assertEquals(3, parts.size)
            val fields = children(parts[0].encoded).map { it.encoded }.toMutableList()
            assertTrue(fields.size >= 7)
            fields[6] = Der.sequence(listOf(X509.algorithmIdentifier(Asn1ObjectIdentifier.RSA_ENCRYPTION), Der.bitString(padded)))
            val certificate = Der.sequence(listOf(Der.sequence(fields), parts[1].encoded, parts[2].encoded))
            assertEquals(key, X509.rsaPublicKey(certificate))
        }

        @Test
        fun acceptsNonMinimalLengths() {
            val content = children(vector.certificate).fold(Bytes.wrap(ByteArray(0))) { all, part -> all + part.encoded }
            val size = content.size
            val certificate = Bytes.of(Der.Tag.SEQUENCE, 0x84, size ushr 24, size ushr 16, size ushr 8, size) + content
            assertEquals(RsaPublicKey.fromPkcs1Der(vector.publicKeyPkcs1), X509.rsaPublicKey(certificate))
        }

        @Test
        fun rejectsZeroKeyNumbers() {
            val zeroModulus = Der.sequence(listOf(Der.unsignedInteger(Bytes.wrap(ByteArray(0))), Der.unsignedInteger(Bytes.of(1, 0, 1))))
            assertEquals(DerError.InvalidContent, assertFailsWith<DerError> { RsaPublicKey.fromPkcs1Der(zeroModulus) })
            val zeroExponent = Der.sequence(listOf(Der.unsignedInteger(Bytes.of(0xC5)), Der.integer(0)))
            assertEquals(DerError.InvalidContent, assertFailsWith<DerError> { RsaPublicKey.fromPkcs1Der(zeroExponent) })
        }

        @Test
        fun survivesTruncatedAndMutatedCertificates() {
            val certificates = listOf(vector.certificate, pairingVectors().last().base64("server_certificate_der_base64"))
            val replacements = listOf(0x00, 0x7F, 0x80, 0xFF)
            for (certificate in certificates) {
                for (count in 0 until certificate.size) {
                    assertFailsWith<DerError> { X509.rsaPublicKey(certificate.copyOfRange(0, count)) }
                }
                val bytes = certificate.toByteArray()
                for (index in bytes.indices) {
                    for (value in replacements) {
                        val mutated = bytes.copyOf()
                        mutated[index] = value.toByte()
                        try {
                            X509.rsaPublicKey(Bytes.wrap(mutated))
                        } catch (_: DerError) {
                            // Refused: fine. Anything else fails the test.
                        }
                    }
                }
            }
        }
    }
}
