package app.telemote.core.android

import app.telemote.core.DeviceId
import app.telemote.core.DeviceListCoding
import app.telemote.core.SavedDevices
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Ported from RemoteCoreTests/DeviceStoreTests.swift: the file store. A damaged file is copied aside
 * (iOS moves it), and DataStore writes the empty list in its place.
 */
@RunWith(RobolectricTestRunner::class)
class DataStoreDeviceStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file: File get() = File(folder.root, DataStoreDeviceStore.FILE_NAME)

    @Test
    fun aMissingFileLoadsAsEmpty() = runTest {
        assertEquals(SavedDevices(), withDeviceStore(folder.root) { it.load() })
    }

    @Test
    fun savesAndLoadsTheList() = runTest {
        val directory = File(folder.root, "Nested/TVs")
        val saved = SavedDevices(
            devices = listOf(FULL_DEVICE, sampleDevice()),
            lastUsedId = FULL_DEVICE.id,
            pendingRemovals = listOf(DeviceId.random()),
        )
        withDeviceStore(directory) { store ->
            store.save(saved)
            assertEquals(saved, store.load())
        }

        // The file holds exactly the list's JSON, and the next launch reads the same list.
        val written = File(directory, DataStoreDeviceStore.FILE_NAME).readBytes()
        assertArrayEquals(DeviceListCoding.encode(saved), written)
        assertEquals(saved, withDeviceStore(directory) { it.load() })
    }

    @Test
    fun aDamagedFileIsKeptAsideAndLoadsAsEmpty() = runTest {
        withDeviceStore(folder.root) { it.save(SavedDevices(listOf(sampleDevice()))) }
        file.writeText("{ not json")

        withDeviceStore(folder.root) { store ->
            assertEquals(SavedDevices(), store.load())
            assertEquals("{ not json", File(folder.root, DataStoreDeviceStore.DAMAGED_FILE_NAME).text())
            assertEquals(SavedDevices(), DeviceListCoding.decode(file.readBytes()))

            store.save(SavedDevices(listOf(FULL_DEVICE)))
            assertEquals(listOf(FULL_DEVICE), store.load().devices)
        }
    }

    @Test
    fun aTooLargeFileCountsAsDamaged() = runTest {
        file.writeBytes(ByteArray(DeviceListCoding.MAXIMUM_BYTES + 10) { ' '.code.toByte() })
        assertEquals(SavedDevices(), withDeviceStore(folder.root) { it.load() })
        assertTrue(File(folder.root, DataStoreDeviceStore.DAMAGED_FILE_NAME).exists())
    }

    @Test
    fun anEmptyFileCountsAsDamaged() = runTest {
        file.writeBytes(ByteArray(0))
        assertEquals(SavedDevices(), withDeviceStore(folder.root) { it.load() })
    }
}
