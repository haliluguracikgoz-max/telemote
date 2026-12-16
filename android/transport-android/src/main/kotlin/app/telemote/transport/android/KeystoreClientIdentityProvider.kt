// Ported from ios/Packages/Transport/Sources/Transport/Apple/KeychainClientIdentityProvider.swift.
package app.telemote.transport.android

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.telemote.core.Bytes
import app.telemote.transport.ClientIdentity
import app.telemote.transport.ClientIdentityError
import app.telemote.transport.ClientIdentityProviding
import app.telemote.transport.PrivateKeyClientIdentity
import app.telemote.transport.RsaPublicKey
import app.telemote.transport.SelfSignedCertificateTemplate
import java.io.IOException
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.ProviderException
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import javax.security.auth.x500.X500Principal
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Creates and keeps the client identities for mutual TLS (Android TV Remote v2) in the Android
 * Keystore. Each is an RSA 2048 key generated inside the Keystore, which it never leaves, with the
 * self-signed certificate of [SelfSignedCertificateTemplate] (the iOS certificate profile), signed by
 * that key and stored as its certificate under one alias: [aliasPrefix] followed by the label. An
 * identity stays until [deleteIdentity], so a TV paired with it keeps recognizing the app (decision
 * 10): a Keystore failure is reported, never answered with a new identity. Keystore calls run on
 * [dispatcher], one at a time; [now] dates new certificates.
 */
class KeystoreClientIdentityProvider internal constructor(
    private val store: IdentityKeyStore,
    private val aliasPrefix: String,
    private val now: () -> Instant,
    private val dispatcher: CoroutineDispatcher,
) : ClientIdentityProviding {
    constructor(
        aliasPrefix: String = DEFAULT_ALIAS_PREFIX,
        now: () -> Instant = Instant::now,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(AndroidKeyStoreIdentities(), aliasPrefix, now, dispatcher)

    private val mutex = Mutex()

    override suspend fun identity(label: String, commonName: String): ClientIdentity {
        val alias = alias(label)
        return serialized { find(alias) ?: create(alias, commonName) }
    }

    override suspend fun deleteIdentity(label: String) {
        val alias = alias(label)
        serialized { store.delete(alias) }
    }

    /** The Keystore alias of [label]: 1 to 128 printable ASCII characters, as on iOS. */
    private fun alias(label: String): String {
        val printable = label.all { it.code in PRINTABLE }
        if (label.isEmpty() || label.length > MAX_LABEL || !printable) throw ClientIdentityError.InvalidLabel
        return aliasPrefix + label
    }

    /** Runs [action] on [dispatcher] after any earlier call, with Keystore failures as [ClientIdentityError]. */
    private suspend fun <T> serialized(action: () -> T): T = mutex.withLock {
        withContext(dispatcher) {
            try {
                action()
            } catch (_: GeneralSecurityException) {
                throw ClientIdentityError.KeyStoreFailed
            } catch (_: IOException) {
                throw ClientIdentityError.KeyStoreFailed
            } catch (_: ProviderException) {
                throw ClientIdentityError.KeyStoreFailed // the Keystore failed underneath
            }
        }
    }

    /**
     * The identity under [alias], or null. What a creation left when it stopped before storing the
     * certificate (the Keystore's placeholder: [PENDING_SUBJECT], [PENDING_SERIAL]) was never handed
     * out: it is removed.
     */
    private fun find(alias: String): PrivateKeyClientIdentity? {
        val entry = store.entry(alias) ?: return null
        val key = entry as? KeyStore.PrivateKeyEntry
        val chain = key?.certificateChain.orEmpty().mapNotNull { it as? X509Certificate }
        val leaf = chain.firstOrNull()
        if (key == null || leaf == null || chain.size != key.certificateChain.size || isPlaceholder(leaf)) {
            store.delete(alias)
            return null
        }
        return PrivateKeyClientIdentity(key.privateKey, chain)
    }

    private fun isPlaceholder(certificate: X509Certificate): Boolean =
        certificate.subjectX500Principal == PENDING_SUBJECT && certificate.serialNumber == PENDING_SERIAL

    private fun create(alias: String, commonName: String): PrivateKeyClientIdentity {
        val keyPair = try {
            store.generate(alias)
        } catch (_: GeneralSecurityException) {
            throw ClientIdentityError.KeyGenerationFailed
        } catch (_: ProviderException) {
            throw ClientIdentityError.KeyGenerationFailed
        }
        try {
            val publicKey = keyPair.public as? RSAPublicKey ?: throw ClientIdentityError.KeyGenerationFailed
            val rsaKey = RsaPublicKey(
                modulus = Bytes.wrap(publicKey.modulus.toByteArray()),
                exponent = Bytes.wrap(publicKey.publicExponent.toByteArray()),
            )
            val template = SelfSignedCertificateTemplate.clientCertificate(commonName, rsaKey, now())
            store.setCertificate(alias, keyPair.private, template.sign(keyPair.private))
            return find(alias) ?: throw ClientIdentityError.KeyStoreFailed
        } catch (error: Exception) {
            // The new key must not stay behind without its certificate.
            try {
                store.delete(alias)
            } catch (_: Exception) {
                // The first failure is the one to report.
            }
            throw error
        }
    }

    companion object {
        /** Prepended to every label, so these entries never collide with others. */
        const val DEFAULT_ALIAS_PREFIX: String = "app.telemote.client-identity."

        /** The subject of the Keystore's placeholder certificate, until the real one is stored. */
        internal val PENDING_SUBJECT = X500Principal("CN=app.telemote.pending-client-identity")

        /** The serial number of that placeholder. */
        internal val PENDING_SERIAL: BigInteger = BigInteger.ONE

        private const val MAX_LABEL = 128
        private val PRINTABLE = 0x21..0x7E
    }
}

/** The Keystore operations of [KeystoreClientIdentityProvider]; tests use an in-memory store. */
internal interface IdentityKeyStore {
    /** What is stored under [alias], or null. */
    fun entry(alias: String): KeyStore.Entry?

    /**
     * Generates an RSA 2048 key pair under [alias], with a placeholder certificate: subject
     * [KeystoreClientIdentityProvider.PENDING_SUBJECT], serial number
     * [KeystoreClientIdentityProvider.PENDING_SERIAL].
     */
    fun generate(alias: String): KeyPair

    /** Stores [certificate] as the certificate of the key [privateKey] under [alias]. */
    fun setCertificate(alias: String, privateKey: PrivateKey, certificate: X509Certificate)

    /** Deletes what is stored under [alias], if anything. */
    fun delete(alias: String)
}

/** [IdentityKeyStore] on the Android Keystore. */
internal class AndroidKeyStoreIdentities : IdentityKeyStore {
    override fun entry(alias: String): KeyStore.Entry? = keyStore().getEntry(alias, null)

    override fun generate(alias: String): KeyPair =
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, PROVIDER).run {
            initialize(keySpec(alias))
            generateKeyPair()
        }

    override fun setCertificate(alias: String, privateKey: PrivateKey, certificate: X509Certificate) {
        // For a key that is already in the Keystore, this replaces only its certificate.
        keyStore().setKeyEntry(alias, privateKey, null, arrayOf(certificate))
    }

    override fun delete(alias: String) {
        val keyStore = keyStore()
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    companion object {
        private const val PROVIDER = "AndroidKeyStore"
        private const val KEY_SIZE = 2048

        /**
         * An RSA 2048 signing key. SHA-256 with PKCS #1 padding signs the certificate. TLS client
         * authentication signs through raw RSA (digest NONE): for TLS 1.2 the TLS stack hands the key
         * a finished DigestInfo to pad with PKCS #1, for TLS 1.3 a finished PSS block to sign without
         * padding. The key therefore also allows digest NONE and no padding.
         */
        fun keySpec(alias: String): KeyGenParameterSpec =
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setKeySize(KEY_SIZE)
                .setDigests(
                    KeyProperties.DIGEST_NONE,
                    KeyProperties.DIGEST_SHA256,
                    KeyProperties.DIGEST_SHA384,
                    KeyProperties.DIGEST_SHA512,
                )
                .setSignaturePaddings(
                    KeyProperties.SIGNATURE_PADDING_RSA_PKCS1,
                    KeyProperties.SIGNATURE_PADDING_RSA_PSS,
                )
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setCertificateSubject(KeystoreClientIdentityProvider.PENDING_SUBJECT)
                .setCertificateSerialNumber(KeystoreClientIdentityProvider.PENDING_SERIAL)
                .build()
    }
}
