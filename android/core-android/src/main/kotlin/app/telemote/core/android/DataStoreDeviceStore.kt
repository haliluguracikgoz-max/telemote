package app.telemote.core.android

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import app.telemote.core.DeviceListCoding
import app.telemote.core.DeviceStore
import app.telemote.core.SavedDevices
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first

/**
 * The saved TVs ([DeviceStore]) in DataStore, the twin of iOS `JSONFileDeviceStore`: the versioned
 * JSON of [DeviceListCoding] in one file, [FILE_NAME]. Writes are atomic. A damaged or oversized file
 * is copied to [DAMAGED_FILE_NAME] and loads as an empty list, so the app never gets stuck; the
 * credentials, in their own file, stay.
 *
 * DataStore allows one store per file in a process: create it once, in the composition root. Unlike
 * iOS, nothing is read at launch: the app calls `DeviceRepository.load()`.
 */
class DataStoreDeviceStore private constructor(private val dataStore: DataStore<SavedDevices>) : DeviceStore {
    override suspend fun load(): SavedDevices = dataStore.data.first()

    override suspend fun save(devices: SavedDevices) {
        dataStore.updateData { devices }
    }

    companion object {
        const val FILE_NAME: String = "devices.json"
        const val DAMAGED_FILE_NAME: String = "devices.damaged.json"

        /**
         * The store in the app's private files (`files/datastore`). [scope] does the file work: a scope
         * on `Dispatchers.IO` that lives as long as the process.
         */
        fun create(context: Context, scope: CoroutineScope): DataStoreDeviceStore =
            create(dataStoreDirectory(context), scope)

        /** The store in [directory], which is made when the list is first written. */
        fun create(directory: File, scope: CoroutineScope): DataStoreDeviceStore {
            val file = File(directory, FILE_NAME)
            val dataStore = DataStoreFactory.create(
                serializer = SavedDevicesSerializer,
                corruptionHandler = ReplaceFileCorruptionHandler {
                    keepAside(file, File(directory, DAMAGED_FILE_NAME))
                    SavedDevices()
                },
                scope = scope,
                produceFile = { file },
            )
            return DataStoreDeviceStore(dataStore)
        }
    }
}

/** [DeviceListCoding] for DataStore. A list that does not decode, or is too large, is damaged. */
internal object SavedDevicesSerializer : Serializer<SavedDevices> {
    override val defaultValue: SavedDevices = SavedDevices()

    override suspend fun readFrom(input: InputStream): SavedDevices =
        DeviceListCoding.decode(input.readAtMost(DeviceListCoding.MAXIMUM_BYTES + 1))
            ?: throw CorruptionException("The saved TV list does not decode")

    override suspend fun writeTo(t: SavedDevices, output: OutputStream) {
        output.write(DeviceListCoding.encode(t))
    }
}
