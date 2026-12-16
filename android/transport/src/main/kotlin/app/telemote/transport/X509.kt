// Ported from ios/Packages/Transport/Sources/Transport/X509.swift.
package app.telemote.transport

import app.telemote.core.Bytes
import app.telemote.core.encodeUtf8
import java.io.ByteArrayInputStream
import java.security.GeneralSecurityException
import java.security.PrivateKey
import java.security.ProviderException
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.BreakIterator
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale

/**
 * An RSA public key: big-endian modulus and exponent without leading zero octets (the form the
 * Android TV pairing secret hashes).
 */
class RsaPublicKey(modulus: Bytes, exponent: Bytes) {
    val modulus: Bytes = modulus.withoutLeadingZeros()
    val exponent: Bytes = exponent.withoutLeadingZeros()

    /** PKCS #1 `RSAPublicKey` DER. */
    val pkcs1Der: Bytes get() = Der.sequence(listOf(Der.unsignedInteger(modulus), Der.unsignedInteger(exponent)))

    /** `SubjectPublicKeyInfo` DER: rsaEncryption with NULL parameters around the PKCS #1 key. */
    val subjectPublicKeyInfoDer: Bytes
        get() {
            val algorithm = X509.algorithmIdentifier(Asn1ObjectIdentifier.RSA_ENCRYPTION)
            return Der.sequence(listOf(algorithm, Der.bitString(pkcs1Der)))
        }

    override fun equals(other: Any?): Boolean =
        other is RsaPublicKey && other.modulus == modulus && other.exponent == exponent

    override fun hashCode(): Int = 31 * modulus.hashCode() + exponent.hashCode()

    override fun toString(): String = "RsaPublicKey(${modulus.size * 8} bits)"

    companion object {
        /**
         * Parses PKCS #1 `RSAPublicKey` DER. Extra leading zero octets (BER-style integers) are dropped
         * like the sign octet; a zero, negative or missing modulus or exponent throws
         * [DerError.InvalidContent].
         */
        fun fromPkcs1Der(der: Bytes): RsaPublicKey {
            val outer = DerReader(der)
            val key = outer.readConstructed()
            outer.finish()
            val modulus = key.read(Der.Tag.INTEGER).unsignedIntegerMagnitude
            val exponent = key.read(Der.Tag.INTEGER).unsignedIntegerMagnitude
            key.finish()
            val zero = Bytes.of(0)
            if (modulus == null || exponent == null || modulus == zero || exponent == zero) {
                throw DerError.InvalidContent
            }
            return RsaPublicKey(modulus, exponent)
        }

        /** The RSA public key in a `SubjectPublicKeyInfo`. Throws [DerError] for other key types. */
        fun fromSubjectPublicKeyInfo(info: Bytes): RsaPublicKey {
            val outer = DerReader(info)
            val fields = outer.readConstructed()
            outer.finish()
            val algorithm = fields.readConstructed()
            val identifier = algorithm.read(Der.Tag.OBJECT_IDENTIFIER)
            if (identifier.encoded != Asn1ObjectIdentifier.RSA_ENCRYPTION.der) throw DerError.InvalidContent
            val key = fields.read(Der.Tag.BIT_STRING).content
            if (key.isEmpty() || key[0] != 0.toByte()) throw DerError.InvalidContent
            return fromPkcs1Der(key.copyOfRange(1, key.size))
        }
    }
}

/** X.509 helpers: Telemote's self-signed client certificate and reading RSA keys out of certificates. */
object X509 {
    /** An AlgorithmIdentifier with NULL parameters. */
    fun algorithmIdentifier(algorithm: Asn1ObjectIdentifier): Bytes = Der.sequence(listOf(algorithm.der, Der.NULL))

    /** A Name with one attribute: CN=[commonName] as a UTF8String. */
    fun name(commonName: String): Bytes {
        val attribute = Der.sequence(listOf(Asn1ObjectIdentifier.COMMON_NAME.der, Der.utf8String(commonName)))
        return Der.sequence(listOf(Der.set(listOf(attribute))))
    }

    /**
     * A certificate time in whole UTC seconds: UTCTime for the years 1950..2049, GeneralizedTime
     * otherwise (RFC 5280, 4.1.2.5).
     */
    fun time(instant: Instant): Bytes {
        val utc = utc(instant)
        val rest = listOf(utc.monthValue, utc.dayOfMonth, utc.hour, utc.minute, utc.second)
            .joinToString("") { twoDigits(it) } + "Z"
        if (utc.year !in 1950..2049) {
            val year = utc.year.toString().padStart(4, '0')
            return Der.element(Der.Tag.GENERALIZED_TIME, (year + rest).encodeUtf8())
        }
        return Der.element(Der.Tag.UTC_TIME, (twoDigits(utc.year % 100) + rest).encodeUtf8())
    }

    /**
     * The `SubjectPublicKeyInfo` DER of a certificate: X.509 v1 (no version field) or later, with
     * short or long (also non-minimal) lengths. Throws [DerError] for malformed or truncated input and
     * for bytes after the certificate.
     */
    fun subjectPublicKeyInfo(certificateDer: Bytes): Bytes {
        val outer = DerReader(certificateDer)
        val certificate = outer.readConstructed()
        outer.finish()
        val tbs = certificate.readConstructed()
        tbs.readIfPresent(Der.Tag.contextSpecific(0)) // version
        tbs.read(Der.Tag.INTEGER) // serialNumber
        tbs.read(Der.Tag.SEQUENCE) // signature
        tbs.read(Der.Tag.SEQUENCE) // issuer
        tbs.read(Der.Tag.SEQUENCE) // validity
        tbs.read(Der.Tag.SEQUENCE) // subject
        return tbs.read(Der.Tag.SEQUENCE).encoded
    }

    /**
     * The RSA public key of a certificate (for example the TV's, for the Android TV pairing secret):
     * modulus and exponent as minimal unsigned big-endian bytes, every leading zero octet dropped.
     * Throws [DerError] for malformed certificates and for other key types.
     */
    fun rsaPublicKey(certificateDer: Bytes): RsaPublicKey =
        RsaPublicKey.fromSubjectPublicKeyInfo(subjectPublicKeyInfo(certificateDer))

    /** [instant] in whole seconds (rounded down), as a UTC date and time. */
    internal fun utc(instant: Instant): OffsetDateTime =
        OffsetDateTime.ofInstant(Instant.ofEpochSecond(instant.epochSecond), ZoneOffset.UTC)

    private fun twoDigits(value: Int): String = if (value < 10) "0$value" else "$value"
}

/**
 * The fields of a self-signed client certificate, to the profile Android TV Remote v2 expects
 * (`shared/protocol-fixtures/androidtv/client-certificate-vector.json`): X.509 v3, a positive serial
 * number, sha256WithRSAEncryption, CN only, issuer = subject, no extensions.
 */
data class SelfSignedCertificateTemplate(
    val commonName: String,
    /** The big-endian serial number, encoded as a positive INTEGER. */
    val serialNumber: Bytes,
    val notBefore: Instant,
    val notAfter: Instant,
    val publicKey: RsaPublicKey,
) {
    /** The DER `TBSCertificate`: the bytes to sign with RSASSA-PKCS1-v1_5 and SHA-256. */
    val tbsCertificateDer: Bytes
        get() {
            val name = X509.name(commonName)
            return Der.sequence(
                listOf(
                    Der.explicit(0, Der.integer(2)),
                    Der.unsignedInteger(serialNumber),
                    X509.algorithmIdentifier(Asn1ObjectIdentifier.SHA256_WITH_RSA_ENCRYPTION),
                    name,
                    Der.sequence(listOf(X509.time(notBefore), X509.time(notAfter))),
                    name,
                    publicKey.subjectPublicKeyInfoDer,
                ),
            )
        }

    /** The certificate DER, with [signature] computed over [tbsCertificateDer]. */
    fun certificateDer(signature: Bytes): Bytes = Der.sequence(
        listOf(
            tbsCertificateDer,
            X509.algorithmIdentifier(Asn1ObjectIdentifier.SHA256_WITH_RSA_ENCRYPTION),
            Der.bitString(signature),
        ),
    )

    /**
     * The certificate, signed with [privateKey] (RSASSA-PKCS1-v1_5 with SHA-256, which is
     * deterministic) and read back by the platform. The key may be a handle that can only sign, such
     * as an Android Keystore key. Throws [ClientIdentityError.SigningFailed] or
     * [ClientIdentityError.InvalidCertificate].
     */
    fun sign(privateKey: PrivateKey): X509Certificate {
        val signature = try {
            Signature.getInstance(SIGNATURE_ALGORITHM).run {
                initSign(privateKey)
                update(tbsCertificateDer.toByteArray())
                sign()
            }
        } catch (_: GeneralSecurityException) {
            throw ClientIdentityError.SigningFailed
        } catch (_: ProviderException) {
            throw ClientIdentityError.SigningFailed // a key store that failed underneath
        }
        val der = certificateDer(Bytes.wrap(signature)).toByteArray()
        val certificate = try {
            CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der))
        } catch (_: GeneralSecurityException) {
            throw ClientIdentityError.InvalidCertificate
        }
        return certificate as? X509Certificate ?: throw ClientIdentityError.InvalidCertificate
    }

    companion object {
        /** The JCA name of the certificate's signature algorithm. */
        const val SIGNATURE_ALGORITHM = "SHA256withRSA"

        /** The longest common name, in characters (grapheme clusters). */
        const val MAX_COMMON_NAME = 64

        private const val SECONDS_PER_DAY = 86_400L
        private const val VALID_YEARS = 20L
        private const val SERIAL_NUMBER_BYTES = 16
        private val random = SecureRandom()

        /**
         * Telemote's client certificate for [publicKey]: CN [commonName] (at most 64 characters), a
         * random 128-bit serial number with the top bit cleared, valid from one day before [now]
         * (whole seconds) for 20 years.
         */
        fun clientCertificate(
            commonName: String,
            publicKey: RsaPublicKey,
            now: Instant = Instant.now(),
        ): SelfSignedCertificateTemplate {
            val start = X509.utc(Instant.ofEpochSecond(now.epochSecond - SECONDS_PER_DAY))
            return SelfSignedCertificateTemplate(
                commonName = commonName.prefixCharacters(MAX_COMMON_NAME),
                serialNumber = randomSerialNumber(),
                notBefore = start.toInstant(),
                // February 29 becomes February 28 in a common year.
                notAfter = start.plusYears(VALID_YEARS).toInstant(),
                publicKey = publicKey,
            )
        }

        /** 16 random bytes (SecureRandom) with the top bit cleared: a positive INTEGER that is never zero. */
        fun randomSerialNumber(): Bytes {
            val octets = ByteArray(SERIAL_NUMBER_BYTES)
            random.nextBytes(octets)
            octets[0] = (octets[0].toInt() and 0x7F).toByte()
            if (octets.all { it == 0.toByte() }) octets[SERIAL_NUMBER_BYTES - 1] = 1
            return Bytes.wrap(octets)
        }

        /** The first [limit] user-perceived characters of this text. */
        private fun String.prefixCharacters(limit: Int): String {
            val characters = BreakIterator.getCharacterInstance(Locale.ROOT)
            characters.setText(this)
            var end = 0
            repeat(limit) {
                val next = characters.next()
                if (next == BreakIterator.DONE) return this
                end = next
            }
            return substring(0, end)
        }
    }
}
