package app.telemote.core.android

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import app.telemote.core.Bytes
import app.telemote.core.CredentialCoding
import app.telemote.core.CredentialStore
import app.telemote.core.CredentialStoreError
import app.telemote.core.DeviceCredentials
import app.telemote.core.DeviceId
import com.google.crypto.tink.Aead
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first

/**
 * The [CredentialStore] of the app, the twin of iOS `KeychainCredentialStore`. Each TV's credentials
 * ([CredentialCoding] JSON) are sealed with AES-256-GCM (Tink AEAD, bound to the TV's id) under a
 * keyset that a master key in the Android Keystore wraps, and the sealed entries live in DataStore
 * ([FILE_NAME]).
 *
 * Nothing here deletes a TV's secrets on its own (pair once, #21): an entry that does not open reads
 * as no credentials, but stays until the TV is paired again or removed. When the Keystore or the
 * file fails, reads and writes throw [CredentialStoreError.Unavailable], and the next call tries
 * again; credentials too large to store throw [CredentialStoreError.TooLarge].
 *
 * Create one store per process, in the composition root.
 */
class KeystoreCredentialStore internal constructor(
    private val dataStore: DataStore<SealedCredentials>,
    private val aead: suspend () -> Aead,
) : CredentialStore {
    override suspend fun credentials(device: DeviceId): DeviceCredentials? {
        val sealed = available { dataStore.data.first() }.entries[device.rawValue] ?: return null
        val cipher = available { aead() }
        val opened = try {
            cipher.decrypt(sealed.toByteArray(), associatedData(device))
        } catch (_: GeneralSecurityException) {
            // Sealed under a key that is gone, or for another TV: no credentials, and the entry stays.
            return null
        }
        return CredentialCoding.decode(opened)
    }

    override suspend fun setCredentials(credentials: DeviceCredentials?, device: DeviceId) {
        if (credentials == null) {
            available { dataStore.updateData { it.without(device.rawValue) } }
            return
        }
        val plaintext = CredentialCoding.encode(credentials)
        val sealed = available { aead().encrypt(plaintext, associatedData(device)) }
        available { dataStore.updateData { it.with(device.rawValue, Bytes.wrap(sealed)) } }
    }

    /** Deletes the credentials of every TV, when the account is deleted (iOS `removeAll`). */
    suspend fun removeAll() {
        available { dataStore.updateData { SealedCredentials.EMPTY } }
    }

    companion object {
        const val FILE_NAME: String = "credentials.json"
        const val DAMAGED_FILE_NAME: String = "credentials.damaged.json"

        /**
         * The store in the app's private files (`files/datastore`), sealed with the app's Keystore key.
         * [scope] does the file work: a scope on `Dispatchers.IO` that lives as long as the process.
         */
        fun create(context: Context, scope: CoroutineScope): KeystoreCredentialStore {
            val keystore = KeystoreAead(context.applicationContext)
            return create(dataStoreDirectory(context), scope) { keystore.get() }
        }

        /** The store in [directory], sealed with the AEAD that [aead] returns. */
        internal fun create(directory: File, scope: CoroutineScope, aead: suspend () -> Aead): KeystoreCredentialStore {
            val file = File(directory, FILE_NAME)
            val dataStore = DataStoreFactory.create(
                serializer = SealedCredentialsSerializer,
                corruptionHandler = ReplaceFileCorruptionHandler {
                    keepAside(file, File(directory, DAMAGED_FILE_NAME))
                    SealedCredentials.EMPTY
                },
                scope = scope,
                produceFile = { file },
            )
            return KeystoreCredentialStore(dataStore, aead)
        }

        /** Binds an entry to its TV, so an entry moved under another id never opens. */
        private fun associatedData(device: DeviceId): ByteArray =
            ("telemote.credentials|" + device.rawValue).toByteArray(Charsets.UTF_8)

        /** Runs [block]; a Keystore, crypto or file failure becomes [CredentialStoreError.Unavailable]. */
        private inline fun <T> available(block: () -> T): T = try {
            block()
        } catch (error: GeneralSecurityException) {
            throw CredentialStoreError.Unavailable(error)
        } catch (error: IOException) {
            throw CredentialStoreError.Unavailable(error)
        } catch (error: ProviderException) {
            throw CredentialStoreError.Unavailable(error)
        }
    }
}
