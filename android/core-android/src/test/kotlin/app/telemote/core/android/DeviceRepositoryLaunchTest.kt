package app.telemote.core.android

import app.telemote.core.DeviceCredentials
import app.telemote.core.DeviceId
import app.telemote.core.DeviceListCoding
import app.telemote.core.DeviceRepository
import app.telemote.core.InMemoryCredentialStore
import app.telemote.core.SavedDevices
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Ported from RemoteCoreTests/DeviceRepositoryLaunchTests.swift. iOS reads the list when the
 * repository is made; on Android the app calls [DeviceRepository.load] at launch, and until then
 * the saved list is empty.
 */
@RunWith(RobolectricTestRunner::class)
class DeviceRepositoryLaunchTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val bedroom = sampleDevice(name = "Bedroom", host = "192.168.1.21")
    private val kitchen = sampleDevice(name = "Kitchen", host = "192.168.1.22")

    /** Writes [saved] as an earlier run of the app did. */
    private suspend fun savedEarlier(saved: SavedDevices) {
        withDeviceStore(folder.root) { it.save(saved) }
    }

    private fun written(): SavedDevices? =
        DeviceListCoding.decode(File(folder.root, DataStoreDeviceStore.FILE_NAME).readBytes())

    @Test
    fun theSavedTVsAreReadyAfterLoad() = runTest {
        savedEarlier(SavedDevices(listOf(bedroom, kitchen), lastUsedId = kitchen.id))
        withDeviceStore(folder.root) { store ->
            val repository = DeviceRepository(store, InMemoryCredentialStore())
            assertEquals(SavedDevices(), repository.saved.value)

            repository.load()
            assertEquals(listOf(bedroom, kitchen), repository.saved.value.devices)
            assertEquals(kitchen, repository.saved.value.lastUsed)
            assertEquals(repository.saved.value, store.load())
        }
    }

    @Test
    fun aMissingOrDamagedFileStartsEmpty() = runTest {
        val fresh = withDeviceStore(File(folder.root, "Missing")) { store ->
            DeviceRepository(store, InMemoryCredentialStore()).load()
        }
        assertEquals(SavedDevices(), fresh)

        savedEarlier(SavedDevices(listOf(bedroom)))
        File(folder.root, DataStoreDeviceStore.FILE_NAME).writeText("{ not json")
        val damaged = withDeviceStore(folder.root) { store ->
            DeviceRepository(store, InMemoryCredentialStore()).load()
        }
        assertEquals(SavedDevices(), damaged)
        assertTrue(File(folder.root, DataStoreDeviceStore.DAMAGED_FILE_NAME).exists())
    }

    /** A damaged list starts empty, but the TVs' secrets are never deleted with it (#21). */
    @Test
    fun aDamagedListLeavesTheCredentialsAlone() = runTest {
        val aead = newAead()
        val secrets = DeviceCredentials(token = "token-1")
        val first = StoreScope()
        val credentials = KeystoreCredentialStore.create(folder.root, first.scope) { aead }
        val saved = DeviceRepository(DataStoreDeviceStore.create(folder.root, first.scope), credentials).save(bedroom)
        credentials.setCredentials(secrets, saved.id)
        first.close()
        File(folder.root, DataStoreDeviceStore.FILE_NAME).writeText("{ not json")

        val next = StoreScope()
        val reopened = KeystoreCredentialStore.create(folder.root, next.scope) { aead }
        val repository = DeviceRepository(DataStoreDeviceStore.create(folder.root, next.scope), reopened)
        assertEquals(SavedDevices(), repository.load())
        assertEquals(secrets, reopened.credentials(saved.id))
        next.close()
    }

    @Test
    fun changesBuildOnWhatWasRead() = runTest {
        savedEarlier(SavedDevices(listOf(bedroom), lastUsedId = bedroom.id))
        val saved = withDeviceStore(folder.root) { store ->
            val repository = DeviceRepository(store, InMemoryCredentialStore())
            repository.save(kitchen)
            repository.markUsed(kitchen.id)
            repository.saved.value
        }

        val written = checkNotNull(written())
        assertEquals(listOf(bedroom.id, kitchen.id), written.devices.map { it.id })
        assertEquals(kitchen.id, written.lastUsedId)
        assertEquals(saved, written)
    }

    @Test
    fun removalsLeftFromLastTimeFinishAtLoad() = runTest {
        val gone = DeviceId.random()
        savedEarlier(SavedDevices(listOf(bedroom), pendingRemovals = listOf(gone)))
        val credentials = InMemoryCredentialStore(mapOf(gone to DeviceCredentials(token = "token-1")))
        val removed = mutableListOf<DeviceId>()
        withDeviceStore(folder.root) { store ->
            val repository = DeviceRepository(store, credentials, onRemove = { removed += it })
            repository.load()
            assertEquals(emptyList<DeviceId>(), repository.saved.value.pendingRemovals)
        }
        assertEquals(listOf(gone), removed)
        assertNull(credentials.credentials(gone))
        assertEquals(SavedDevices(listOf(bedroom)), written())
    }
}
