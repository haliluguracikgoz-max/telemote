package app.telemote.backend

import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The encrypted session file, with a Tink AES-256-GCM key made in the test instead of the Keystore.
 * Tink reads the Android API level for its cipher parameters, so these run under Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
class EncryptedTokenStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val session = Fixture.session(serverTime = Fixture.observation)

    private fun newKey(): Aead {
        AeadConfig.register()
        return KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM, RegistryConfiguration.get())
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    private fun sessionFile(): File = File(folder.root, "telemote/backend-session.bin")

    /** Runs [block] with a store in [file]; the store's scope ends afterwards, as when the process ends. */
    private suspend fun <T> withStore(file: File, aead: () -> Aead, block: suspend (EncryptedTokenStore) -> T): T {
        val job = Job()
        val store = EncryptedTokenStore.create(file, CoroutineScope(Dispatchers.IO + job), aead)
        try {
            return block(store)
        } finally {
            job.cancelAndJoin()
        }
    }

    private fun ByteArray.contains(part: ByteArray): Boolean =
        (0..size - part.size).any { start -> part.indices.all { this[start + it] == part[it] } }

    @Test
    fun theSessionIsStoredEncrypted() = backendTest {
        val file = sessionFile()
        val key = newKey()

        withStore(file, { key }) { store ->
            assertNull(store.load())
            store.save(session)
            assertEquals(session, store.load())
        }

        val bytes = file.readBytes()
        assertTrue(bytes.isNotEmpty())
        for (secret in listOf("access-1", "refresh-1", "user@example.com", "user-1", "accessToken")) {
            assertTrue(secret, !bytes.contains(secret.encodeToByteArray()))
        }
        withStore(file, { key }) { store -> assertEquals(session, store.load()) }
    }

    @Test
    fun clearingLeavesNoSession() = backendTest {
        val file = sessionFile()
        val key = newKey()

        withStore(file, { key }) { store ->
            store.save(session)
            store.clear()
            assertNull(store.load())
        }

        assertEquals(0L, file.length())
        withStore(file, { key }) { store -> assertNull(store.load()) }
    }

    @Test
    fun aSessionUnderAnotherKeyStartsSignedOut() = backendTest {
        val file = sessionFile()
        withStore(file, ::newKey) { store -> store.save(session) }
        val key = newKey()

        withStore(file, { key }) { store ->
            assertNull(store.load())
            store.save(session)
            assertEquals(session, store.load())
        }
    }

    @Test
    fun aDamagedOrMisboundFileStartsSignedOut() = backendTest {
        val key = newKey()
        val files = listOf(
            ByteArray(64) { it.toByte() },
            key.encrypt("""{"accessToken":1}""".encodeToByteArray(), EncryptedTokenStore.associatedData),
            key.encrypt(StoredSessionCoding.encode(session), "another.purpose".encodeToByteArray()),
        )
        for ((index, contents) in files.withIndex()) {
            val file = File(folder.root, "damaged-$index.bin")
            file.writeBytes(contents)

            withStore(file, { key }) { store -> assertNull("file $index", store.load()) }
        }
    }

    @Test
    fun anUnavailableKeyFailsTheReadAndKeepsTheSession() = backendTest {
        val file = sessionFile()
        val key = newKey()
        withStore(file, { key }) { store -> store.save(session) }
        val saved = file.readBytes()
        val attempts = AtomicInteger()
        val lockedOnce: () -> Aead = {
            if (attempts.incrementAndGet() == 1) throw GeneralSecurityException("The key is not available yet")
            key
        }

        withStore(file, lockedOnce) { store ->
            val failure = runCatching { store.load() }.exceptionOrNull()

            assertTrue(failure.toString(), failure is IOException)
            assertArrayEquals(saved, file.readBytes())
            assertEquals(session, store.load())
        }
    }

    @Test
    fun theClientRestoresTheUserFromTheStore() = backendTest {
        val file = sessionFile()
        val key = newKey()
        withStore(file, { key }) { store -> store.save(session) }

        withStore(file, { key }) { store ->
            val client = BackendClient(BackendConfiguration("https://api.example.test", "1.2.3", "45"), store, Fixture.clock)

            assertEquals(Fixture.user, client.storedUser())
            assertEquals(Fixture.observation, client.storedServerTime())
        }
    }
}
