// Ported from ios/Packages/Protocols/Tests/RokuECPTests/RokuECPIntegrationTests.swift.
package app.telemote.protocols.roku

import app.telemote.core.Capability
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.KeyAction
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.transport.WakeOnLanSender
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

/**
 * End-to-end tests against the mock Roku (`tools/mock-tvs/roku`, Node >= 22) through a real HTTP
 * client. They run when `TELEMOTE_INTEGRATION=1` (CI sets it):
 *
 *     $env:TELEMOTE_INTEGRATION = "1"; & android/gw.ps1 -Tag roku :protocols:roku:test
 *
 * Each test starts its own mock on ephemeral ports and stops it at the end.
 */
@EnabledIfEnvironmentVariable(named = "TELEMOTE_INTEGRATION", matches = "1")
class RokuEcpIntegrationTest {
    @Test
    fun connectsAndListsAppsInputsAndChannels() = withMock { mock ->
        val controller = mock.controller()
        controller.connect(null)
        val state = controller.state.value
        assertEquals(ConnectionState.Connected, state.connection)
        val expected = setOf(
            Capability.Dpad, Capability.Keyboard, Capability.Volume, Capability.InputSwitch, Capability.ChannelList,
        )
        assertTrue(state.capabilities.containsAll(expected), "${state.capabilities}")
        assertEquals(18, state.volume?.level)
        assertTrue(controller.apps().any { it.id == "12" })
        assertTrue(controller.inputs().any { it.id == "tvinput.hdmi1" })
        assertTrue(controller.channels().isNotEmpty())
        assertTrue(EcpImage.isImage(controller.iconData("12")))
    }

    @Test
    fun typesAndDeletesText() = withMock { mock ->
        val controller = mock.controller()
        controller.connect(null)
        controller.perform(Command.Text("Merhaba dünya €"))
        assertEquals("Merhaba dünya €", mock.state().textBuffer)
        controller.perform(Command.DeleteBackward(2))
        assertEquals("Merhaba dünya", mock.state().textBuffer)
    }

    @Test
    fun disconnectReleasesHeldKeys() = withMock { mock ->
        val controller = mock.controller()
        controller.connect(null)
        controller.perform(Command.Key(RemoteKey.Right, KeyAction.Down))
        assertEquals(listOf("Right"), mock.state().heldKeys)
        controller.disconnect()
        assertTrue(mock.state().heldKeys.isEmpty())
    }

    @Test
    fun limitedModeIsReportedAndTestedAgain() = withMock { mock ->
        mock.set("mode=limited")
        val controller = mock.controller()
        assertThrowsError(TVError.LimitedMode) { controller.connect(null) }
        assertEquals(RokuControlMode.Limited, controller.controlMode)
        mock.set("mode=enabled")
        controller.connect(null)
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
    }

    @Test
    fun disabledControlIsReported() = withMock { mock ->
        mock.set("mode=disabled")
        val controller = mock.controller()
        assertThrowsError(TVError.LimitedMode) { controller.connect(null) }
        assertEquals(RokuControlMode.Disabled, controller.controlMode)
    }

    @Test
    fun firmwareWithoutTheModeFieldIsProbed() = withMock { mock ->
        mock.set("ecpSettingModeField=false")
        val controller = mock.controller()
        controller.connect(null)
        assertEquals(RokuControlMode.Enabled, controller.controlMode)
        mock.set("mode=limited")
        assertThrowsError(TVError.LimitedMode) { controller.connect(null) }
        assertEquals(RokuControlMode.Limited, controller.controlMode)
    }

    @Test
    fun launchesAppsInputsAndChannels() = withMock { mock ->
        val controller = mock.controller()
        controller.connect(null)
        controller.perform(Command.LaunchApp("12", "contentId=s1:e2&mediaType=episode"))
        assertEquals("12", mock.state().activeApp)
        controller.perform(Command.SwitchInput("tvinput.hdmi1"))
        assertEquals("tvinput.hdmi1", mock.state().activeApp)
        // Switched with the TV's own remote: reading the inputs finds the one on screen.
        mock.set("activeApp=tvinput.hdmi2")
        assertTrue(controller.inputs().any { it.id == "tvinput.hdmi2" })
        assertEquals("tvinput.hdmi2", controller.state.value.currentInputId)
        val channel = controller.channels().last()
        controller.perform(Command.OpenChannel(channel.id))
        val state = mock.state()
        assertEquals("tvinput.dtv", state.activeApp)
        assertEquals(channel.id, state.channel)
        assertEquals("tvinput.dtv", controller.state.value.currentInputId)
    }

    @Test
    fun powersOffAndOnAgain() = withMock { mock ->
        val controller = mock.controller()
        controller.connect(null)
        controller.perform(Command.PowerOff)
        assertEquals("standby", mock.state().power)
        // The power key reads power-mode first, so it turns the TV on.
        controller.perform(Command.Key(RemoteKey.Power, KeyAction.Tap))
        assertEquals("on", mock.state().power)
    }

    @Test
    fun changesVolumeAndMute() = withMock { mock ->
        val controller = mock.controller()
        controller.connect(null)
        controller.perform(Command.Key(RemoteKey.VolumeUp, KeyAction.Tap))
        assertEquals(19, mock.state().volume)
        assertEquals(19, controller.state.value.volume?.level)
        controller.perform(Command.SetMute(true))
        assertEquals(true, mock.state().muted)
        assertEquals(true, controller.state.value.volume?.isMuted)
    }

    @Test
    fun aTvInDeepStandbyDropsTheConnection() = withMock { mock ->
        val controller = mock.controller()
        controller.connect(null)
        mock.set("power=deep")
        assertTrue(thrownBy { controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap)) } is TVError)
        assertEquals(ConnectionState.Disconnected, controller.state.value.connection)
        mock.set("power=on")
        controller.connect(null)
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
    }

    /**
     * Wake TV as the session manager does it (the adapter sends no packet itself): magic packets for
     * the MAC address `refreshedDevice()` reported bring the TV back from deep standby, then
     * `PowerOn` turns it on.
     */
    @Test
    fun wakeOnLanBringsTheTvBackFromDeepStandby() = withMock { mock ->
        val controller = mock.controller()
        controller.connect(null)
        assertTrue(Capability.PowerOn in controller.state.value.capabilities)
        val mac = requireNotNull(controller.refreshedDevice()?.macAddress)
        mock.set("power=deep")
        assertTrue(thrownBy { controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap)) } is TVError)
        assertEquals(ConnectionState.Disconnected, controller.state.value.connection)
        WakeOnLanSender(MockWakeOnLanSender(mock.wakeOnLanPort)).wake(mac, MockRoku.HOST)
        withTimeout(5.seconds) {
            while (mock.state().power != "standby") {
                delay(20.milliseconds)
            }
        }
        controller.connect(null)
        controller.perform(Command.PowerOn)
        assertEquals("on", mock.state().power)
    }

    @Test
    fun streamingStickHasNoInputsOrChannels() = withMock(profile = "stick") { mock ->
        val controller = mock.controller()
        controller.connect(null)
        val state = controller.state.value
        assertEquals(ConnectionState.Connected, state.connection)
        val tvOnly = setOf(Capability.InputList, Capability.InputSwitch, Capability.Channel, Capability.ChannelList)
        assertTrue(state.capabilities.intersect(tvOnly).isEmpty())
        assertTrue(Capability.AppLaunch in state.capabilities)
        assertFalse(Capability.Channel in state.capabilities)
    }

    /** Runs [block] against a fresh mock with [profile] `tv` or `stick`, then stops the mock. */
    private fun withMock(profile: String = "tv", block: suspend (MockRoku) -> Unit) {
        MockRoku.start(profile).use { mock ->
            runBlocking {
                withTimeout(60.seconds) { block(mock) }
            }
        }
    }
}
