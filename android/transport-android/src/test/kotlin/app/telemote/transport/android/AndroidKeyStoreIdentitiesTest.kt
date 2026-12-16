package app.telemote.transport.android

import android.security.keystore.KeyProperties
import app.telemote.transport.ClientIdentityError
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The Android Keystore side. Robolectric has no Android Keystore, so these check the key the provider
 * asks for, and that a missing Keystore is reported rather than worked around.
 */
@RunWith(RobolectricTestRunner::class)
class AndroidKeyStoreIdentitiesTest {
    /**
     * RSA 2048 for signing only: SHA-256 with PKCS #1 for the certificate, and digest NONE with PKCS #1
     * or no padding for TLS client authentication (TLS 1.2 and TLS 1.3), never encryption.
     */
    @Test
    fun keysAreRsa2048ForTheCertificateAndTls() {
        val spec = AndroidKeyStoreIdentities.keySpec("app.telemote.client-identity.tv")
        assertEquals("app.telemote.client-identity.tv", spec.keystoreAlias)
        assertEquals(KeyProperties.PURPOSE_SIGN, spec.purposes)
        assertEquals(2048, spec.keySize)
        assertTrue(spec.digests.toSet().containsAll(setOf(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)))
        assertEquals(
            setOf(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS),
            spec.signaturePaddings.toSet(),
        )
        assertArrayEquals(arrayOf(KeyProperties.ENCRYPTION_PADDING_NONE), spec.encryptionPaddings)
        assertEquals(KeystoreClientIdentityProvider.PENDING_SUBJECT, spec.certificateSubject)
        assertEquals(KeystoreClientIdentityProvider.PENDING_SERIAL, spec.certificateSerialNumber)
        assertFalse(spec.isUserAuthenticationRequired)
        assertFalse(spec.isStrongBoxBacked)
    }

    @Test
    fun withoutAKeystoreTheProviderFails() = runTest {
        val provider = KeystoreClientIdentityProvider()
        assertThrows<ClientIdentityError.KeyStoreFailed> { provider.identity("tv", "Telemote") }
        assertThrows<ClientIdentityError.KeyStoreFailed> { provider.deleteIdentity("tv") }
        assertThrows<ClientIdentityError.InvalidLabel> { provider.identity("", "Telemote") }
    }
}
