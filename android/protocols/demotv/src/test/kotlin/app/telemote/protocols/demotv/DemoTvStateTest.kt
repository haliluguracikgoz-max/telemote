package app.telemote.protocols.demotv

import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.core.VolumeState
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DemoTvStateTest {
    @Test
    fun startsOnTheHomeScreen() {
        val tv = makeTv().state
        assertTrue(tv.isOn)
        assertEquals(DemoScreen.Home, tv.screen)
        assertEquals(18, tv.volume)
        assertEquals(1, tv.channel.number)
        assertNull(tv.foregroundAppId)
        val connected = tv.controllerState(isConnected = true)
        assertEquals(ConnectionState.Connected, connected.connection)
        assertEquals(DemoTvController.SUPPORTED_KEYS, connected.supportedKeys)
        assertTrue(connected.holdableKeys.isEmpty())
        assertEquals(VolumeState(level = 18, isMuted = false), connected.volume)
        assertEquals(ControllerState(connection = ConnectionState.Disconnected), tv.controllerState(isConnected = false))
    }

    @Test
    fun volumeKeysChangeTheLevelAndUnmute() {
        val tv = makeTv()
        tv.send(RemoteKey.VolumeUp, RemoteKey.VolumeUp, RemoteKey.VolumeUp)
        assertEquals(21, tv.state.volume)
        assertEquals(DemoHud.Kind.Volume, tv.state.hud?.kind)
        tv.send(RemoteKey.Mute)
        assertTrue(tv.state.isMuted)
        tv.send(RemoteKey.VolumeDown)
        assertEquals(20, tv.state.volume)
        assertFalse(tv.state.isMuted)
        // Command.SetVolume itself refuses levels outside 0 to 100; the keys stop at the ends.
        tv.perform(Command.SetVolume(DemoTvState.MAXIMUM_VOLUME))
        tv.send(RemoteKey.VolumeUp)
        assertEquals(DemoTvState.MAXIMUM_VOLUME, tv.state.volume)
        tv.perform(Command.SetVolume(0))
        tv.send(RemoteKey.VolumeDown)
        assertEquals(0, tv.state.volume)
        tv.perform(Command.SetMute(true))
        assertTrue(tv.state.isMuted)
    }

    @Test
    fun standbyIgnoresEverythingButPower() {
        val tv = makeTv()
        tv.perform(Command.LaunchApp("movies"))
        tv.send(RemoteKey.Power)
        assertFalse(tv.state.isOn)
        assertEquals(DemoScreen.Home, tv.state.screen)
        assertNull(tv.state.playback)
        val received = tv.state.receivedCommands
        tv.send(RemoteKey.VolumeUp, RemoteKey.Home)
        tv.perform(Command.LaunchApp("music"))
        assertEquals(18, tv.state.volume)
        assertEquals(DemoScreen.Home, tv.state.screen)
        assertEquals(received + 3, tv.state.receivedCommands)
        assertNull(tv.state.controllerState(isConnected = true).foregroundAppId)
        tv.perform(Command.PowerOn)
        assertTrue(tv.state.isOn)
    }

    @Test
    fun anInputStaysSelectedThroughStandby() {
        val tv = makeTv()
        tv.perform(Command.SwitchInput("hdmi2"))
        tv.send(RemoteKey.Power, RemoteKey.Power)
        assertTrue(tv.state.isOn)
        assertEquals(DemoScreen.Input(DemoInput.Hdmi2), tv.state.screen)
    }

    @Test
    fun theRemoteSeesTheInputOnScreen() {
        val tv = makeTv()
        assertNull(tv.state.controllerState(isConnected = true).currentInputId)
        tv.perform(Command.SwitchInput("hdmi2"))
        assertEquals("hdmi2", tv.state.controllerState(isConnected = true).currentInputId)
        tv.perform(Command.LaunchApp("music"))
        assertNull(tv.state.controllerState(isConnected = true).currentInputId)
        tv.perform(Command.LaunchApp("livetv"))
        assertEquals("tv", tv.state.controllerState(isConnected = true).currentInputId)
        tv.send(RemoteKey.Power)
        assertFalse(tv.state.isOn)
        assertNull(tv.state.controllerState(isConnected = true).currentInputId)
    }

    @Test
    fun theHomeGridMovesFocusAndOpensApps() {
        val tv = makeTv()
        tv.send(RemoteKey.Right, RemoteKey.Right, RemoteKey.Right, RemoteKey.Right, RemoteKey.Right)
        assertEquals(3, tv.state.homeFocus)
        tv.send(RemoteKey.Down, RemoteKey.Down)
        assertEquals(7, tv.state.homeFocus)
        tv.send(RemoteKey.Left, RemoteKey.Up)
        assertEquals(2, tv.state.homeFocus)
        tv.send(RemoteKey.Select)
        assertEquals(DemoScreen.App(DemoApp.Series), tv.state.screen)
        assertEquals(330.0, tv.state.playback?.positionAtAnchor)
        assertEquals("series", tv.state.foregroundAppId)
        tv.send(RemoteKey.Back)
        assertEquals(DemoScreen.Home, tv.state.screen)
        assertEquals(2, tv.state.homeFocus)
        assertNull(tv.state.playback)
    }

    @Test
    fun liveTvChangesChannels() {
        val tv = makeTv()
        tv.send(RemoteKey.Select)
        assertEquals(DemoScreen.Input(DemoInput.Tv), tv.state.screen)
        assertEquals("livetv", tv.state.foregroundAppId)
        assertEquals(DemoHud.Kind.Channel, tv.state.hud?.kind)
        tv.send(RemoteKey.ChannelUp)
        assertEquals(1, tv.state.channelIndex)
        tv.send(RemoteKey.ChannelDown, RemoteKey.ChannelDown)
        assertEquals(12, tv.state.channel.number)
        tv.send(RemoteKey.PreviousChannel)
        assertEquals(1, tv.state.channel.number)
        assertEquals(11, tv.state.previousChannelIndex)
        tv.send(RemoteKey.Up)
        assertEquals(2, tv.state.channel.number)
    }

    @Test
    fun channelKeysSwitchToLiveTvFromAnywhere() {
        val tv = makeTv()
        tv.perform(Command.LaunchApp("kids"))
        tv.send(RemoteKey.ChannelUp)
        assertEquals(DemoScreen.Input(DemoInput.Tv), tv.state.screen)
        assertEquals(2, tv.state.channel.number)
        assertNull(tv.state.playback)
    }

    @Test
    fun typedNumbersTuneAtOnceWhenNoLongerNumberFits() {
        val tv = makeTv()
        tv.send(RemoteKey.Digit5)
        assertTrue(tv.state.enteredDigits.isEmpty())
        assertEquals(DemoScreen.Input(DemoInput.Tv), tv.state.screen)
        assertEquals(5, tv.state.channel.number)
        tv.send(RemoteKey.Digit1)
        assertEquals("1", tv.state.enteredDigits)
        assertEquals(5, tv.state.channel.number)
        tv.send(RemoteKey.Digit2)
        assertTrue(tv.state.enteredDigits.isEmpty())
        assertEquals(12, tv.state.channel.number)
        tv.send(RemoteKey.Digit0, RemoteKey.Digit5)
        assertEquals(5, tv.state.channel.number)
    }

    @Test
    fun okTimeoutAndBackFinishATypedNumber() {
        val tv = makeTv()
        tv.send(RemoteKey.Digit1)
        tv.commitDigits()
        assertEquals(1, tv.state.channel.number)
        assertEquals(DemoScreen.Input(DemoInput.Tv), tv.state.screen)
        tv.send(RemoteKey.Digit1, RemoteKey.Select)
        assertTrue(tv.state.enteredDigits.isEmpty())
        tv.send(RemoteKey.Digit9, RemoteKey.Digit1, RemoteKey.Back)
        assertTrue(tv.state.enteredDigits.isEmpty())
        assertEquals(9, tv.state.channel.number)
        tv.send(RemoteKey.Digit0, RemoteKey.Digit0, RemoteKey.Digit0)
        assertTrue(tv.state.enteredDigits.isEmpty())
        assertEquals(9, tv.state.channel.number)
    }

    @Test
    fun theInputKeyCyclesThroughTheInputs() {
        val tv = makeTv()
        tv.send(RemoteKey.Input)
        assertEquals(DemoScreen.Input(DemoInput.Tv), tv.state.screen)
        tv.send(RemoteKey.Input)
        assertEquals(DemoScreen.Input(DemoInput.Hdmi1), tv.state.screen)
        assertEquals(DemoHud.Kind.Input, tv.state.hud?.kind)
        assertEquals("hdmi1", tv.state.foregroundAppId)
        tv.send(RemoteKey.Input, RemoteKey.Input, RemoteKey.Input)
        assertEquals(DemoScreen.Input(DemoInput.Tv), tv.state.screen)
        assertEquals(TVError.Unsupported, tv.errorFrom(Command.SwitchInput("scart")))
        tv.perform(Command.SwitchInput("hdmi3"))
        tv.send(RemoteKey.Back)
        assertEquals(DemoScreen.Home, tv.state.screen)
    }

    @Test
    fun theMenuChangesPictureModeAndInput() {
        val tv = makeTv()
        tv.send(RemoteKey.Menu)
        assertEquals(DemoMenu.Item.PictureMode, tv.state.menu?.focus)
        tv.send(RemoteKey.Right)
        assertEquals(DemoPictureMode.Vivid, tv.state.pictureMode)
        tv.send(RemoteKey.Left, RemoteKey.Left)
        assertEquals(DemoPictureMode.Cinema, tv.state.pictureMode)
        tv.send(RemoteKey.Select)
        assertEquals(DemoPictureMode.Standard, tv.state.pictureMode)
        assertNotNull(tv.state.menu)
        tv.send(RemoteKey.Down, RemoteKey.Select)
        assertNull(tv.state.menu)
        assertEquals(DemoScreen.Input(DemoInput.Tv), tv.state.screen)
        tv.send(RemoteKey.Menu, RemoteKey.Back)
        assertNull(tv.state.menu)
        tv.send(RemoteKey.Menu, RemoteKey.ChannelUp)
        assertNull(tv.state.menu)
        assertEquals(2, tv.state.channel.number)
    }

    @Test
    fun turningThePictureOffKeepsTheSound() {
        val tv = makeTv()
        tv.send(RemoteKey.Menu, RemoteKey.Down, RemoteKey.Down, RemoteKey.Select)
        assertTrue(tv.state.isPictureOff)
        assertNull(tv.state.menu)
        tv.send(RemoteKey.VolumeUp)
        assertTrue(tv.state.isPictureOff)
        assertEquals(19, tv.state.volume)
        // The next key only brings the picture back.
        tv.send(RemoteKey.Right)
        assertFalse(tv.state.isPictureOff)
        assertEquals(0, tv.state.homeFocus)
        tv.perform(Command.ScreenOff)
        assertTrue(tv.state.isPictureOff)
    }

    @Test
    fun exitLeavesForLiveTv() {
        val tv = makeTv()
        tv.perform(Command.LaunchApp("movies"))
        tv.send(RemoteKey.Menu, RemoteKey.Exit)
        assertNull(tv.state.menu)
        assertEquals(DemoScreen.App(DemoApp.Movies), tv.state.screen)
        tv.send(RemoteKey.Exit)
        assertEquals(DemoScreen.Input(DemoInput.Tv), tv.state.screen)
    }

    @Test
    fun unsupportedCommandsThrow() {
        val tv = makeTv()
        assertEquals(TVError.Unsupported, tv.errorFrom(Command.PointerMove(dx = 4.0, dy = 2.0)))
        assertEquals(TVError.Unsupported, tv.errorFrom(Command.LaunchApp("unknown")))
        assertEquals(TVError.Unsupported, tv.errorFrom(Command.OpenChannel("channel-99")))
        tv.perform(Command.OpenChannel("channel-3"))
        assertEquals(3, tv.state.channel.number)
        assertEquals(1, tv.state.receivedCommands)
    }

    @Test
    fun aKeyReleaseDoesNothing() {
        val tv = makeTv()
        tv.perform(Command.Key(RemoteKey.VolumeUp, app.telemote.core.KeyAction.Up))
        assertEquals(18, tv.state.volume)
        tv.perform(Command.Key(RemoteKey.VolumeUp, app.telemote.core.KeyAction.Down))
        assertEquals(19, tv.state.volume)
    }

    /** Random key presses (seeded, linear) never break the TV's invariants. */
    @Test
    fun randomKeysKeepTheTvConsistent() {
        val tv = makeTv()
        val random = Random(43)
        val keys = RemoteKey.entries
        repeat(5_000) {
            val key = keys[random.nextInt(keys.size)]
            tv.perform(Command.Key(key), Fixtures.at(it))
            val state = tv.state
            assertTrue(state.volume in 0..DemoTvState.MAXIMUM_VOLUME)
            assertTrue(state.channelIndex in DemoChannel.lineup.indices)
            assertTrue(state.homeFocus in DemoApp.entries.indices)
            assertTrue(state.enteredDigits.length < DemoTvState.MAXIMUM_DIGITS)
            assertTrue(state.searchFocus >= 0 && state.searchFocus <= maxOf(state.searchResults.size - 1, 0))
            state.playback?.let { playback ->
                assertTrue(playback.position(Fixtures.at(it)) in 0.0..playback.duration)
            }
            if (!state.isOn) {
                assertNull(state.menu)
                assertNull(state.playback)
            }
        }
        assertEquals(5_000, tv.state.receivedCommands)
    }
}
