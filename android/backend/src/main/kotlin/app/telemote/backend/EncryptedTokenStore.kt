package app.telemote.backend

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.ProviderException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Keeps the session in a DataStore file, encrypted with Tink AEAD (AES-256-GCM) under a keyset that
 * an Android Keystore master key wraps (ADR 0005 §6). The file lives in `noBackupFilesDir` and the
 * app sets `allowBackup="false"`, so the session never leaves the device, as the iOS Keychain item
 * is this-device-only. The tokens and the email address are stored only here.
 *
 * DataStore allows one store per file in a process: make one with [create] in the composition root
 * and share it.
 */
class EncryptedTokenStore internal constructor(private val dataStore: DataStore<SessionRecord>) : TokenStore {
    override suspend fun load(): StoredSession? = dataStore.data.first().session

    override suspend fun save(session: StoredSession) {
        // A rotated refresh token that is not stored ends the session later: finish the write.
        withContext(NonCancellable) { dataStore.updateData { SessionRecord(session) } }
    }

    override suspend fun clear() {
        withContext(NonCancellable) { dataStore.updateData { SessionRecord(null) } }
    }

    /** What the DataStore holds: the session, or none. */
    internal data class SessionRecord(val session: StoredSession?) {
        override fun toString(): String = "SessionRecord(${session?.user?.id})"
    }

    companion object {
        /** The session file, under `noBackupFilesDir`. */
        internal const val FILE_NAME = "telemote/backend-session.bin"
        /** Binds every ciphertext to its purpose, so it cannot be swapped with another Tink ciphertext. */
        internal val associatedData = "app.telemote.backend.session.v1".encodeToByteArray()
        private const val KEYSET_NAME = "backend_session_keyset"
        private const val KEYSET_PREFERENCES = "app.telemote.backend.keysets"
        private const val MASTER_KEY_URI = "android-keystore://app.telemote.backend.master"

        /**
         * The app's store. Nothing touches the disk or the Keystore here: the keyset is read (or
         * made) on the first load or save, on DataStore's own I/O thread.
         */
        fun create(context: Context): EncryptedTokenStore {
            val appContext = context.applicationContext
            val file = File(appContext.noBackupFilesDir, FILE_NAME)
            return create(file, CoroutineScope(Dispatchers.IO + SupervisorJob())) { keystoreAead(appContext) }
        }

        /** A store in [file], encrypted with the AEAD [aead] makes when first needed. */
        internal fun create(file: File, scope: CoroutineScope, aead: () -> Aead): EncryptedTokenStore {
            val serializer = SessionSerializer(lazy(aead))
            val dataStore = DataStoreFactory.create(
                serializer = serializer,
                // A file that cannot be read (another device's key, a damaged file): start signed out.
                corruptionHandler = ReplaceFileCorruptionHandler { SessionRecord(null) },
                scope = scope,
                produceFile = { file },
            )
            return EncryptedTokenStore(dataStore)
        }

        private fun keystoreAead(context: Context): Aead {
            AeadConfig.register()
            val keysetHandle = AndroidKeysetManager.Builder()
                .withSharedPref(context, KEYSET_NAME, KEYSET_PREFERENCES)
                .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                .withMasterKeyUri(MASTER_KEY_URI)
                .build()
                .keysetHandle
            return keysetHandle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        }
    }

    /** Encrypts the session's JSON; an empty file means no session. */
    private class SessionSerializer(private val aead: Lazy<Aead>) : Serializer<SessionRecord> {
        override val defaultValue = SessionRecord(null)

        override suspend fun readFrom(input: InputStream): SessionRecord {
            val ciphertext = input.readBytes()
            if (ciphertext.isEmpty()) return defaultValue
            val primitive = primitive()
            val plaintext = try {
                primitive.decrypt(ciphertext, associatedData)
            } catch (error: GeneralSecurityException) {
                // Encrypted under another key (the keyset is gone): the session is lost.
                throw CorruptionException("The session cannot be decrypted", error)
            }
            return try {
                SessionRecord(StoredSessionCoding.decode(plaintext))
            } catch (error: IllegalArgumentException) {
                // Unreadable leftovers (an older format): start signed out.
                throw CorruptionException("The session cannot be read", error)
            }
        }

        override suspend fun writeTo(t: SessionRecord, output: OutputStream) {
            val session = t.session ?: return
            val ciphertext = try {
                primitive().encrypt(StoredSessionCoding.encode(session), associatedData)
            } catch (error: GeneralSecurityException) {
                throw IOException("The session cannot be encrypted", error)
            }
            output.write(ciphertext)
        }

        /**
         * The AEAD. When the Keystore cannot give it now, reading fails without touching the file,
         * as the iOS Keychain does before the first unlock: the next read tries again.
         */
        private fun primitive(): Aead =
            try {
                aead.value
            } catch (error: GeneralSecurityException) {
                throw IOException("The session key is unavailable", error)
            } catch (error: ProviderException) {
                throw IOException("The session key is unavailable", error)
            }
    }
}
