// Ported from the Keychain tests of ios/Packages/Transport/Tests/TransportTests/Integration/
// AppleTransportIntegrationTests.swift (keychainIdentitiesPersistUntilDeleted,
// identitiesUnderDifferentLabelsStayApart), on an in-memory store: the JVM has no Android Keystore.
// The Keystore itself is covered by AndroidKeyStoreIdentitiesTest.
package app.telemote.transport.android

import app.telemote.transport.ClientIdentity
import app.telemote.transport.ClientIdentityError
import app.telemote.transport.TlsClientIdentity
import app.telemote.transport.X509
import java.io.IOException
import java.math.BigInteger
import java.security.InvalidAlgorithmParameterException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.Signature
import java.security.UnrecoverableEntryException
import java.security.cert.X509Certificate
import java.time.Instant
import javax.security.auth.x500.X500Principal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeystoreClientIdentityProviderTest {
    private val now = Instant.parse("2026-12-16T10:00:00Z")
    private val store = InMemoryKeyStore()
    private val provider = KeystoreClientIdentityProvider(store, PREFIX, { now }, Dispatchers.IO)

    private fun certificate(identity: ClientIdentity): X509Certificate = TestKeys.parse(identity.certificateDer)

    @Test
    fun identitiesPersistUntilDeleted() = runTest {
        val created = provider.identity("persisted", "Telemote test persisted")
        val found = provider.identity("persisted", "ignored")
        assertEquals(created.certificateDer, found.certificateDer)
        assertEquals(256, X509.rsaPublicKey(created.certificateDer).modulus.size)
        assertEquals(setOf(PREFIX + "persisted"), store.aliases)
        provider.deleteIdentity("persisted")
        assertTrue(store.aliases.isEmpty())
        val replaced = provider.identity("persisted", "new")
        assertNotEquals(created.certificateDer, replaced.certificateDer)
        assertEquals(2, store.generated)
    }

    /** Each label has its own identity, and deleting one leaves the others alone. */
    @Test
    fun identitiesUnderDifferentLabelsStayApart() = runTest {
        val first = provider.identity("apart-a", "Telemote test apart-a")
        val second = provider.identity("apart-b", "Telemote test apart-b")
        assertNotEquals(first.certificateDer, second.certificateDer)
        provider.deleteIdentity("apart-a")
        assertEquals(second.certificateDer, provider.identity("apart-b", "ignored").certificateDer)
        val recreated = provider.identity("apart-a", "again")
        assertNotEquals(first.certificateDer, recreated.certificateDer)
        assertNotEquals(second.certificateDer, recreated.certificateDer)
    }

    /** The iOS profile: CN only, issuer = subject, v3, a positive 128-bit serial, from a day ago for 20 years, signed by its own key. */
    @Test
    fun certificatesHaveTheTelemoteProfile() = runTest {
        val identity = provider.identity("profile", "Telemote")
        val certificate = certificate(identity)
        assertEquals(X500Principal("CN=Telemote"), certificate.subjectX500Principal)
        assertEquals(certificate.subjectX500Principal, certificate.issuerX500Principal)
        assertEquals(3, certificate.version)
        assertEquals("SHA256withRSA", certificate.sigAlgName)
        assertEquals(Instant.parse("2026-12-15T10:00:00Z"), certificate.notBefore.toInstant())
        assertEquals(Instant.parse("2046-12-15T10:00:00Z"), certificate.notAfter.toInstant())
        assertTrue(certificate.serialNumber.signum() > 0 && certificate.serialNumber.bitLength() <= 127)
        assertTrue(certificate.criticalExtensionOIDs.isNullOrEmpty() && certificate.nonCriticalExtensionOIDs.isNullOrEmpty())
        certificate.verify(certificate.publicKey)
    }

    /** The TLS stack gets the certificate and the key it was made for. */
    @Test
    fun identitiesPresentTheirKeyToTls() = runTest {
        val identity = provider.identity("tls", "Telemote") as TlsClientIdentity
        val keys = identity.keyManager
        val alias = keys.chooseClientAlias(arrayOf("RSA"), null, null)
        val chain = keys.getCertificateChain(alias)
        assertEquals(listOf(certificate(identity)), chain.toList())
        val message = "CertificateVerify".toByteArray()
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(keys.getPrivateKey(alias))
            update(message)
            sign()
        }
        val verifier = Signature.getInstance("SHA256withRSA").apply {
            initVerify(chain.single().publicKey)
            update(message)
        }
        assertTrue(verifier.verify(signature))
    }

    @Test
    fun labelsAreOneTo128PrintableCharacters() = runTest {
        for (label in listOf("", " ", "a b", "tab\t", "line\n", "é", "\u0000", "\u007F", "x".repeat(129))) {
            assertThrows<ClientIdentityError.InvalidLabel> { provider.identity(label, "Telemote") }
            assertThrows<ClientIdentityError.InvalidLabel> { provider.deleteIdentity(label) }
        }
        assertEquals(0, store.generated)
        provider.identity("x".repeat(128), "Telemote")
        provider.identity("!~", "Telemote")
        assertEquals(setOf(PREFIX + "x".repeat(128), PREFIX + "!~"), store.aliases)
    }

    /** A creation that stopped before its certificate was stored left the Keystore's placeholder: replaced. */
    @Test
    fun anInterruptedCreationIsReplaced() = runTest {
        store.generate(PREFIX + "half")
        val identity = provider.identity("half", "Telemote")
        assertEquals(X500Principal("CN=Telemote"), certificate(identity).subjectX500Principal)
        assertEquals(2, store.generated)
        assertEquals(setOf(PREFIX + "half"), store.aliases)
    }

    /** Only the placeholder's subject and serial number together mark a leftover: a TV may know any other certificate. */
    @Test
    fun aCertificateNamedLikeThePlaceholderIsKept() = runTest {
        val named = provider.identity("named", InMemoryKeyStore.PENDING_COMMON_NAME)
        assertNotEquals(BigInteger.ONE, certificate(named).serialNumber)
        assertEquals(named.certificateDer, provider.identity("named", "Telemote").certificateDer)
        assertEquals(1, store.generated)
    }

    @Test
    fun anEntryThatIsNotAKeyIsReplaced() = runTest {
        val stray = TestKeys.certificate("stray", byteArrayOf(7), TestKeys.signer.public, TestKeys.signer.private)
        store.put(PREFIX + "stray", KeyStore.TrustedCertificateEntry(stray))
        val identity = provider.identity("stray", "Telemote")
        assertEquals(X500Principal("CN=Telemote"), certificate(identity).subjectX500Principal)
        assertEquals(1, store.generated)
    }

    @Test
    fun aKeyThatCannotBeMadeLeavesNothing() = runTest {
        store.generateFailure = ProviderException("Keystore operation failed")
        assertThrows<ClientIdentityError.KeyGenerationFailed> { provider.identity("unmade", "Telemote") }
        store.generateFailure = InvalidAlgorithmParameterException("unsupported key size")
        assertThrows<ClientIdentityError.KeyGenerationFailed> { provider.identity("unmade", "Telemote") }
        assertTrue(store.aliases.isEmpty())
        store.generateFailure = null
        provider.identity("unmade", "Telemote")
        assertEquals(setOf(PREFIX + "unmade"), store.aliases)
    }

    @Test
    fun aKeyThatCannotSignLeavesNothing() = runTest {
        store.unusableKeys = true
        assertThrows<ClientIdentityError.SigningFailed> { provider.identity("unsigned", "Telemote") }
        assertTrue(store.aliases.isEmpty())
    }

    @Test
    fun aCertificateThatCannotBeStoredLeavesNothing() = runTest {
        store.certificateFailure = KeyStoreException("system error")
        assertThrows<ClientIdentityError.KeyStoreFailed> { provider.identity("unsaved", "Telemote") }
        assertTrue(store.aliases.isEmpty())
        store.certificateFailure = ProviderException("Keystore operation failed")
        assertThrows<ClientIdentityError.KeyStoreFailed> { provider.identity("unsaved", "Telemote") }
        assertTrue(store.aliases.isEmpty())
    }

    /** Decision 10: a Keystore that fails is reported, and the identity a TV knows survives it. */
    @Test
    fun aFailingKeystoreNeverReplacesAnIdentity() = runTest {
        val paired = provider.identity("paired", "Telemote")
        for (failure in listOf(UnrecoverableEntryException("cannot read"), ProviderException("busy"), IOException("binder died"))) {
            store.entryFailure = failure
            assertThrows<ClientIdentityError.KeyStoreFailed> { provider.identity("paired", "Telemote") }
        }
        store.entryFailure = null
        assertEquals(paired.certificateDer, provider.identity("paired", "Telemote").certificateDer)
        assertEquals(1, store.generated)
    }

    @Test
    fun deletingWhatIsMissingIsFineAndFailuresAreReported() = runTest {
        provider.deleteIdentity("never-made")
        provider.identity("kept", "Telemote")
        store.deleteFailure = KeyStoreException("system error")
        assertThrows<ClientIdentityError.KeyStoreFailed> { provider.deleteIdentity("kept") }
        assertEquals(setOf(PREFIX + "kept"), store.aliases)
    }

    /** Calls run one at a time: callers that ask together get the same, single identity. */
    @Test
    fun concurrentCallsMakeOneIdentity() = runTest {
        val identities = coroutineScope {
            List(8) { async(Dispatchers.IO) { provider.identity("shared", "Telemote") } }.awaitAll()
        }
        assertEquals(1, identities.map { it.certificateDer }.toSet().size)
        assertEquals(1, store.generated)
    }

    private companion object {
        const val PREFIX = "app.telemote.transport-tests."
    }
}
