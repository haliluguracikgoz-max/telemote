package app.telemote.core.testing

import app.telemote.core.CodeFormat
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.PairingPrompt
import app.telemote.core.RemoteKey
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** The fakes other modules test against keep the adapter rules. */
@OptIn(ExperimentalCoroutinesApi::class)
class FakesTest {
    private val device = TVDevice(tvProtocol = TVProtocol.LgWebOs, name = "Living Room", host = "192.168.1.20")

    @Test
    fun followsItsConnectScript() = runTest {
        val fake = FakeTVController(device, steps = listOf(ConnectStep.Fail(TVError.Unreachable)))
        assertEquals(TVError.Unreachable, assertFailsWith<TVError> { fake.connect(null) })
        assertEquals(ConnectionState.Disconnected, fake.state.value.connection)
        fake.connect(null)
        assertEquals(FakeTVController.CONNECTED, fake.state.value)
        assertEquals(2, fake.connects.value)
        assertEquals(listOf(false, false), fake.pairingFlags)
    }

    @Test
    fun aHangingConnectEndsWhenTheTestSays() = runTest {
        val fake = FakeTVController(device, otherwise = ConnectStep.Hang)
        val first = async { runCatching { fake.connect(null) } }
        runCurrent()
        assertEquals(ConnectionState.Connecting, fake.state.value.connection)
        fake.finishConnect()
        assertTrue(first.await().isSuccess)
        assertEquals(ConnectionState.Connected, fake.state.value.connection)

        val second = async { runCatching { fake.connect(null) } }
        runCurrent()
        fake.disconnect()
        assertEquals(TVError.Cancelled, second.await().exceptionOrNull())
        assertEquals(ConnectionState.Disconnected, fake.state.value.connection)
        assertEquals(1, fake.disconnects.value)

        val third = async { runCatching { fake.connect(null) } }
        runCurrent()
        fake.failConnect(TVError.TimedOut)
        assertEquals(TVError.TimedOut, third.await().exceptionOrNull())
        assertEquals(ConnectionState.Disconnected, fake.state.value.connection)
    }

    @Test
    fun aPairingScriptNeedsAPairingUi() = runTest {
        val attempts = mutableListOf<Int>()
        val fake = FakeTVController(
            device,
            otherwise = ConnectStep.Pair { attempt, pairing ->
                attempts += attempt
                pairing.show(PairingPrompt.EnterCode(CodeFormat.FOUR_DIGITS))
                if (pairing.requestCode(CodeFormat.FOUR_DIGITS, attempt) != "1234") throw TVError.InvalidPairingCode
            },
        )
        assertEquals(TVError.PairingRequired, assertFailsWith<TVError> { fake.connect(null) })
        assertEquals(TVError.Cancelled, assertFailsWith<TVError> { fake.connect(FakePairing()) })
        assertEquals(TVError.InvalidPairingCode, assertFailsWith<TVError> { fake.connect(FakePairing("0000")) })
        fake.connect(FakePairing("1234"))
        assertEquals(listOf(2, 3, 4), attempts)
        assertEquals(listOf(false, true, true, true), fake.pairingFlags)
        assertTrue(fake.state.value.connection == ConnectionState.Connected)
    }

    @Test
    fun performKeepsTheAdapterRules() = runTest {
        val fake = FakeTVController(device)
        val tap = Command.Key(RemoteKey.Up)
        assertEquals(TVError.Unreachable, assertFailsWith<TVError> { fake.perform(tap) })
        fake.connect(null)
        fake.perform(tap)
        fake.failPerform(TVError.Unsupported)
        assertEquals(TVError.Unsupported, assertFailsWith<TVError> { fake.perform(tap) })
        fake.failPerform(null)
        val held = fake.holdNextPerform()
        val waiting = async { fake.perform(Command.Key(RemoteKey.Down)) }
        runCurrent()
        assertFalse(waiting.isCompleted)
        held.resume()
        waiting.await()
        assertEquals(listOf<Command>(tap, Command.Key(RemoteKey.Down)), fake.performed)
        assertEquals(4, fake.performCalls.value)
        assertEquals(2, fake.performs.value)
    }

    @Test
    fun testControlsPublishStatesAndReports() = runTest {
        val fake = FakeTVController(device, initialState = FakeTVController.CONNECTED)
        fake.simulateDrop(ConnectionState.Failed(TVError.Unauthorized))
        assertEquals(ControllerState(connection = ConnectionState.Failed(TVError.Unauthorized)), fake.state.value)
        fake.publishState(FakeTVController.CONNECTED.copy(isTextInputFocused = true))
        assertTrue(fake.state.value.isTextInputFocused)
        assertNull(fake.refreshedDevice())
        fake.setRefreshedDevice(device.copy(model = "OLED"))
        assertEquals("OLED", fake.refreshedDevice()?.model)
    }

    @Test
    fun theFactoryHandsOutRegisteredFakes() = runTest {
        val factory = FakeFactory()
        val fake = FakeTVController(device)
        factory.register(fake)
        assertSame(fake, factory.makeController(device))
        val other = device.copy(id = app.telemote.core.DeviceId("other"))
        val made = factory.makeController(other)
        assertSame(made, factory.makeController(other))
        assertEquals(other, made.device)
    }

    @Test
    fun killSwitchesWakerAndPairingRecordWhatTheyDo() = runTest {
        val killSwitches = FakeKillSwitches(setOf(TVProtocol.SamsungTizen))
        assertTrue(killSwitches.isDisabled(TVProtocol.SamsungTizen))
        killSwitches.disabled = emptySet()
        assertFalse(killSwitches.isDisabled(TVProtocol.SamsungTizen))

        val waker = FakeWaker()
        val woken = async { waker.wakes.waitFor(2) }
        waker.wake(device)
        waker.wake(device)
        woken.await()
        assertEquals(listOf(device, device), waker.woken)

        assertEquals("42", FakePairing("42").requestCode(CodeFormat.FOUR_DIGITS, 1))
    }

    @Test
    fun presenceAnswersWhatTheTestSays() = runTest {
        val presence = FakePresence()
        assertFalse(presence.isAnnouncing(device))
        presence.isAnnouncing = true
        assertTrue(presence.isAnnouncing(device))

        // A held question gets the answer of the moment when it is resumed.
        val held = presence.holdNextAnswer()
        val waiting = async { presence.isAnnouncing(device) }
        runCurrent()
        assertFalse(waiting.isCompleted)
        presence.isAnnouncing = false
        held.resume()
        assertFalse(waiting.await())
        assertEquals(0, presence.cancellations.value)

        presence.holdNextAnswer()
        val abandoned = async { presence.isAnnouncing(device) }
        runCurrent()
        abandoned.cancelAndJoin()
        assertEquals(1, presence.cancellations.value)
        assertEquals(4, presence.questions.value)
        assertEquals(List(4) { device }, presence.asked)
    }
}
