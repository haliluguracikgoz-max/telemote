package app.telemote.core.android

import android.content.Context
import com.google.crypto.tink.Aead
import java.io.IOException
import java.security.GeneralSecurityException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The keyset behind the credential store. Robolectric has no Android Keystore, so the recovery
 * tests stand in for the Keystore and Tink; the last test opens the real keyset, which Tink then
 * keeps unwrapped.
 */
@RunWith(RobolectricTestRunner::class)
class KeystoreAeadTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val preferences = context.getSharedPreferences(KeystoreAead.PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val aead: Aead = newAead()

    private val hasKeyset: Boolean get() = preferences.contains(KeystoreAead.KEYSET_NAME)

    private fun storeKeyset() {
        check(preferences.edit().putString(KeystoreAead.KEYSET_NAME, "0a0b0c").commit())
    }

    /** The app's files reached a new phone without the Keystore key: a new keyset, so pairing works. */
    @Test
    fun aKeysetWhoseMasterKeyIsGoneIsReplaced() = runTest {
        storeKeyset()
        var builds = 0
        val keystore = KeystoreAead(
            context,
            masterKeyExists = { false },
            build = {
                builds += 1
                if (hasKeyset) throw GeneralSecurityException("cannot open the keyset") else aead
            },
        )
        assertSame(aead, keystore.get())
        assertEquals(2, builds)
        assertFalse(hasKeyset)
        // Opened once, then kept.
        assertSame(aead, keystore.get())
        assertEquals(2, builds)
    }

    /** A Keystore that fails now may pass later: the keyset stays, and the next call tries again. */
    @Test
    fun aKeysetWhoseMasterKeyExistsIsNeverReplaced() = runTest {
        storeKeyset()
        var failing = true
        val keystore = KeystoreAead(
            context,
            masterKeyExists = { true },
            build = { if (failing) throw GeneralSecurityException("keystore busy") else aead },
        )
        try {
            keystore.get()
            fail("The keyset opened")
        } catch (_: GeneralSecurityException) {
            // Expected.
        }
        assertTrue(hasKeyset)
        failing = false
        assertSame(aead, keystore.get())
    }

    @Test
    fun withoutAKeysetAFailureIsThrown() = runTest {
        val keystore = KeystoreAead(context, masterKeyExists = { false }, build = { throw IOException("disk full") })
        try {
            keystore.get()
            fail("The keyset opened")
        } catch (_: IOException) {
            // Expected.
        }
    }

    @Test
    fun theKeysetIsKeptForTheNextLaunch() = runTest {
        val sealed = KeystoreAead(context).get().encrypt(byteArrayOf(1, 2, 3), byteArrayOf(9))
        assertTrue(hasKeyset)
        // A new process opens the same keyset.
        assertArrayEquals(byteArrayOf(1, 2, 3), KeystoreAead(context).get().decrypt(sealed, byteArrayOf(9)))
    }
}
