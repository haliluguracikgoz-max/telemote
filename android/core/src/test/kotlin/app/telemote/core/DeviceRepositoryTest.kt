package app.telemote.core

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** Ported from RemoteCoreTests/DeviceRepositoryTests.swift: saving and matching. */
class DeviceRepositoryTest {
    private val mac = checkNotNull(MacAddress.parse("AA:BB:CC:DD:EE:01"))

    @Test
    fun savesTVsAndRemembersTheLastUsedOne() = runTest {
        val store = InMemoryDeviceStore()
        val repository = inMemoryRepository(store)
        val living = repository.save(sampleDevice(name = "Living Room"))
        val bedroom = repository.save(sampleDevice(name = "Bedroom", host = "192.168.1.21"))
        repository.markUsed(bedroom.id)

        val reloaded = inMemoryRepository(store)
        val saved = reloaded.load()
        assertEquals(listOf(living.id, bedroom.id), saved.devices.map { it.id })
        assertEquals(bedroom, saved.lastUsed)
        assertEquals(saved, reloaded.saved.value)
    }

    @Test
    fun theSameMacAddressIsTheSameTV() = runTest {
        val credentials = InMemoryCredentialStore()
        val log = RemovalLog()
        val repository = inMemoryRepository(credentials = credentials, log = log)
        val first = repository.save(sampleDevice(name = "LG", host = "192.168.1.20", mac = mac))
        credentials.setCredentials(DeviceCredentials(clientKey = "client-key-1"), first.id)
        repository.rename(first.id, "Kitchen TV")
        repository.markUsed(first.id)

        val again = sampleDevice(name = "LG", host = "192.168.1.30", mac = mac)
        credentials.setCredentials(DeviceCredentials(clientKey = "client-key-2"), again.id)
        val saved = repository.save(again)

        val current = repository.saved.value
        assertEquals(listOf(saved), current.devices)
        assertEquals(again.id, saved.id)
        assertEquals("192.168.1.30", saved.host)
        assertEquals("Kitchen TV", saved.customName)
        assertEquals(again.id, current.lastUsedId)
        assertNull(credentials.credentials(first.id))
        assertEquals("client-key-2", credentials.credentials(again.id)?.clientKey)
        assertEquals(listOf(first.id), log.removed)
        assertEquals(emptyList(), current.pendingRemovals)
    }

    @Test
    fun differentMacAddressesAreDifferentTVsAtTheSameAddress() = runTest {
        val repository = inMemoryRepository()
        repository.save(sampleDevice(name = "Old", mac = MacAddress.parse("AA:BB:CC:DD:EE:01")))
        repository.save(sampleDevice(name = "New", mac = MacAddress.parse("AA:BB:CC:DD:EE:02")))
        assertEquals(listOf("Old", "New"), repository.saved.value.devices.map { it.name })
    }

    @Test
    fun aSharedHardwareIdIsTheSameTV() = runTest {
        val repository = inMemoryRepository()
        val first = sampleDevice(host = "192.168.1.20").copy(hardwareIds = setOf("uuid:1", "serial:a"))
        val second = sampleDevice(host = "192.168.1.40").copy(hardwareIds = setOf("serial:a"))
        repository.save(first)
        val saved = repository.save(second)
        assertEquals(listOf(saved), repository.saved.value.devices)
        assertEquals(second.id, saved.id)
        assertEquals("192.168.1.40", saved.host)
        assertEquals(setOf("uuid:1", "serial:a"), saved.hardwareIds)
    }

    @Test
    fun theSameHostIsTheSameTVOnlyForTheSameProtocol() = runTest {
        val repository = inMemoryRepository()
        repository.save(sampleDevice(name = "LG", host = "192.168.1.20"))
        repository.save(TVDevice(tvProtocol = TVProtocol.RokuEcp, name = "Roku", host = "192.168.1.20"))
        repository.save(sampleDevice(name = "LG again", host = "192.168.1.20"))
        assertEquals(listOf("LG again", "Roku"), repository.saved.value.devices.map { it.name })
    }

    @Test
    fun aMacAddressMatchBeatsAHostMatch() = runTest {
        val repository = inMemoryRepository()
        val byHost = repository.save(sampleDevice(name = "At this address", host = "192.168.1.20"))
        repository.save(sampleDevice(name = "With MAC", host = "192.168.1.30", mac = mac))
        val fresh = sampleDevice(name = "Fresh", host = "192.168.1.20", mac = mac)
        repository.save(fresh)
        assertEquals(listOf(byHost.id, fresh.id), repository.saved.value.devices.map { it.id })
        assertEquals(listOf("At this address", "Fresh"), repository.saved.value.devices.map { it.name })
    }

    @Test
    fun updatesKeepWhatFreshDataLacks() = runTest {
        val repository = inMemoryRepository()
        val tvMac = MacAddress.parse("AA:BB:CC:DD:EE:03")
        val original = TVDevice(
            tvProtocol = TVProtocol.SamsungTizen,
            manufacturer = "Samsung",
            model = "QN90",
            name = "Samsung TV",
            host = "192.168.1.50",
            port = 8_002,
            macAddress = tvMac,
            capabilities = setOf(Capability.Dpad, Capability.Volume),
            lastSeenEpochMillis = 2_000_000,
            hardwareIds = setOf("uuid:x"),
        )
        repository.save(original)
        repository.rename(original.id, "Den")
        repository.setRoom("Basement", original.id)

        val fresh = TVDevice(
            id = original.id,
            tvProtocol = TVProtocol.SamsungTizen,
            name = "",
            host = "192.168.1.51",
            lastSeenEpochMillis = 1_000_000,
            hardwareIds = setOf("serial:y"),
        )
        val saved = repository.save(fresh)
        val expected = TVDevice(
            id = original.id,
            tvProtocol = TVProtocol.SamsungTizen,
            manufacturer = "Samsung",
            model = "QN90",
            name = "Samsung TV",
            customName = "Den",
            host = "192.168.1.51",
            port = 8_002,
            macAddress = tvMac,
            room = "Basement",
            capabilities = setOf(Capability.Dpad, Capability.Volume),
            lastSeenEpochMillis = 2_000_000,
            hardwareIds = setOf("uuid:x", "serial:y"),
        )
        assertEquals(expected, saved)
        assertEquals(listOf(expected), repository.saved.value.devices)
    }

    @Test
    fun matchingFindsTheSavedTV() = runTest {
        val repository = inMemoryRepository()
        val saved = repository.save(sampleDevice(host = "192.168.1.20", mac = mac))
        assertEquals(saved, repository.deviceMatching(sampleDevice(host = "192.168.1.99", mac = mac)))
        assertNull(repository.deviceMatching(sampleDevice(host = "192.168.1.77")))
    }
}
