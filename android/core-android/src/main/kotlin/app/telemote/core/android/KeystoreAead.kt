package app.telemote.core.android

import android.content.Context
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.google.crypto.tink.integration.android.AndroidKeystore
import java.io.IOException
import java.security.GeneralSecurityException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The AEAD that seals TV credentials: a Tink AES-256-GCM keyset in the app's private preferences,
 * wrapped by a master key in the Android Keystore ([AndroidKeysetManager]). It is opened on first
 * use, off the main thread, and kept; a failure is thrown, and the next call tries again. Where a
 * device has no usable Keystore, Tink keeps the keyset unwrapped in those preferences.
 *
 * [masterKeyExists] and [build] are the Keystore and Tink; tests replace them.
 */
internal class KeystoreAead(
    private val context: Context,
    private val masterKeyExists: () -> Boolean = { AndroidKeystore.hasKey(MASTER_KEY_ALIAS) },
    private val build: () -> Aead = { buildKeysetAead(context) },
) {
    private val mutex = Mutex()

    @Volatile
    private var opened: Aead? = null

    suspend fun get(): Aead {
        opened?.let { return it }
        return mutex.withLock {
            opened ?: withContext(Dispatchers.IO) { open() }.also { opened = it }
        }
    }

    private fun open(): Aead = try {
        build()
    } catch (error: GeneralSecurityException) {
        replaceOrphanedKeyset(error)
    } catch (error: IOException) {
        replaceOrphanedKeyset(error)
    }

    /**
     * A keyset whose master key is gone (the app's files reached a new phone, where the Keystore has no
     * such key) can never be opened again, so it is replaced and pairing works again. The credentials
     * sealed under it stay, and read as none. Any other failure may pass, so it is thrown.
     */
    private fun replaceOrphanedKeyset(error: Exception): Aead {
        val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        val isOrphaned = preferences.contains(KEYSET_NAME) && !masterKeyExists()
        if (!isOrphaned || !preferences.edit().remove(KEYSET_NAME).commit()) throw error
        return build()
    }

    companion object {
        const val PREFERENCES_NAME: String = "app.telemote.credentials.keyset"
        const val KEYSET_NAME: String = "keyset"
        private const val MASTER_KEY_ALIAS = "app.telemote.credentials.master"
        private const val MASTER_KEY_URI = "android-keystore://" + MASTER_KEY_ALIAS

        /** Opens the keyset in the preferences, or makes it (and the master key) on first use. */
        private fun buildKeysetAead(context: Context): Aead {
            AeadConfig.register()
            return AndroidKeysetManager.Builder()
                .withSharedPref(context, KEYSET_NAME, PREFERENCES_NAME)
                .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                .withMasterKeyUri(MASTER_KEY_URI)
                .build()
                .keysetHandle
                .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        }
    }
}
