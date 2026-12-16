// Ported from ios/Packages/Protocols/Tests/RokuECPTests/RokuECPControllerTests.swift.
package app.telemote.protocols.roku

import app.cash.turbine.Event
import app.cash.turbine.test
import app.telemote.core.Capability
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.InMemoryCredentialStore
import app.telemote.core.KeyAction
import app.telemote.core.MacAddress
import app.telemote.core.RemoteKey
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.core.VolumeState
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.transport.HttpResponse
import app.telemote.transport.TransportError
import app.telemote.transport.testing.FakeClientIdentityProvider
import app.telemote.transport.testing.FakeDatagramSender
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.FakeStreamConnector
import app.telemote.transport.testing.FakeWebSocketConnector
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Connecting, "Control by mobile apps", power and the state the controller publishes. */
class RokuEcpControllerTest {
    @Test
    fun connectsToARokuTv() = runTest {
        val tv = fixtureTv()
        val controller = tv.controller()
        controller.connect(null)
        val state = controller.state.value
        assertEquals(ConnectionState.Connected, state.connection)
        assertEquals(ROKU_TV_CAPABILITIES, state.capabilities)
        val holdable = setOf(
            RemoteKey.Up, RemoteKey.Down, RemoteKey.Left, RemoteKey.Right, RemoteKey.VolumeUp, RemoteKey.VolumeDown,
            RemoteKey.ChannelUp, RemoteKey.ChannelDown, RemoteKey.Rewind, RemoteKey.FastForward,
        )
        assertEquals(holdable, state.holdableKeys)
        val basics = setOf(RemoteKey.Select, RemoteKey.Back, RemoteKey.Home, RemoteKey.Power, RemoteKey.Mute)
        assertTrue(state.supportedKeys.containsAll(holdable + basics))
        val absent = setOf(
            RemoteKey.Search, RemoteKey.Digit1, RemoteKey.Red, RemoteKey.Menu, RemoteKey.Stop, RemoteKey.Pause,
            RemoteKey.ButtonA,
        )
        assertTrue(state.supportedKeys.intersect(absent).isEmpty())
        assertEquals(VolumeState(level = 23, isMuted = false), state.volume)
        assertNull(state.foregroundAppId)
        assertEquals(RokuControlMode.Enabled, controller.controlMode)
        // device-info first; the mode is known, so no icon probe.
        assertEquals("GET /query/device-info", tv.log.first())
        val expected = setOf(
            "GET /query/device-info", "GET /query/apps", "GET /query/active-app", "GET /query/tv-channels",
            "GET /query/audio-device",
        )
        assertEquals(expected, tv.log.toSet())
    }

    @Test
    fun streamingStickOffersWhatHdmiCecAllows() = runTest {
        val tv = fixtureTv(FixtureTv.Configuration(profile = FixtureTv.Profile.Stick))
        val controller = tv.controller()
        controller.connect(null)
        val state = controller.state.value
        val expected = setOf(
            Capability.Dpad, Capability.Touchpad, Capability.MediaTransport, Capability.Keyboard, Capability.Volume,
            Capability.Mute, Capability.Power, Capability.PowerOn, Capability.AppList, Capability.AppLaunch,
            Capability.AppIcons, Capability.DeepLink,
        )
        assertEquals(expected, state.capabilities)
        assertFalse(RemoteKey.ChannelUp in state.supportedKeys)
        assertNull(state.volume)
        // A player is not a TV, and Roku OS 15.2 has no audio-device query.
        assertEquals(setOf("GET /query/device-info", "GET /query/apps", "GET /query/active-app"), tv.log.toSet())
        assertThrowsError(TVError.Unsupported) { controller.inputs() }
        assertThrowsError(TVError.Unsupported) { controller.channels() }
    }

    @Test
    fun playerWithoutCecFlagsHasNoVolumeOrPower() = runTest {
        val tv = fixtureTv(FixtureTv.Configuration(profile = FixtureTv.Profile.Stick))
        val body = "<device-info><is-tv>false</is-tv><ecp-setting-mode>enabled</ecp-setting-mode></device-info>"
        tv.respond("GET /query/device-info", FixtureTv.Answer.Text(200, body))
        val controller = tv.controller()
        controller.connect(null)
        val state = controller.state.value
        val hidden = setOf(Capability.Volume, Capability.Mute, Capability.Power, Capability.PowerOn)
        assertTrue(state.capabilities.intersect(hidden).isEmpty())
        tv.clearLog()
        assertThrowsError(TVError.Unsupported) { controller.perform(Command.Key(RemoteKey.VolumeUp, KeyAction.Tap)) }
        assertThrowsError(TVError.Unsupported) { controller.perform(Command.PowerOff) }
        assertTrue(tv.log.isEmpty())
    }

    @Test
    fun limitedModeFailsWithTheGuideAndIsTestedAgain() = runTest {
        val tv = fixtureTv(FixtureTv.Configuration(mode = FixtureTv.Mode.Limited))
        val controller = tv.controller()
        assertThrowsError(TVError.LimitedMode) { controller.connect(null) }
        assertEquals(ControllerState(connection = ConnectionState.Failed(TVError.LimitedMode)), controller.state.value)
        assertEquals(RokuControlMode.Limited, controller.controlMode)
        // device-info says so: nothing is sent that the TV would refuse.
        assertEquals(listOf("GET /query/device-info"), tv.log)
        // The user switches the setting to Enabled; "Test again" connects.
        tv.setMode(FixtureTv.Mode.Enabled)
        controller.connect(null)
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        assertEquals(RokuControlMode.Enabled, controller.controlMode)
    }

    @Test
    fun disabledControlIsReportedAsLimitedMode() = runTest {
        val tv = fixtureTv(FixtureTv.Configuration(mode = FixtureTv.Mode.Disabled))
        val controller = tv.controller()
        assertThrowsError(TVError.LimitedMode) { controller.connect(null) }
        assertEquals(RokuControlMode.Disabled, controller.controlMode)
        assertEquals(ConnectionState.Failed(TVError.LimitedMode), controller.state.value.connection)
    }

    @Test
    fun bareForbiddenIsReportedAsLimitedMode() = runTest {
        val tv = fixtureTv()
        tv.respond("GET /query/device-info", FixtureTv.Answer.Fixture("device-info-hostname-host-header"))
        val controller = tv.controller()
        assertThrowsError(TVError.LimitedMode) { controller.connect(null) }
        assertEquals(RokuControlMode.Unknown, controller.controlMode)
    }

    @Test
    fun firmwareWithoutTheModeFieldIsProbed() = runTest {
        val tv = fixtureTv(FixtureTv.Configuration(mode = FixtureTv.Mode.EnabledWithoutModeField))
        val controller = tv.controller()
        controller.connect(null)
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        assertEquals(RokuControlMode.Enabled, controller.controlMode)
        // The probe reads the first app's icon, which changes nothing on the TV.
        assertEquals("GET /query/icon/12", tv.log.last())
        assertTrue(tv.log.none { it.startsWith("POST") })
    }

    @Test
    fun firmwareWithoutTheModeFieldInLimitedMode() = runTest {
        val tv = fixtureTv(FixtureTv.Configuration(mode = FixtureTv.Mode.LimitedWithoutModeField))
        val controller = tv.controller()
        assertThrowsError(TVError.LimitedMode) { controller.connect(null) }
        assertEquals(RokuControlMode.Limited, controller.controlMode)
        assertTrue(tv.log.none { it.startsWith("POST") })
    }

    @Test
    fun refusedIconProbeMeansLimitedMode() = runTest {
        val tv = fixtureTv(FixtureTv.Configuration(mode = FixtureTv.Mode.EnabledWithoutModeField))
        tv.respond("GET /query/icon/12", FixtureTv.Answer.Fixture("icon-limited"))
        val controller = tv.controller()
        assertThrowsError(TVError.LimitedMode) { controller.connect(null) }
        assertEquals(RokuControlMode.Limited, controller.controlMode)
    }

    @Test
    fun malformedDeviceInfoFailsTheConnection() = runTest {
        val tv = fixtureTv()
        tv.respond("GET /query/device-info", FixtureTv.Answer.Text(200, "<html><body>Error</body></html>"))
        val controller = tv.controller()
        val error = thrownBy { controller.connect(null) }
        assertTrue(error?.isProtocolViolation == true, "$error")
        val connection = controller.state.value.connection
        assertTrue(connection is ConnectionState.Failed && connection.error.isProtocolViolation, "$connection")
    }

    @Test
    fun invalidHostIsUnreachableWithoutARequest() = runTest {
        val http = FakeHttpClient { HttpResponse(200) }
        val device = TVDevice(tvProtocol = TVProtocol.RokuEcp, name = "Roku", host = "bad host/")
        val controller = RokuEcpController(device, http, StandardTestDispatcher(testScheduler))
        assertThrowsError(TVError.Unreachable) { controller.connect(null) }
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun ipv6HostsAreBracketedAndPortsKept() = runTest {
        val http = FakeHttpClient { throw TransportError.ConnectionRefused }
        val device = TVDevice(tvProtocol = TVProtocol.RokuEcp, name = "Roku", host = "fd00::1", port = 8_061)
        val controller = RokuEcpController(device, http, StandardTestDispatcher(testScheduler))
        assertThrowsError(TVError.ConnectionRefused) { controller.connect(null) }
        assertEquals("http://[fd00::1]:8061/query/device-info", http.requests.firstOrNull()?.url?.toString())
        assertEquals(ConnectionState.Disconnected, controller.state.value.connection)
    }

    @Test
    fun publishesEachStateChange() = runTest {
        // A little latency, so the collector sees each state before the next one replaces it.
        val tv = fixtureTv(FixtureTv.Configuration(latency = 1.milliseconds))
        val controller = tv.controller()
        controller.state.test {
            assertEquals(ConnectionState.Disconnected, awaitItem().connection)
            controller.connect(null)
            val connections = cancelAndConsumeRemainingEvents().mapNotNull { event ->
                (event as? Event.Item)?.value?.connection
            }
            assertTrue(ConnectionState.Connecting in connections, "$connections")
            assertEquals(ConnectionState.Connected, connections.last())
        }
    }

    @Test
    fun refreshedDeviceCarriesTheTvsOwnData() = runTest {
        val tv = fixtureTv()
        val controller = tv.controller()
        assertNull(controller.refreshedDevice())
        controller.connect(null)
        val device = controller.refreshedDevice()
        requireNotNull(device)
        assertEquals("Living Room & Den", device.name)
        assertEquals("Roku", device.manufacturer)
        assertEquals("Roku TV", device.model)
        assertEquals(MacAddress.parse("02:1a:2b:3c:4d:5e"), device.macAddress)
        assertEquals(setOf("uuid:roku:ecp:X01900ABC123"), device.hardwareIds)
        assertEquals(ROKU_TV_CAPABILITIES, device.capabilities)
        assertEquals(FixtureTv.HOST, device.host)
        assertEquals(controller.device.id, device.id)
    }

    @Test
    fun powerKeyFollowsThePowerMode() = runTest {
        val tv = fixtureTv(FixtureTv.Configuration(isStandby = true))
        val controller = tv.controller()
        controller.connect(null)
        tv.clearLog()
        // Standby (power-mode Ready): the power key turns the TV on.
        controller.perform(Command.Key(RemoteKey.Power, KeyAction.Tap))
        assertEquals(listOf("GET /query/device-info", "POST /keypress/PowerOn"), tv.log)
        tv.setStandby(false)
        tv.clearLog()
        controller.perform(Command.Key(RemoteKey.Power, KeyAction.Tap))
        assertEquals(listOf("GET /query/device-info", "POST /keypress/PowerOff"), tv.log)
        tv.clearLog()
        controller.perform(Command.PowerOn)
        controller.perform(Command.Key(RemoteKey.PowerOff, KeyAction.Tap))
        assertEquals(listOf("POST /keypress/PowerOn", "POST /keypress/PowerOff"), tv.log)
    }

    @Test
    fun adapterMakesARokuController() = runTest {
        val device = TVDevice(tvProtocol = TVProtocol.RokuEcp, name = "Roku", host = FixtureTv.HOST)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dependencies = AdapterDependencies(
            webSockets = FakeWebSocketConnector(failingWith = TransportError.UnsupportedOnThisPlatform),
            http = FakeHttpClient { HttpResponse(200) },
            streams = FakeStreamConnector(failingWith = TransportError.UnsupportedOnThisPlatform),
            datagrams = FakeDatagramSender(),
            clientIdentities = FakeClientIdentityProvider { _, _ -> throw TransportError.UnsupportedOnThisPlatform },
            credentials = InMemoryCredentialStore(),
            clientName = "Telemote",
            dispatcher = dispatcher,
            timeSource = testScheduler.timeSource,
        )
        val controller = RokuAdapter.makeController(device, dependencies)
        assertTrue(controller is RokuEcpController)
        assertSame(device, controller.device)
        assertEquals(TVProtocol.RokuEcp, RokuAdapter.tvProtocol)
        assertEquals(8060, RokuAdapter.DEFAULT_PORT)
    }

    companion object {
        val ROKU_TV_CAPABILITIES = setOf(
            Capability.Dpad, Capability.Touchpad, Capability.MediaTransport, Capability.Keyboard, Capability.Volume,
            Capability.Mute, Capability.Power, Capability.PowerOn, Capability.AppList, Capability.AppLaunch,
            Capability.AppIcons, Capability.DeepLink, Capability.InputList, Capability.InputSwitch, Capability.Channel,
            Capability.ChannelList,
        )
    }
}
