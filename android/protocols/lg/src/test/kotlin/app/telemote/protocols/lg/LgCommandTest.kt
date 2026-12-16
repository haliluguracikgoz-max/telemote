// Ported from ios/Packages/Protocols/Tests/LGWebOSTests/LGCommandTests.swift.
package app.telemote.protocols.lg

import app.telemote.core.Bytes
import app.telemote.core.Capability
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.KeyAction
import app.telemote.core.RemoteKey
import app.telemote.core.TVApp
import app.telemote.core.TVError
import app.telemote.core.VolumeState
import app.telemote.transport.testing.Fixtures
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

/** A command and the fixture case whose client frame it must send. */
internal data class FrameCase(val command: Command, val file: String, val name: String) {
    override fun toString(): String = "$command sends $name"
}

internal class LgCommandTest {
    @ParameterizedTest
    @MethodSource("frameCases")
    fun sendsTheFixtureFrame(testCase: FrameCase) = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        val before = tv.core.received.size
        controller.perform(testCase.command)
        val requests = tv.core.received.drop(before).filter { it["type"]?.stringValue == "request" }
        val expected = LgFixtures.request(testCase.file, testCase.name)
        assertEquals(1, requests.size)
        assertEquals(expected.removing("id"), requests.last().removing("id"))
    }

    /**
     * The Kotlin contract refuses `DeleteBackward(0)`, text over 1,000 characters and an empty app id
     * when the command is made (core's tests), so they never reach the adapter.
     */
    @Test
    fun refusesWhatTheTVCannotDo() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        val before = tv.core.received.size
        val commands = listOf(
            Command.Key(RemoteKey.Up, KeyAction.Down),
            Command.Key(RemoteKey.Search),
            Command.Key(RemoteKey.PlayPause),
            Command.SwitchInput("bad\u0007id"),
            Command.OpenChannel("1".repeat(513)),
        )
        for (command in commands) {
            assertEquals(TVError.Unsupported, assertThrows<TVError>("$command") { controller.perform(command) })
        }
        assertEquals(before, tv.core.received.size)
        assertTrue(tv.core.pointerTexts.isEmpty())
    }

    @Test
    fun mapsFailedRequests() = runTest {
        val (tv, controller) = FakeLgTv.connected(this, timing = LgTiming(commandTimeout = 200.milliseconds))
        val missing = LgFixtures.reply("errors.json", "404.no-such-service")
        val refused = LgFixtures.reply("errors.json", "response.returnValue-false")
        tv.core.update { options ->
            options.replies = options.replies + (LgUri.LAUNCH to missing) + (LgUri.SET_MUTE to refused)
            options.silentUris = setOf(LgUri.SWITCH_INPUT)
        }
        assertEquals(TVError.Unsupported, assertThrows<TVError> { controller.perform(Command.LaunchApp("netflix")) })
        assertEquals(
            TVError.ProtocolViolation("SSAP request failed"),
            assertThrows<TVError> { controller.perform(Command.SetMute(true)) },
        )
        assertEquals(TVError.TimedOut, assertThrows<TVError> { controller.perform(Command.SwitchInput("HDMI_2")) })
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
    }

    companion object {
        const val YOUTUBE_LINK = "https://www.youtube.com/watch?v=aqz-KE-bpKQ"

        @JvmStatic
        fun frameCases(): List<FrameCase> = listOf(
            FrameCase(Command.Key(RemoteKey.VolumeUp), "ssap-audio.json", "volumeUp"),
            FrameCase(Command.Key(RemoteKey.VolumeDown), "ssap-audio.json", "volumeDown"),
            FrameCase(Command.SetVolume(12), "ssap-audio.json", "setVolume"),
            FrameCase(Command.SetMute(true), "ssap-audio.json", "setMute"),
            // The TV reported the sound on: mute toggles it off.
            FrameCase(Command.Key(RemoteKey.Mute), "ssap-audio.json", "setMute"),
            FrameCase(Command.LaunchApp("netflix"), "ssap-apps.json", "launch"),
            FrameCase(Command.LaunchApp("youtube.leanback.v4", YOUTUBE_LINK), "ssap-apps.json", "launch.with-params"),
            FrameCase(Command.SwitchInput("HDMI_2"), "ssap-tv.json", "switchInput"),
            FrameCase(Command.OpenChannel("1_31_16_16_3_516_8443"), "ssap-tv.json", "openChannel.by-id"),
            FrameCase(Command.Text("abc"), "ssap-ime.json", "insertText"),
            FrameCase(Command.Text("İstanbul çğıöşü مرحبا"), "ssap-ime.json", "insertText.unicode"),
            FrameCase(Command.DeleteBackward(3), "ssap-ime.json", "deleteCharacters"),
            FrameCase(Command.SubmitText, "ssap-ime.json", "sendEnterKey"),
            FrameCase(Command.ScreenOff, "ssap-power.json", "turnOffScreen"),
            FrameCase(Command.PowerOff, "ssap-power.json", "turnOff"),
            FrameCase(Command.Key(RemoteKey.Power), "ssap-power.json", "turnOff"),
            FrameCase(Command.Key(RemoteKey.PowerOff), "ssap-power.json", "turnOff"),
        )
    }
}

internal class LgPointerCommandTest {
    @Test
    fun buttonsGoToThePointerSocket() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        val before = tv.core.received.size
        val keys = listOf(
            RemoteKey.Up, RemoteKey.Down, RemoteKey.Left, RemoteKey.Right, RemoteKey.Select,
            RemoteKey.Back, RemoteKey.Home, RemoteKey.Digit5, RemoteKey.Red,
        )
        for (key in keys) {
            controller.perform(Command.Key(key))
        }
        assertEquals(LgFixtures.texts("pointer.json", "session.buttons", "client", "pointer"), tv.core.pointerTexts)
        assertEquals(before, tv.core.received.size)
    }

    @Test
    fun movesClicksAndScrolls() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        controller.perform(Command.PointerMove(10.0, -5.0))
        controller.perform(Command.PointerClick)
        controller.perform(Command.PointerScroll(0.0, 3.0))
        val session = LgFixtures.texts("pointer.json", "session.pointer", "client", "pointer")
        // The fixture's second move drags; commands never do.
        assertEquals(session.filterIndexed { index, _ -> index != 1 }, tv.core.pointerTexts)
    }

    @Test
    fun fractionsWaitForWholePixels() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        controller.perform(Command.PointerMove(0.5, 0.25))
        controller.perform(Command.PointerMove(0.75, 0.25))
        controller.perform(Command.PointerScroll(0.25, -0.25))
        assertEquals(listOf(LgPointerMessage.Move(1, 0, drag = false).text), tv.core.pointerTexts)
    }

    @Test
    fun reopensAClosedPointerSocket() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        val first = tv.core.latestPointer ?: fail("a pointer socket")
        first.close()
        waitUntil { controller.link?.pointer == null }
        controller.perform(Command.Key(RemoteKey.Home))
        assertEquals(2, tv.core.pointerCount)
        assertEquals(listOf(LgPointerMessage.Button("HOME").text), tv.core.latestPointer?.sentText)
        assertEquals(2, tv.core.requests(LgUri.GET_POINTER_INPUT_SOCKET).size)
    }

    @Test
    fun withoutThePointerSocketSomeKeysUseSsap() = runTest {
        val refused = LgFixtures.reply("pointer.json", "getPointerInputSocket.missing-permission")
        val options = FakeLgTv.Options.webOs26()
        options.replies = options.replies + (LgUri.GET_POINTER_INPUT_SOCKET to refused)
        val (tv, controller) = FakeLgTv.connected(this, options)
        val state = controller.state.value
        assertFalse(Capability.Dpad in state.capabilities)
        assertFalse(Capability.Pointer in state.capabilities)
        assertTrue(state.capabilities.containsAll(listOf(Capability.Channel, Capability.MediaTransport)))
        val keys = setOf(
            RemoteKey.VolumeUp, RemoteKey.VolumeDown, RemoteKey.Mute, RemoteKey.Power, RemoteKey.PowerOff,
            RemoteKey.ChannelUp, RemoteKey.ChannelDown, RemoteKey.Play, RemoteKey.Pause, RemoteKey.Stop,
            RemoteKey.Rewind, RemoteKey.FastForward,
        )
        assertEquals(keys, state.supportedKeys)
        controller.perform(Command.Key(RemoteKey.Play))
        controller.perform(Command.Key(RemoteKey.ChannelUp))
        assertEquals(1, tv.core.requests(LgUri.MEDIA_PLAY).size)
        assertEquals(1, tv.core.requests(LgUri.CHANNEL_UP).size)
        assertEquals(TVError.Unsupported, assertThrows<TVError> { controller.perform(Command.Key(RemoteKey.Home)) })
        assertEquals(TVError.Unsupported, assertThrows<TVError> { controller.perform(Command.PointerClick) })
        assertEquals(1, tv.core.requests(LgUri.GET_POINTER_INPUT_SOCKET).size)
        assertEquals(0, tv.core.pointerCount)
    }

    @Test
    fun ignoresAPointerSocketOnAnotherHost() = runTest {
        val reply = LgFixtures.reply("pointer.json", "getPointerInputSocket.wss")
        val elsewhere = obj(
            "returnValue" to true,
            "socketPath" to "wss://203.0.113.7:3001/resources/0123456789abcdef/netinput.pointer.sock",
        )
        val options = FakeLgTv.Options.webOs26()
        options.replies = options.replies + (LgUri.GET_POINTER_INPUT_SOCKET to reply.setting("payload", elsewhere))
        val (tv, controller) = FakeLgTv.connected(this, options)
        assertFalse(Capability.Pointer in controller.state.value.capabilities)
        assertEquals(0, tv.core.pointerCount)
        assertTrue(tv.core.urls.all { it.toString().startsWith("wss://192.168.1.50:") })
    }

    @Test
    fun mutesWithTheButtonWhenTheStateIsUnknown() = runTest {
        val options = FakeLgTv.Options.webOs26()
        options.replies = options.replies - LgUri.GET_VOLUME
        val (tv, controller) = FakeLgTv.connected(this, options)
        assertNull(controller.state.value.volume)
        controller.perform(Command.Key(RemoteKey.Mute))
        assertEquals(listOf(LgPointerMessage.Button("MUTE").text), tv.core.pointerTexts)
        assertTrue(tv.core.requests(LgUri.SET_MUTE).isEmpty())
    }
}

internal class LgPowerTest {
    @Test
    fun wakesATVInStandby() = runTest {
        val device = FakeLgTv.device(macAddress = LgFixtures.WIRED_MAC)
        val (tv, controller) = FakeLgTv.connected(this, device = device)
        val standby = LgFixtures.frames("subscriptions.json", "power-state.quick-start", "tv")
        tv.core.push(LgUri.GET_POWER_STATE, standby.last()["payload"] ?: fail("a payload"))
        controller.perform(Command.SetMute(false))
        val before = tv.core.received.size
        controller.perform(Command.Key(RemoteKey.Power))
        assertEquals(before, tv.core.received.size)
        val wired = magicPacket("magic-packet.wired")
        val wifi = magicPacket("magic-packet.wifi")
        val sent = tv.datagrams.sent
        assertEquals(List(6) { wired } + List(6) { wifi }, sent.map { it.payload })
        assertTrue(sent.all { it.host == LgFixtures.TV_HOST })
        val ports = listOf(9, 7, 9, 7, 9, 7)
        assertEquals(ports + ports, sent.map { it.port })
        assertTrue(tv.datagrams.broadcasts.isEmpty())
    }

    @Test
    fun needsAnAddressToWake() = runTest {
        val options = FakeLgTv.Options.webOs26()
        options.replies = options.replies - LgUri.GET_NETWORK_INFO
        val (tv, controller) = FakeLgTv.connected(this, options)
        val standby = LgFixtures.frames("subscriptions.json", "power-state.turn-off", "tv")
        tv.core.push(LgUri.GET_POWER_STATE, standby.last()["payload"] ?: fail("a payload"))
        controller.perform(Command.SetMute(false))
        assertEquals(TVError.Unsupported, assertThrows<TVError> { controller.perform(Command.PowerOn) })
        assertTrue(tv.datagrams.sent.isEmpty())
        assertFalse(Capability.PowerOn in controller.state.value.capabilities)
    }

    @Test
    fun turnsTheScreenBackOn() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        controller.perform(Command.PowerOn)
        assertTrue(tv.core.requests(LgUri.TURN_ON_SCREEN).isEmpty())
        controller.perform(Command.ScreenOff)
        controller.perform(Command.PowerOn)
        assertEquals(1, tv.core.requests(LgUri.TURN_ON_SCREEN).size)
        // A screen that is already on answers -102: still a success.
        val alreadyOn = LgFixtures.reply("ssap-power.json", "turnOnScreen.already-on")
        tv.core.update { it.replies = it.replies + (LgUri.TURN_ON_SCREEN to alreadyOn) }
        controller.perform(Command.ScreenOff)
        controller.perform(Command.PowerOn)
        controller.perform(Command.PowerOn)
        assertEquals(2, tv.core.requests(LgUri.TURN_ON_SCREEN).size)
        assertTrue(tv.datagrams.sent.isEmpty())
    }

    @Test
    fun usesTheOlderScreenServiceOnWebOs4() = runTest {
        val options = FakeLgTv.Options.webOs26()
        options.hello = options.hello.setting("deviceOSReleaseVersion", json("4.4.3"))
        options.replies = options.replies +
            (LgUri.TURN_OFF_SCREEN to LgFixtures.reply("ssap-power.json", "turnOffScreen.legacy-404")) +
            (LgUri.LEGACY_TURN_OFF_SCREEN to LgFixtures.reply("ssap-power.json", "tv.power.turnOffScreen"))
        val (tv, controller) = FakeLgTv.connected(this, options)
        controller.perform(Command.ScreenOff)
        controller.perform(Command.ScreenOff)
        assertEquals(1, tv.core.requests(LgUri.TURN_OFF_SCREEN).size)
        val legacy = tv.core.requests(LgUri.LEGACY_TURN_OFF_SCREEN)
        val expected = LgFixtures.request("ssap-power.json", "tv.power.turnOffScreen")
        assertEquals(2, legacy.size)
        assertEquals(expected.removing("id"), legacy.first().removing("id"))
    }

    @Test
    fun noScreenOffBeforeWebOs4() = runTest {
        val options = FakeLgTv.Options.webOs26()
        options.hello = options.hello.setting("deviceOSReleaseVersion", json("3.5.0"))
        val (tv, controller) = FakeLgTv.connected(this, options)
        assertFalse(Capability.ScreenOff in controller.state.value.capabilities)
        assertEquals(TVError.Unsupported, assertThrows<TVError> { controller.perform(Command.ScreenOff) })
        assertTrue(tv.core.requests(LgUri.TURN_OFF_SCREEN).isEmpty())
    }

    private fun magicPacket(name: String): Bytes {
        val hex = LgFixtures.steps("wol.json", name).firstOrNull()?.get("hex")?.stringValue ?: fail("$name has hex")
        return Fixtures.hexBytes(hex)
    }
}

internal class LgListTest {
    @Test
    fun listsAppsInputsAndChannels() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        assertEquals(
            listOf("com.webos.app.livetv", "netflix", "youtube.leanback.v4", "com.webos.app.browser"),
            controller.apps().map { it.id },
        )
        assertEquals(listOf("PC", "HDMI 2", "HDMI 3", "HDMI 4"), controller.inputs().map { it.name })
        assertEquals(listOf("14", "15", "16"), controller.channels().map { it.number })
        assertEquals(1, tv.core.requests(LgUri.LIST_LAUNCH_POINTS).size)
        assertEquals(1, tv.core.requests(LgUri.GET_EXTERNAL_INPUT_LIST).size)
        assertEquals(1, tv.core.requests(LgUri.GET_CHANNEL_LIST).size)
    }

    @Test
    fun asksForChannelsOnlyInLiveTV() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        val frames = LgFixtures.frames("subscriptions.json", "foreground-app.after-launch", "tv")
        tv.core.push(LgUri.GET_FOREGROUND_APP_INFO, frames.last()["payload"] ?: fail("a payload"))
        controller.perform(Command.SetMute(false))
        val state = controller.state.value
        assertEquals("netflix", state.foregroundAppId)
        assertFalse(Capability.ChannelList in state.capabilities)
        assertEquals(TVError.Unsupported, assertThrows<TVError> { controller.channels() })
        assertTrue(tv.core.requests(LgUri.GET_CHANNEL_LIST).isEmpty())
    }

    @Test
    fun followsLaunchPointChanges() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        val delta = LgFixtures.frames("subscriptions.json", "launch-points.delta", "tv")
        tv.core.push(LgUri.LIST_LAUNCH_POINTS, delta.last()["payload"] ?: fail("a payload"))
        controller.perform(Command.SetMute(false))
        assertEquals(listOf("com.webos.app.livetv", "netflix", "com.webos.app.browser"), controller.apps().map { it.id })
        val added = obj("id" to "com.example.tv", "title" to "Example", "change" to "added", "returnValue" to true)
        tv.core.push(LgUri.LIST_LAUNCH_POINTS, added)
        controller.perform(Command.SetMute(false))
        assertEquals(TVApp(id = "com.example.tv", name = "Example"), controller.apps().last())
    }

    @Test
    fun followsTheVolume() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        val updates = LgFixtures.frames("subscriptions.json", "volume.updates", "tv")
        tv.core.push(LgUri.GET_VOLUME, updates.drop(1).first()["payload"] ?: fail("a payload"))
        val state = controller.waitForState { it.volume?.level == 10 }
        assertEquals(VolumeState(level = 10, isMuted = false), state.volume)
    }

    @Test
    fun externalSpeakersOnlyStep() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        val status = obj("volume" to -1, "muteStatus" to false, "adjustVolume" to false, "maxVolume" to 100)
        tv.core.push(LgUri.GET_VOLUME, obj("volumeStatus" to status, "returnValue" to true))
        controller.perform(Command.Key(RemoteKey.VolumeUp))
        val state = controller.state.value
        assertEquals(VolumeState(level = null, isMuted = false), state.volume)
        assertFalse(Capability.AbsoluteVolume in state.capabilities)
        assertEquals(TVError.Unsupported, assertThrows<TVError> { controller.perform(Command.SetVolume(20)) })
    }

    @Test
    fun followsTextFocusOnceTheKeyboardIsUsed() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        assertTrue(tv.core.requests(LgUri.REGISTER_REMOTE_KEYBOARD).isEmpty())
        controller.perform(Command.Text("abc"))
        controller.perform(Command.SubmitText)
        assertEquals(1, tv.core.requests(LgUri.REGISTER_REMOTE_KEYBOARD).size)
        val frames = LgFixtures.frames("ssap-ime.json", "registerRemoteKeyboard", "tv")
        tv.core.push(LgUri.REGISTER_REMOTE_KEYBOARD, frames.last()["payload"] ?: fail("a payload"))
        assertTrue(controller.waitForState { it.isTextInputFocused }.isTextInputFocused)
    }
}
