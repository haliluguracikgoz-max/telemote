package app.telemote.core

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** Ported from RemoteCoreTests/DeviceRefreshTests.swift: what TVs report. */
class DeviceRefreshTest {
    private val mac = checkNotNull(MacAddress.parse("AA:BB:CC:DD:EE:08"))

    @Test
    fun aReportUpdatesOnlyTheTVsOwnFacts() = runTest {
        val bedroom = sampleDevice(name = "Bedroom", host = "192.168.1.21").copy(
            customName = "Kids",
            room = "Upstairs",
            port = 8_060,
            hardwareIds = setOf("serial:a"),
        )
        val kitchen = sampleDevice(name = "Kitchen", host = "192.168.1.22")
        val repository = inMemoryRepository(
            InMemoryDeviceStore(SavedDevices(listOf(bedroom, kitchen), lastUsedId = kitchen.id)),
        )

        val reported = bedroom.copy(
            name = "Roku Ultra",
            manufacturer = "Roku",
            model = "4850X",
            macAddress = mac,
            capabilities = setOf(Capability.Dpad, Capability.Volume),
            supportedKeys = setOf(RemoteKey.Up, RemoteKey.Select),
            hardwareIds = setOf("uuid:roku:ecp:X1"),
            customName = "Stale",
            room = null,
            host = "10.0.0.9",
            port = 9_999,
        )

        val saved = checkNotNull(repository.refresh(reported))
        assertEquals("Roku Ultra", saved.name)
        assertEquals("Roku", saved.manufacturer)
        assertEquals("4850X", saved.model)
        assertEquals(mac, saved.macAddress)
        assertEquals(setOf(Capability.Dpad, Capability.Volume), saved.capabilities)
        assertEquals(setOf(RemoteKey.Up, RemoteKey.Select), saved.supportedKeys)
        assertEquals(setOf("serial:a", "uuid:roku:ecp:X1"), saved.hardwareIds)
        assertEquals("Kids", saved.customName)
        assertEquals("Upstairs", saved.room)
        assertEquals("192.168.1.21", saved.host)
        assertEquals(8_060, saved.port)
        assertEquals(listOf(bedroom.id, kitchen.id), repository.saved.value.devices.map { it.id })
        assertEquals(kitchen.id, repository.saved.value.lastUsedId)
    }

    @Test
    fun aTVThatIsNotSavedIsNotAdded() = runTest {
        val repository = inMemoryRepository()
        assertNull(repository.refresh(sampleDevice()))
        assertEquals(emptyList(), repository.saved.value.devices)
    }

    @Test
    fun aReportThatChangesNothingWritesNothing() = runTest {
        val device = sampleDevice(mac = mac)
        val store = FlakyDeviceStore()
        val repository = inMemoryRepository(store)
        repository.save(device)
        store.setFailsSaves(true)
        // A write would fail now.
        assertEquals(device, repository.refresh(device))
    }

    @Test
    fun reportedTextIsCleanedAndBounded() {
        val known = sampleDevice().copy(
            hardwareIds = (0 until 30).map { "serial:$it" }.toSet(),
            supportedKeys = setOf(RemoteKey.Up),
        )
        val reported = known.copy(
            supportedKeys = emptySet(),
            name = "  Living" + Char(7) + "Room  ",
            model = "M".repeat(200),
            manufacturer = "   ",
            hardwareIds = setOf("uuid:" + "x".repeat(200), "uuid:a", "uuid:b", "uuid:c"),
        )

        val result = DeviceMatching.refreshed(known, reported)
        assertEquals("Living Room", result.name)
        assertEquals(DeviceRepository.MAXIMUM_NAME_LENGTH, result.model?.length)
        assertEquals(known.manufacturer, result.manufacturer)
        assertEquals(setOf(RemoteKey.Up), result.supportedKeys)
        assertEquals(DeviceMatching.MAXIMUM_HARDWARE_IDS, result.hardwareIds.size)
        assertTrue(result.hardwareIds.containsAll(known.hardwareIds))
        assertTrue("uuid:a" in result.hardwareIds)
        assertTrue("uuid:b" in result.hardwareIds)
        assertFalse("uuid:c" in result.hardwareIds)
    }

    @Test
    fun anEditKeepsWhatTheTVReported() {
        val known = sampleDevice(mac = mac).copy(
            model = "4850X",
            capabilities = setOf(Capability.Dpad),
            supportedKeys = setOf(RemoteKey.Up),
            hardwareIds = setOf("uuid:roku:ecp:X1"),
        )
        val edit = known.copy(
            customName = "Den",
            macAddress = null,
            model = null,
            capabilities = emptySet(),
            supportedKeys = emptySet(),
            hardwareIds = emptySet(),
        )

        val result = DeviceMatching.filling(edit, known)
        assertEquals("Den", result.customName)
        assertEquals(mac, result.macAddress)
        assertEquals("4850X", result.model)
        assertEquals(setOf(Capability.Dpad), result.capabilities)
        assertEquals(setOf(RemoteKey.Up), result.supportedKeys)
        assertEquals(setOf("uuid:roku:ecp:X1"), result.hardwareIds)
    }

    // Supported keys

    @Test
    fun reportedKeysAreSavedButNeverEmptied() = runTest {
        val device = sampleDevice()
        val store = FlakyDeviceStore()
        val repository = inMemoryRepository(store)
        repository.save(device)
        val saved = repository.saveSupportedKeys(setOf(RemoteKey.Up, RemoteKey.Select), device.id)
        assertEquals(setOf(RemoteKey.Up, RemoteKey.Select), saved?.supportedKeys)
        assertEquals(setOf(RemoteKey.Up, RemoteKey.Select), repository.saved.value.device(device.id)?.supportedKeys)

        store.setFailsSaves(true)
        // A write would fail now: an empty set and the same keys write nothing.
        val afterEmpty = repository.saveSupportedKeys(emptySet(), device.id)
        assertEquals(setOf(RemoteKey.Up, RemoteKey.Select), afterEmpty?.supportedKeys)
        val afterSame = repository.saveSupportedKeys(setOf(RemoteKey.Select, RemoteKey.Up), device.id)
        assertEquals(setOf(RemoteKey.Up, RemoteKey.Select), afterSame?.supportedKeys)
    }

    @Test
    fun keysForATVThatIsNotSavedAreNotAdded() = runTest {
        val repository = inMemoryRepository()
        assertNull(repository.saveSupportedKeys(setOf(RemoteKey.Up), sampleDevice().id))
        assertEquals(emptyList(), repository.saved.value.devices)
    }

    @Test
    fun savingADiscoveredCopyKeepsTheKeys() = runTest {
        val device = sampleDevice().copy(supportedKeys = setOf(RemoteKey.Up, RemoteKey.Select))
        val repository = inMemoryRepository()
        repository.save(device)
        val discovered = device.copy(supportedKeys = emptySet(), name = "Living Room TV")
        val saved = repository.save(discovered)
        assertEquals(setOf(RemoteKey.Up, RemoteKey.Select), saved.supportedKeys)
        assertEquals("Living Room TV", saved.name)
    }
}
