package app.telemote.core

import app.cash.turbine.test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test

/** Ported from RemoteCoreTests/DeviceRepositoryTests.swift: names, removal and changes. */
class DeviceRepositoryChangeTest {
    @Test
    fun namesAndRoomsAreCleaned() = runTest {
        val repository = inMemoryRepository()
        val tv = repository.save(sampleDevice(name = "LG TV"))
        fun current(): TVDevice? = repository.saved.value.device(tv.id)

        repository.rename(tv.id, "  Kitchen\nTV  ")
        assertEquals("Kitchen TV", current()?.customName)
        repository.rename(tv.id, "LG TV")
        assertNull(current()?.customName)
        repository.rename(tv.id, E_ACUTE.repeat(100))
        assertEquals(E_ACUTE.repeat(DeviceRepository.MAXIMUM_NAME_LENGTH), current()?.customName)
        repository.rename(tv.id, "   ")
        assertNull(current()?.customName)
        repository.setRoom("  Living room ", tv.id)
        assertEquals("Living room", current()?.room)
        repository.setRoom("", tv.id)
        assertNull(current()?.room)

        val before = repository.saved.value
        repository.rename(DeviceId.random(), "Ghost")
        assertEquals(before, repository.saved.value)
    }

    /** Names are cut by characters as the user sees them, never inside one: Swift's `count`. */
    @Test
    fun namesAreCutBetweenCharacters() = runTest {
        val repository = inMemoryRepository()
        val tv = repository.save(sampleDevice(name = "LG TV"))
        // "e" and a combining acute accent: one character the user sees, two UTF-16 units.
        val decomposed = "e" + Char(0x0301)
        repository.rename(tv.id, decomposed.repeat(100))
        val name = repository.saved.value.device(tv.id)?.customName
        assertEquals(decomposed.repeat(DeviceRepository.MAXIMUM_NAME_LENGTH), name)
    }

    @Test
    fun removingATVDeletesItsSecrets() = runTest {
        val store = InMemoryDeviceStore()
        val credentials = InMemoryCredentialStore()
        val log = RemovalLog()
        val repository = inMemoryRepository(store, credentials, log)
        val tv = repository.save(sampleDevice())
        credentials.setCredentials(DeviceCredentials(token = "token-1"), tv.id)
        repository.markUsed(tv.id)

        repository.remove(tv.id)
        assertEquals(SavedDevices(), repository.saved.value)
        assertNull(credentials.credentials(tv.id))
        assertEquals(listOf(tv.id), log.removed)
        assertEquals(SavedDevices(), store.load())

        repository.remove(tv.id)
        assertEquals(listOf(tv.id), log.removed)
    }

    @Test
    fun aFailedCleanupIsRetriedAtTheNextLoad() = runTest {
        val store = InMemoryDeviceStore()
        val log = RemovalLog(failures = 1)
        val first = inMemoryRepository(store, log = log)
        val tv = first.save(sampleDevice())
        first.remove(tv.id)
        assertEquals(emptyList(), first.saved.value.devices)
        assertEquals(listOf(tv.id), first.saved.value.pendingRemovals)
        assertEquals(listOf(tv.id), store.load().pendingRemovals)

        val second = inMemoryRepository(store, log = log)
        val loaded = second.load()
        assertEquals(emptyList(), loaded.pendingRemovals)
        assertEquals(listOf(tv.id, tv.id), log.removed)
        assertEquals(emptyList(), store.load().pendingRemovals)
    }

    @Test
    fun savingATVAgainCancelsItsPendingCleanup() = runTest {
        val credentials = InMemoryCredentialStore()
        val log = RemovalLog(failures = 1)
        val repository = inMemoryRepository(credentials = credentials, log = log)
        val tv = repository.save(sampleDevice())
        repository.remove(tv.id)
        assertEquals(listOf(tv.id), repository.saved.value.pendingRemovals)

        repository.save(tv)
        credentials.setCredentials(DeviceCredentials(clientKey = "client-key-3"), tv.id)
        repository.markUsed(tv.id)
        assertEquals(SavedDevices(listOf(tv), lastUsedId = tv.id), repository.saved.value)
        assertEquals("client-key-3", credentials.credentials(tv.id)?.clientKey)
        assertEquals(listOf(tv.id), log.removed)
    }

    @Test
    fun removeAllClearsEveryTV() = runTest {
        val credentials = InMemoryCredentialStore()
        val log = RemovalLog()
        val repository = inMemoryRepository(credentials = credentials, log = log)
        val first = repository.save(sampleDevice(name = "A", host = "192.168.1.20"))
        val second = repository.save(sampleDevice(name = "B", host = "192.168.1.21"))
        credentials.setCredentials(DeviceCredentials(token = "token-2"), first.id)
        credentials.setCredentials(DeviceCredentials(token = "token-3"), second.id)

        repository.removeAll()
        assertEquals(SavedDevices(), repository.saved.value)
        assertEquals(setOf(first.id, second.id), log.removed.toSet())
        assertNull(credentials.credentials(first.id))
        assertNull(credentials.credentials(second.id))
    }

    @Test
    fun aFailedWriteChangesNothing() = runTest {
        val store = FlakyDeviceStore()
        val repository = inMemoryRepository(store)
        val tv = repository.save(sampleDevice())
        store.setFailsSaves(true)
        assertFailsWith<StoreFailure> { repository.rename(tv.id, "Den") }
        assertEquals(listOf(tv), repository.saved.value.devices)

        store.setFailsSaves(false)
        repository.rename(tv.id, "Den")
        assertEquals("Den", repository.saved.value.devices.firstOrNull()?.customName)
    }

    /** Changes from many threads at once: every one is written, none is lost. */
    @Test
    fun concurrentChangesAreAllWritten() = runTest {
        val store = InMemoryDeviceStore()
        val repository = inMemoryRepository(store)
        withContext(Dispatchers.Default) {
            (0 until 20).map { index ->
                async { repository.save(sampleDevice(name = "TV $index", host = "192.168.1.${100 + index}")) }
            }.awaitAll()
        }
        val stored = store.load()
        assertEquals(20, stored.devices.size)
        assertEquals(repository.saved.value, stored)
    }

    @Test
    fun changesArePublished() = runTest {
        val repository = inMemoryRepository()
        repository.load()
        repository.saved.test {
            assertEquals(SavedDevices(), awaitItem())
            val tv = repository.save(sampleDevice())
            assertEquals(listOf(tv), awaitItem().devices)
        }
    }

    private companion object {
        /** A precomposed e with an acute accent: one character, one UTF-16 unit. */
        val E_ACUTE: String = Char(0x00E9).toString()
    }
}
