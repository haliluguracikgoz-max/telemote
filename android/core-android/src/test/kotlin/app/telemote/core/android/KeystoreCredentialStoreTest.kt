package app.telemote.core.android

import app.telemote.core.Bytes
import app.telemote.core.CredentialCoding
import app.telemote.core.CredentialStoreError
import app.telemote.core.DeviceCredentials
import app.telemote.core.DeviceId
import com.google.crypto.tink.Aead
import java.io.File
import java.security.GeneralSecurityException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The Keystore credential store. Robolectric has no Android Keystore, so the tests seal with an AEAD
 * in memory, as the Keystore-wrapped keyset gives the app; the last test runs the real factory, where
 * Tink falls back to an unwrapped keyset.
 */
@RunWith(RobolectricTestRunner::class)
class KeystoreCredentialStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val tv = DeviceId("tv-1")
    private val other = DeviceId("tv-2")
    private val secrets = DeviceCredentials(
        token = "token-value",
        clientKey = "client-key",
        pinnedCertificateSha256 = Bytes.of(ByteArray(32) { 7 }),
        extras = mapOf("pairingID" to "42"),
    )

    private val file: File get() = File(folder.root, KeystoreCredentialStore.FILE_NAME)

    /** Runs [block] with a store over the test folder, sealed with [aead], then closes it. */
    private suspend fun <T> withStore(aead: Aead, block: suspend (KeystoreCredentialStore) -> T): T =
        withStore({ aead }, block)

    private suspend fun <T> withStore(
        aead: suspend () -> Aead,
        block: suspend (KeystoreCredentialStore) -> T,
    ): T {
        val scope = StoreScope()
        try {
            return block(KeystoreCredentialStore.create(folder.root, scope.scope, aead))
        } finally {
            scope.close()
        }
    }

    private fun sealedFile(): SealedCredentials = checkNotNull(SealedCredentialsSerializer.decode(file.readBytes()))

    @Test
    fun savesReadsAndDeletes() = runTest {
        withStore(newAead()) { store ->
            assertNull(store.credentials(tv))
            store.setCredentials(secrets, tv)
            assertEquals(secrets, store.credentials(tv))
            assertNull(store.credentials(other))
            store.setCredentials(null, tv)
            assertNull(store.credentials(tv))
        }
        assertEquals(SealedCredentials.EMPTY, sealedFile())
    }

    @Test
    fun theSecretsAreSealedOnDisk() = runTest {
        val aead = newAead()
        withStore(aead) { it.setCredentials(secrets, tv) }
        val text = file.text()
        for (secret in listOf("token-value", "client-key", "pairingID")) {
            assertFalse(secret, text.contains(secret))
        }
        assertEquals(setOf("tv-1"), sealedFile().entries.keys)
        // The next launch opens them again.
        assertEquals(secrets, withStore(aead) { it.credentials(tv) })
    }

    @Test
    fun anEntryMovedToAnotherTVNeverOpens() = runTest {
        val aead = newAead()
        withStore(aead) { it.setCredentials(secrets, tv) }
        val sealed = sealedFile()
        val moved = sealed.with(other.rawValue, checkNotNull(sealed.entries["tv-1"]))
        file.writeBytes(SealedCredentialsSerializer.encode(moved))

        withStore(aead) { store ->
            assertNull(store.credentials(other))
            assertEquals(secrets, store.credentials(tv))
        }
    }

    /** Pair once (#21): secrets the key cannot open read as none, but nothing deletes them. */
    @Test
    fun anEntryUnderALostKeyReadsAsNoneAndStays() = runTest {
        val original = newAead()
        withStore(original) { it.setCredentials(secrets, tv) }
        val before = sealedFile().entries["tv-1"]

        withStore(newAead()) { store ->
            assertNull(store.credentials(tv))
            store.setCredentials(secrets.copy(token = "token-other"), other)
        }
        assertEquals(before, sealedFile().entries["tv-1"])
        assertEquals(secrets, withStore(original) { it.credentials(tv) })
    }

    @Test
    fun aKeystoreFailureIsUnavailableUntilItPasses() = runTest {
        val aead = newAead()
        var asked = 0
        var failing = true
        val flaky: suspend () -> Aead = {
            asked += 1
            if (failing) throw GeneralSecurityException("keystore busy")
            aead
        }
        withStore(aead) { it.setCredentials(secrets, tv) }

        withStore(flaky) { store ->
            // A TV with nothing stored needs no key.
            assertNull(store.credentials(other))
            assertEquals(0, asked)
            assertUnavailable { store.credentials(tv) }
            assertUnavailable { store.setCredentials(secrets, other) }
            // Removing a TV needs no key either.
            store.setCredentials(null, other)

            failing = false
            assertEquals(secrets, store.credentials(tv))
        }
        assertEquals(setOf("tv-1"), sealedFile().entries.keys)
    }

    @Test
    fun removeAllDeletesEveryTV() = runTest {
        withStore(newAead()) { store ->
            store.setCredentials(secrets, tv)
            store.setCredentials(secrets, other)
            store.removeAll()
            assertNull(store.credentials(tv))
            assertNull(store.credentials(other))
        }
        assertEquals(SealedCredentials.EMPTY, sealedFile())
    }

    @Test
    fun oversizedCredentialsAreRefused() = runTest {
        val huge = DeviceCredentials(extras = mapOf("blob" to "a".repeat(CredentialCoding.MAXIMUM_BYTES)))
        withStore(newAead()) { store ->
            try {
                store.setCredentials(huge, tv)
                fail("Oversized credentials were stored")
            } catch (_: CredentialStoreError.TooLarge) {
                // Expected.
            }
            assertNull(store.credentials(tv))
        }
    }

    @Test
    fun aDamagedFileIsKeptAside() = runTest {
        file.writeText("{ not json")
        withStore(newAead()) { store ->
            assertNull(store.credentials(tv))
            store.setCredentials(secrets, tv)
            assertEquals(secrets, store.credentials(tv))
        }
        assertEquals("{ not json", File(folder.root, KeystoreCredentialStore.DAMAGED_FILE_NAME).text())
    }

    /** The store the app makes: the next launch (a new store and key handle) opens what this one sealed. */
    @Test
    fun theAppStoreOpensItsSecretsAtTheNextLaunch() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val first = StoreScope()
        KeystoreCredentialStore.create(context, first.scope).setCredentials(secrets, tv)
        first.close()

        val next = StoreScope()
        assertEquals(secrets, KeystoreCredentialStore.create(context, next.scope).credentials(tv))
        next.close()
        val stored = File(context.filesDir, "datastore/" + KeystoreCredentialStore.FILE_NAME)
        assertFalse(stored.text().contains("token-value"))
    }

    private suspend fun assertUnavailable(block: suspend () -> Unit) {
        try {
            block()
            fail("The store was available")
        } catch (error: CredentialStoreError.Unavailable) {
            assertTrue(error.cause is GeneralSecurityException)
        }
    }
}
