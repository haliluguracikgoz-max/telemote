// Ported from ios/Packages/Protocols/Tests/LGWebOSTests/LGWebOSTests.swift.
package app.telemote.protocols.lg

import app.telemote.core.Capability
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.MacAddress
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.core.VolumeState
import app.telemote.transport.ServerTrust
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class LgConnectionTest {
    @Test
    fun adapterMakesAnLgController() = runTest {
        val tv = FakeLgTv()
        val controller = LgAdapter.makeController(FakeLgTv.device(), tv.dependencies(this))
        assertTrue(controller is LgController)
        assertEquals(FakeLgTv.DEVICE_ID, controller.device.id)
        assertEquals(TVProtocol.LgWebOs, LgAdapter.tvProtocol)
    }

    @Test
    fun connectsWithTheStoredKey() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        val request = tv.connector.requests.first()
        assertEquals("wss://192.168.1.50:3001/", request.url.toString())
        assertEquals(ServerTrust.TrustOnFirstUse(FakeLgTv.PIN), request.trust)
        assertTrue(request.headers.isEmpty())
        val register = tv.core.frames("register").first()
        assertEquals(LgFixtures.request("handshake.json", "register.client-key-reuse"), register)
        assertEquals(1, tv.core.frames("hello").size)
    }

    @Test
    fun reportsWhatTheTVOffers() = runTest {
        val (_, controller) = FakeLgTv.connected(this)
        val state = controller.state.value
        assertEquals(WEBOS26_CAPABILITIES, state.capabilities)
        assertEquals(POINTER_KEYS, state.supportedKeys)
        assertTrue(state.holdableKeys.isEmpty())
        assertEquals(VolumeState(level = 9, isMuted = false), state.volume)
        assertEquals(LgForegroundApp.LIVE_TV, state.foregroundAppId)
        assertFalse(state.isTextInputFocused)
    }

    @Test
    fun aKnownMacAddressAddsPowerOn() = runTest {
        val device = FakeLgTv.device(macAddress = LgFixtures.WIRED_MAC)
        val (_, controller) = FakeLgTv.connected(this, device = device)
        val state = controller.state.value
        assertTrue(Capability.PowerOn in state.capabilities)
        assertTrue(RemoteKey.PowerOn in state.supportedKeys)
    }

    @Test
    fun reportsTheModelAndAWakeAddress() = runTest {
        val (_, controller) = FakeLgTv.connected(this)
        val refreshed = controller.refreshedDevice() ?: fail("a refreshed device")
        assertEquals("OLED65C25LB", refreshed.model)
        assertEquals(MacAddress.parse(LgFixtures.WIRED_MAC), refreshed.macAddress)
        assertEquals(WEBOS26_CAPABILITIES, refreshed.capabilities)
        assertEquals(FakeLgTv.device().name, refreshed.name)
    }

    @Test
    fun keepsTheWakeAddressChosenBefore() = runTest {
        val device = FakeLgTv.device(macAddress = LgFixtures.WIFI_MAC)
        val (_, controller) = FakeLgTv.connected(this, device = device)
        val refreshed = controller.refreshedDevice() ?: fail("a refreshed device")
        assertEquals(MacAddress.parse(LgFixtures.WIFI_MAC), refreshed.macAddress)
        controller.disconnect()
        assertNull(controller.refreshedDevice())
    }

    @Test
    fun remembersTheWakeAddresses() = runTest {
        val (tv, _) = FakeLgTv.connected(this)
        val credentials = tv.credentials() ?: fail("credentials")
        assertEquals("${LgFixtures.WIRED_MAC},${LgFixtures.WIFI_MAC}", credentials.extras[LgCredentialKey.MAC_ADDRESSES])
        assertEquals(LgFixtures.CLIENT_KEY, credentials.clientKey)
    }

    @Test
    fun fallsBackToPlainWebSocketsForOldTVs() = runTest {
        val options = FakeLgTv.Options.webOs26().apply { refusesSecurePort = true }
        val tv = FakeLgTv(options)
        val controller = tv.controller(this)
        controller.connect(RecordingPairing())
        val urls = tv.core.urls.take(2).map { it.toString() }
        assertEquals(listOf("wss://192.168.1.50:3001/", "ws://192.168.1.50:3000/"), urls)
        val credentials = tv.credentials() ?: fail("credentials")
        assertEquals(FakeLgTv.ISSUED_KEY, credentials.clientKey)
        assertNull(credentials.pinnedCertificateSha256)
        assertNull(credentials.extras[LgCredentialKey.TRANSPORT])
    }

    @Test
    fun neverFallsBackForATVSeenOverTls() = runTest {
        val options = FakeLgTv.Options.webOs26().apply { refusesSecurePort = true }
        val tv = FakeLgTv(options, FakeLgTv.paired())
        val controller = tv.controller(this)
        assertEquals(TVError.ConnectionRefused, assertThrows<TVError> { controller.connect(null) })
        assertEquals(listOf("wss://192.168.1.50:3001/"), tv.core.urls.map { it.toString() })
        assertEquals(ConnectionState.Failed(TVError.ConnectionRefused), controller.state.value.connection)
    }

    @Test
    fun connectsOnlyToLocalAddresses() = runTest {
        val tv = FakeLgTv(credentials = FakeLgTv.paired())
        val controller = tv.controller(this, FakeLgTv.device(host = "203.0.113.7"))
        assertEquals(TVError.UntrustedHost, assertThrows<TVError> { controller.connect(null) })
        assertTrue(tv.connector.requests.isEmpty())
    }

    @Test
    fun usesTheTlsPortDiscoveryFound() = runTest {
        val tv = FakeLgTv(credentials = FakeLgTv.paired())
        for (port in listOf(3_000, null, 3_443)) {
            val controller = tv.controller(this, FakeLgTv.device(port = port))
            controller.connect(null)
            controller.disconnect()
        }
        val mains = tv.core.urls.map { it.toString() }.filter { "netinput" !in it }
        assertEquals(listOf("wss://192.168.1.50:3001/", "wss://192.168.1.50:3001/", "wss://192.168.1.50:3443/"), mains)
    }

    @Test
    fun retriesWhileTheTVBoots() = runTest {
        val options = FakeLgTv.Options.webOs26().apply { booting = 2 }
        val timing = LgTiming(bootRetryDelay = 10.milliseconds)
        val (tv, controller) = FakeLgTv.connected(this, options, timing = timing)
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        assertEquals(3, tv.core.mainCount)
        assertEquals(3, tv.core.frames("register").size)
    }

    @Test
    fun givesUpOnATVThatKeepsBooting() = runTest {
        val options = FakeLgTv.Options.webOs26().apply { booting = 100 }
        val timing = LgTiming(bootRetryDelay = 10.milliseconds, bootRetries = 2)
        val tv = FakeLgTv(options, FakeLgTv.paired())
        val controller = tv.controller(this, timing = timing)
        assertEquals(TVError.ConnectionRefused, assertThrows<TVError> { controller.connect(null) })
        assertEquals(3, tv.core.mainCount)
        assertEquals(FakeLgTv.paired(), tv.credentials())
    }

    companion object {
        val WEBOS26_CAPABILITIES: Set<Capability> = setOf(
            Capability.Volume, Capability.Mute, Capability.Power, Capability.Keyboard, Capability.Dpad,
            Capability.NumberPad, Capability.MediaTransport, Capability.ColorKeys, Capability.Channel,
            Capability.Pointer, Capability.Touchpad, Capability.AbsoluteVolume, Capability.ScreenOff,
            Capability.AppList, Capability.AppLaunch, Capability.DeepLink, Capability.AppIcons,
            Capability.InputList, Capability.InputSwitch, Capability.ChannelList,
        )

        val POINTER_KEYS: Set<RemoteKey> = setOf(
            RemoteKey.Up, RemoteKey.Down, RemoteKey.Left, RemoteKey.Right, RemoteKey.Select, RemoteKey.Back,
            RemoteKey.Home, RemoteKey.Menu, RemoteKey.Exit, RemoteKey.Info, RemoteKey.Guide, RemoteKey.VolumeUp,
            RemoteKey.VolumeDown, RemoteKey.Mute, RemoteKey.ChannelUp, RemoteKey.ChannelDown, RemoteKey.Power,
            RemoteKey.PowerOff, RemoteKey.Digit0, RemoteKey.Digit1, RemoteKey.Digit2, RemoteKey.Digit3,
            RemoteKey.Digit4, RemoteKey.Digit5, RemoteKey.Digit6, RemoteKey.Digit7, RemoteKey.Digit8,
            RemoteKey.Digit9, RemoteKey.Play, RemoteKey.Pause, RemoteKey.Stop, RemoteKey.Rewind,
            RemoteKey.FastForward, RemoteKey.Record, RemoteKey.Red, RemoteKey.Green, RemoteKey.Yellow,
            RemoteKey.Blue, RemoteKey.Input, RemoteKey.Captions, RemoteKey.Settings,
        )
    }
}

internal class LgLifecycleTest {
    @Test
    fun reportsADroppedConnection() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        tv.core.drop()
        val state = controller.waitForState { it.connection == ConnectionState.Disconnected }
        assertTrue(state.capabilities.isEmpty())
        assertEquals(true, tv.core.latestPointer?.closed)
        assertEquals(TVError.Unreachable, assertThrows<TVError> { controller.perform(Command.Key(RemoteKey.VolumeUp)) })
    }

    @Test
    fun reconnectsAndSubscribesAgain() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        tv.core.drop()
        controller.waitForState { it.connection == ConnectionState.Disconnected }
        controller.connect(null)
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        assertEquals(2, tv.core.mainCount)
        assertEquals(2, tv.core.requests(LgUri.GET_VOLUME).size)
        assertEquals(2, tv.core.pointerCount)
    }

    @Test
    fun connectingTwiceKeepsTheConnection() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        controller.connect(null)
        assertEquals(1, tv.core.mainCount)
    }

    @Test
    fun disconnectClosesBothSockets() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        controller.disconnect()
        assertEquals(ConnectionState.Disconnected, controller.state.value.connection)
        assertEquals(true, tv.core.latestMain?.closed)
        assertEquals(true, tv.core.latestPointer?.closed)
        assertEquals(TVError.Unreachable, assertThrows<TVError> { controller.apps() })
    }

    @Test
    fun pingsATVThatAnswers() = runTest {
        // Long enough that the TV never looks silent.
        val timing = LgTiming(keepAliveInterval = 50.milliseconds, keepAliveTimeout = 30.seconds)
        val (tv, controller) = FakeLgTv.connected(this, timing = timing)
        val before = tv.core.requests(LgUri.GET_POWER_STATE).size
        while (tv.core.requests(LgUri.GET_POWER_STATE).size < before + 2) {
            delay(20.milliseconds)
        }
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        assertEquals(false, tv.core.latestMain?.closed)
    }

    @Test
    fun closesASilentConnection() = runTest {
        val timing = LgTiming(keepAliveInterval = 50.milliseconds, keepAliveTimeout = 200.milliseconds)
        val (tv, controller) = FakeLgTv.connected(this, timing = timing)
        tv.core.update { it.silentUris = setOf(LgUri.GET_POWER_STATE) }
        controller.waitForState { it.connection == ConnectionState.Disconnected }
        assertEquals(true, tv.core.latestMain?.closed)
    }

    /**
     * The TV accepted the key when registering, so a later "not registered" is no refusal of it: the
     * link ends like a drop, the key stays, and the reconnect's `register` decides.
     */
    @Test
    fun aRequestThatIsNotRegisteredKeepsTheKey() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        val before = tv.credentials()
        val notRegistered = LgFixtures.reply("errors.json", "401.not-registered")
        tv.core.update { it.replies = it.replies + (LgUri.VOLUME_UP to notRegistered) }
        assertEquals(TVError.Unreachable, assertThrows<TVError> { controller.perform(Command.Key(RemoteKey.VolumeUp)) })
        assertEquals(ConnectionState.Disconnected, controller.state.value.connection)
        assertEquals(true, tv.core.latestMain?.closed)
        assertEquals(before, tv.credentials())
        controller.connect(null)
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        assertEquals(before, tv.credentials())
    }

    @Test
    fun needsAConnectionForCommands() = runTest {
        val tv = FakeLgTv(credentials = FakeLgTv.paired())
        val controller = tv.controller(this)
        assertEquals(TVError.Unreachable, assertThrows<TVError> { controller.perform(Command.Key(RemoteKey.Home)) })
        assertEquals(TVError.Unreachable, assertThrows<TVError> { controller.inputs() })
        assertTrue(tv.connector.requests.isEmpty())
    }
}
