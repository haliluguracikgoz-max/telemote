package app.telemote.core

import app.telemote.core.testing.ConnectStep
import app.telemote.core.testing.FakePairing
import app.telemote.core.testing.FakeTVController
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** Ported from RemoteCoreTests/SessionRefreshTests.swift: saving what the TV reports. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionRefreshTest {
    private val mac = checkNotNull(MacAddress.parse("AA:BB:CC:DD:EE:07"))
    private val savedKeys = setOf(RemoteKey.Up, RemoteKey.Down, RemoteKey.Select)

    /** [device] as the TV describes itself once connected; the adapter's copy lacks the user's name and room. */
    private fun report(device: TVDevice) = device.copy(
        name = "Roku Ultra",
        manufacturer = "Roku",
        model = "4850X",
        macAddress = mac,
        customName = null,
        room = null,
        hardwareIds = device.hardwareIds + "uuid:roku:ecp:X1",
    )

    /** A registered fake TV for [device] that reports `report(device)`. */
    private fun reportingTV(harness: SessionHarness, device: TVDevice): FakeTVController {
        val fake = FakeTVController(device)
        fake.setRefreshedDevice(report(device))
        harness.factory.register(fake)
        return fake
    }

    /** The saved copy of a TV once [condition] holds for it. */
    private suspend fun saved(id: DeviceId, repository: DeviceRepository, condition: (TVDevice) -> Boolean) =
        repository.saved.first { saved -> saved.device(id)?.let(condition) == true }.device(id)

    @Test
    fun theReportReachesTheSessionAndTheSavedTV() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice().copy(customName = "Den", room = "Basement")
        val repository = inMemoryRepository(InMemoryDeviceStore(SavedDevices(listOf(device))))
        reportingTV(harness, device)
        val manager = harness.makeManager(devices = repository)
        manager.connect(device)

        val shown = assertNotNull(manager.state.value.device)
        assertEquals(mac, shown.macAddress)
        assertEquals("4850X", shown.model)
        assertEquals("Roku Ultra", shown.name)
        assertEquals("Den", shown.displayName)
        assertEquals("Basement", shown.room)

        val tv = assertNotNull(saved(device.id, repository) { it.macAddress == mac })
        assertEquals("Den", tv.displayName)
        assertEquals("Basement", tv.room)
        assertEquals(device.host, tv.host)
        assertTrue("uuid:roku:ecp:X1" in tv.hardwareIds)
    }

    @Test
    fun wakeUsesAMacAddressTheTVReported() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice()
        val fake = reportingTV(harness, device)
        val manager = harness.makeManager(testingConfiguration(attempts = 1))
        manager.connect(device)
        fake.script(listOf(ConnectStep.Fail(TVError.Unreachable), ConnectStep.Succeed))
        fake.simulateDrop()
        runCurrent()
        advance(1.seconds)
        manager.waitForState { it.connection == ConnectionState.Asleep }

        val waking = attempt { manager.wake() }
        runCurrent()
        assertEquals(1, harness.waker.wakes.value)
        advance(2.seconds)
        assertTrue(waking.await().isSuccess)
        assertTrue(manager.state.value.isConnected)
        assertEquals(mac, harness.waker.woken.firstOrNull()?.macAddress)
    }

    @Test
    fun adoptionShowsTheSavedTVAndSavesTheReport() = runTest {
        val device = sampleDevice()
        val entry = device.copy(customName = "Den", room = "Basement")
        val repository = inMemoryRepository(InMemoryDeviceStore(SavedDevices(listOf(entry))))
        repository.load()
        val fake = FakeTVController(device)
        fake.setRefreshedDevice(report(device))
        fake.connect(FakePairing())
        val manager = SessionHarness(this).makeManager(devices = repository)
        manager.adopt(fake)

        val shown = assertNotNull(manager.state.value.device)
        assertEquals("Den", shown.displayName)
        assertEquals("Basement", shown.room)
        assertEquals(mac, shown.macAddress)
        val stored = saved(device.id, repository) { it.macAddress == mac }
        assertEquals("4850X", stored?.model)
        assertEquals("Den", stored?.displayName)
    }

    @Test
    fun anAdoptedTVThatIsNotSavedShowsTheControllersDevice() = runTest {
        val device = sampleDevice()
        val fake = FakeTVController(device)
        fake.connect(FakePairing())
        val manager = SessionHarness(this).makeManager(devices = inMemoryRepository())
        manager.adopt(fake)
        assertEquals(device.withFakeKeys(), manager.state.value.device)
    }

    @Test
    fun anEditKeepsTheMacAddressTheTVReported() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice()
        reportingTV(harness, device)
        val manager = harness.makeManager()
        manager.connect(device)
        manager.update(device.copy(customName = "Den"))
        assertEquals("Den", manager.state.value.device?.displayName)
        assertEquals(mac, manager.state.value.device?.macAddress)
    }

    @Test
    fun withoutADescriptionOnlyTheKeysAreRecorded() = runTest {
        val device = sampleDevice().copy(customName = "Den")
        val (manager, _) = SessionHarness(this).connected(device)
        assertEquals(device.withFakeKeys(), manager.state.value.device)
    }

    @Test
    fun aReportAboutAnotherTVIsIgnored() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice()
        val fake = FakeTVController(device)
        fake.setRefreshedDevice(report(sampleDevice(name = "Other", host = "192.168.1.99")))
        harness.factory.register(fake)
        val manager = harness.makeManager()
        manager.connect(device)
        assertEquals(device.withFakeKeys(), manager.state.value.device)
    }

    // Supported keys

    @Test
    fun theKeysOfAConnectedTVAreSaved() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice()
        val repository = inMemoryRepository(InMemoryDeviceStore(SavedDevices(listOf(device))))
        harness.factory.register(FakeTVController(device))
        val manager = harness.makeManager(devices = repository)
        manager.connect(device)

        val keys = FakeTVController.CONNECTED.supportedKeys
        assertEquals(keys, manager.state.value.device?.supportedKeys)
        val stored = saved(device.id, repository) { it.supportedKeys == keys }
        assertEquals(device.displayName, stored?.displayName)
    }

    @Test
    fun noReportedKeysKeepTheSavedOnes() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice().copy(supportedKeys = savedKeys)
        val fake = FakeTVController(device, connectedState = ControllerState(connection = ConnectionState.Connected))
        harness.factory.register(fake)
        val manager = harness.makeManager()
        manager.connect(device)
        assertTrue(manager.state.value.controller.supportedKeys.isEmpty())
        assertEquals(savedKeys, manager.state.value.device?.supportedKeys)
    }

    @Test
    fun theSavedKeysShowBeforeTheTVConnects() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice().copy(supportedKeys = savedKeys)
        val fake = FakeTVController(device, steps = listOf(ConnectStep.Hang))
        harness.factory.register(fake)
        val manager = harness.makeManager()
        val connecting = launch { manager.connect(device) }
        fake.connects.waitFor(1)
        val state = manager.waitForState { it.device?.id == device.id }
        assertFalse(state.isConnected)
        assertTrue(state.controller.supportedKeys.isEmpty())
        assertEquals(savedKeys, state.device?.supportedKeys)
        connecting.cancelAndJoin()
    }
}
