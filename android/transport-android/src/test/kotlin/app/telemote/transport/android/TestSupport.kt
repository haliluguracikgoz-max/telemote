package app.telemote.transport.android

import app.telemote.core.Bytes
import app.telemote.transport.RsaPublicKey
import app.telemote.transport.SelfSignedCertificateTemplate
import java.io.ByteArrayInputStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.time.Instant

/**
 * An [IdentityKeyStore] in memory, with software RSA 2048 keys, that behaves like the Android Keystore:
 * a generated key is stored at once with a placeholder certificate, which [setCertificate] replaces.
 * The failure fields make the next calls of that operation throw.
 */
internal class InMemoryKeyStore : IdentityKeyStore {
    private val lock = Any()
    private val entries = LinkedHashMap<String, KeyStore.Entry>()
    private var generatedKeys = 0

    @Volatile var entryFailure: Exception? = null

    @Volatile var generateFailure: Exception? = null

    @Volatile var certificateFailure: Exception? = null

    @Volatile var deleteFailure: Exception? = null

    /** Hand out private keys that no software provider can use, like a Keystore key with the wrong rights. */
    @Volatile var unusableKeys = false

    val aliases: Set<String> get() = synchronized(lock) { entries.keys.toSet() }

    /** How many keys were generated. */
    val generated: Int get() = synchronized(lock) { generatedKeys }

    fun put(alias: String, entry: KeyStore.Entry) {
        synchronized(lock) { entries[alias] = entry }
    }

    override fun entry(alias: String): KeyStore.Entry? {
        entryFailure?.let { throw it }
        return synchronized(lock) { entries[alias] }
    }

    override fun generate(alias: String): KeyPair {
        generateFailure?.let { throw it }
        val pair = TestKeys.rsa()
        val privateKey = if (unusableKeys) UnusableKey else pair.private
        val placeholder = TestKeys.certificate(
            commonName = PENDING_COMMON_NAME,
            serialNumber = KeystoreClientIdentityProvider.PENDING_SERIAL.toByteArray(),
            publicKey = pair.public,
            signer = TestKeys.signer.private,
        )
        synchronized(lock) {
            entries[alias] = KeyStore.PrivateKeyEntry(privateKey, arrayOf(placeholder))
            generatedKeys += 1
        }
        return KeyPair(pair.public, privateKey)
    }

    override fun setCertificate(alias: String, privateKey: PrivateKey, certificate: X509Certificate) {
        certificateFailure?.let { throw it }
        synchronized(lock) {
            check(alias in entries) { "only a stored key gets a certificate" }
            entries[alias] = KeyStore.PrivateKeyEntry(privateKey, arrayOf(certificate))
        }
    }

    override fun delete(alias: String) {
        deleteFailure?.let { throw it }
        synchronized(lock) { entries.remove(alias) }
    }

    /** An RSA private key handle that only the (absent) Keystore could use. */
    private object UnusableKey : PrivateKey {
        override fun getAlgorithm(): String = "RSA"

        override fun getFormat(): String? = null

        override fun getEncoded(): ByteArray? = null
    }

    companion object {
        const val PENDING_COMMON_NAME = "app.telemote.pending-client-identity"
    }
}

internal object TestKeys {
    /** Signs the placeholder certificates. */
    val signer: KeyPair by lazy { rsa() }

    /** A fresh software RSA 2048 key pair. */
    fun rsa(): KeyPair = KeyPairGenerator.getInstance("RSA").run {
        initialize(2048)
        generateKeyPair()
    }

    /** A certificate for [publicKey] with Telemote's profile, signed by [signer]. */
    fun certificate(commonName: String, serialNumber: ByteArray, publicKey: PublicKey, signer: PrivateKey): X509Certificate {
        val rsa = publicKey as RSAPublicKey
        val template = SelfSignedCertificateTemplate(
            commonName = commonName,
            serialNumber = Bytes.wrap(serialNumber),
            notBefore = Instant.parse("1970-01-01T00:00:00Z"),
            notAfter = Instant.parse("2048-01-01T00:00:00Z"),
            publicKey = RsaPublicKey(Bytes.wrap(rsa.modulus.toByteArray()), Bytes.wrap(rsa.publicExponent.toByteArray())),
        )
        return template.sign(signer)
    }

    fun parse(der: Bytes): X509Certificate =
        CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der.toByteArray())) as X509Certificate
}

/** Runs [action] and returns what it threw, which must be a [T]. */
internal inline fun <reified T : Throwable> assertThrows(action: () -> Unit): T {
    val thrown = try {
        action()
        null
    } catch (error: Throwable) {
        error
    }
    if (thrown is T) return thrown
    throw AssertionError("expected ${T::class.java.simpleName}, got ${thrown ?: "no failure"}", thrown)
}
