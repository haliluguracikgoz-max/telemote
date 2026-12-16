package app.telemote.protocols.demotv

import app.cash.turbine.test
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.RemoteKey
import app.telemote.core.TVApp
import app.telemote.core.TVChannel
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.core.VolumeState
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class) // advanceTimeBy and runCurrent
class DemoTvControllerTest {
    @Test
    fun theDemoDeviceIsFixed() {
        val device = DemoTvController.makeDevice("Demo TV")
        assertEquals(DemoTvController.DEVICE_ID, device.id)
        assertEquals(TVProtocol.Demo, device.tvProtocol)
        assertNull(device.macAddress)
        assertEquals(DemoTvController.CAPABILITIES, device.capabilities)
        assertEquals("Demo TV", device.displayName)
    }

    @Test
    fun connectsWithoutPairing() = runTest {
        val tv = makeController()
        assertEquals(ConnectionState.Disconnected, tv.state.value.connection)
        assertTrue(tv.state.value.supportedKeys.isEmpty())
        tv.connect(pairing = null)
        val state = tv.state.value
        assertEquals(ConnectionState.Connected, state.connection)
        assertEquals(DemoTvController.CAPABILITIES, state.capabilities)
        assertEquals(DemoTvController.SUPPORTED_KEYS, state.supportedKeys)
        assertTrue(state.holdableKeys.isEmpty())
        assertEquals(VolumeState(level = 18, isMuted = false), state.volume)
    }

    @Test
    fun commandsNeedAConnection() = runTest {
        val tv = makeController()
        assertFailsWith<TVError.Unreachable> { tv.perform(Command.Key(RemoteKey.Home)) }
        assertFailsWith<TVError.Unreachable> { tv.apps() }
        tv.connect(pairing = null)
        tv.disconnect()
        assertEquals(ConnectionState.Disconnected, tv.state.value.connection)
        assertFailsWith<TVError.Unreachable> { tv.perform(Command.Key(RemoteKey.Home)) }
        assertFailsWith<TVError.Unreachable> { tv.inputs() }
        assertFailsWith<TVError.Unreachable> { tv.channels() }
    }

    @Test
    fun stateUpdatesFollowTheTv() = runTest {
        val tv = makeController()
        tv.connect(pairing = null)
        tv.state.test {
            assertEquals(18, awaitItem().volume?.level)
            tv.perform(Command.Key(RemoteKey.VolumeUp))
            assertEquals(19, awaitItem().volume?.level)
            tv.perform(Command.LaunchApp("search"))
            val search = awaitItem()
            assertEquals("search", search.foregroundAppId)
            assertTrue(search.isTextInputFocused)
        }
    }

    @Test
    fun aTypedDigitTunesWhenTheTimerRunsOut() = runTest {
        val tv = makeController()
        tv.connect(pairing = null)
        tv.perform(Command.Key(RemoteKey.Digit3))
        tv.perform(Command.Key(RemoteKey.Digit1))
        assertEquals("1", tv.screen.value.enteredDigits)
        assertEquals(3, tv.screen.value.channel.number)
        advanceTimeBy(DemoTvController.DIGIT_TIMEOUT - 1.seconds)
        runCurrent()
        assertEquals("1", tv.screen.value.enteredDigits)
        advanceTimeBy(1.seconds)
        runCurrent()
        val tuned = tv.screen.value
        assertTrue(tuned.enteredDigits.isEmpty())
        assertEquals(1, tuned.channel.number)
        assertEquals(2, tuned.previousChannelIndex)
        assertEquals(DemoHud.Kind.Channel, tuned.hud?.kind)
    }

    @Test
    fun anotherDigitRestartsTheTimer() = runTest {
        val tv = makeController()
        tv.connect(pairing = null)
        tv.perform(Command.Key(RemoteKey.Digit0))
        advanceTimeBy(1.5.seconds)
        tv.perform(Command.Key(RemoteKey.Digit1))
        advanceTimeBy(1.5.seconds)
        runCurrent()
        assertEquals("01", tv.screen.value.enteredDigits)
        advanceTimeBy(0.5.seconds)
        runCurrent()
        assertTrue(tv.screen.value.enteredDigits.isEmpty())
        assertEquals(1, tv.screen.value.channel.number)
        assertEquals(DemoScreen.Input(DemoInput.Tv), tv.screen.value.screen)
    }

    @Test
    fun displaysHideAfterAWhile() = runTest {
        val tv = makeController()
        tv.connect(pairing = null)
        tv.perform(Command.Key(RemoteKey.VolumeUp))
        assertEquals(DemoHud.Kind.Volume, tv.screen.value.hud?.kind)
        advanceTimeBy(DemoTvController.HUD_DURATION)
        runCurrent()
        assertNull(tv.screen.value.hud)
        assertEquals(19, tv.screen.value.volume)
    }

    @Test
    fun aNewDisplayStaysItsFullTime() = runTest {
        val tv = makeController()
        tv.connect(pairing = null)
        tv.perform(Command.Key(RemoteKey.VolumeUp))
        advanceTimeBy(2.seconds)
        tv.perform(Command.Key(RemoteKey.VolumeUp))
        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(DemoHud.Kind.Volume, tv.screen.value.hud?.kind)
        advanceTimeBy(1.seconds)
        runCurrent()
        assertNull(tv.screen.value.hud)
    }

    @Test
    fun listsAppsInputsAndChannels() = runTest {
        val tv = makeController()
        tv.connect(pairing = null)
        val apps = tv.apps()
        assertEquals(DemoApp.entries.size, apps.size)
        assertEquals(TVApp(id = "livetv", name = "Live TV"), apps.first())
        val inputs = tv.inputs()
        assertEquals(listOf("tv", "hdmi1", "hdmi2", "hdmi3"), inputs.map { it.id })
        assertEquals("HDMI 3", inputs.last().name)
        val channels = tv.channels()
        assertEquals(12, channels.size)
        assertEquals(TVChannel(id = "channel-1", number = "1", name = "News"), channels.first())
        // A missing name falls back to the identifier.
        assertEquals("science", channels.last().name)
    }

    @Test
    fun everyCommandReachesTheScreen() = runTest {
        val tv = makeController()
        tv.connect(pairing = null)
        assertFailsWith<TVError.Unsupported> { tv.perform(Command.PointerClick) }
        tv.perform(Command.Key(RemoteKey.Power))
        tv.perform(Command.Key(RemoteKey.VolumeUp))
        val screen = tv.screen.value
        assertFalse(screen.isOn)
        assertEquals(18, screen.volume)
        assertEquals(3, screen.receivedCommands)
    }

    @Test
    fun theScreenKeepsWhatItShowsAcrossConnections() = runTest {
        val tv = makeController()
        tv.connect(pairing = null)
        tv.perform(Command.SwitchInput("hdmi1"))
        tv.disconnect()
        tv.connect(pairing = null)
        assertEquals(DemoScreen.Input(DemoInput.Hdmi1), tv.screen.value.screen)
        assertEquals("hdmi1", tv.state.value.currentInputId)
    }

    @Test
    fun playbackPositionsUseTheControllersClock() = runTest {
        val tv = makeController()
        tv.connect(pairing = null)
        tv.perform(Command.LaunchApp("series"))
        advanceTimeBy(30.seconds)
        val playback = requireNotNull(tv.screen.value.playback)
        assertEquals(360.0, playback.position(tv.timeSource.markNow()), 0.001)
    }
}
