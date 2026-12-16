// Ported from ios/Packages/Protocols/Tests/RokuECPTests/RokuECPCommandTests.swift.
package app.telemote.protocols.roku

import app.telemote.core.Bytes
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.KeyAction
import app.telemote.core.RemoteKey
import app.telemote.core.TVApp
import app.telemote.core.TVChannel
import app.telemote.core.TVError
import app.telemote.core.TVInput
import app.telemote.core.VolumeState
import app.telemote.transport.HttpRequest
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Commands, lists and icons against a connected Roku TV. */
class RokuEcpCommandTest {
    @Test
    fun keysUseKeypressAndNativeHolds() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        controller.perform(Command.Key(RemoteKey.Select, KeyAction.Tap))
        controller.perform(Command.Key(RemoteKey.Right, KeyAction.Down))
        controller.perform(Command.Key(RemoteKey.Right, KeyAction.Up))
        controller.perform(Command.Key(RemoteKey.PlayPause, KeyAction.Tap))
        controller.perform(Command.Key(RemoteKey.SkipBackward, KeyAction.Tap))
        controller.perform(Command.Key(RemoteKey.Info, KeyAction.Tap))
        val expected = listOf(
            "POST /keypress/Select", "POST /keydown/Right", "POST /keyup/Right", "POST /keypress/Play",
            "POST /keypress/InstantReplay", "POST /keypress/Info",
        )
        assertEquals(expected, tv.log)
    }

    @Test
    fun refusesKeysTheTvDoesNotHave() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        val absent = listOf(
            RemoteKey.Digit1, RemoteKey.Red, RemoteKey.Search, RemoteKey.Menu, RemoteKey.Stop, RemoteKey.Pause,
            RemoteKey.ButtonA, RemoteKey.Guide,
        )
        for (key in absent) {
            assertThrowsError(TVError.Unsupported, "$key") { controller.perform(Command.Key(key, KeyAction.Tap)) }
        }
        // Select has no native hold.
        assertThrowsError(TVError.Unsupported) { controller.perform(Command.Key(RemoteKey.Select, KeyAction.Down)) }
        assertTrue(tv.log.isEmpty())
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
    }

    @Test
    fun aKeyTheTvRejectsIsWithdrawn() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        tv.respond("POST /keypress/InstantReplay", FixtureTv.Answer.Fixture("keypress-unknown-key"))
        assertThrowsError(TVError.Unsupported) { controller.perform(Command.Key(RemoteKey.SkipBackward, KeyAction.Tap)) }
        val state = controller.state.value
        assertFalse(RemoteKey.SkipBackward in state.supportedKeys)
        assertEquals(ConnectionState.Connected, state.connection)
    }

    @Test
    fun typesTextOneCharacterAtATime() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        controller.perform(Command.Text("é€ a"))
        controller.perform(Command.DeleteBackward(2))
        controller.perform(Command.SubmitText)
        val expected = listOf(
            "POST /keypress/Lit_%C3%A9", "POST /keypress/Lit_%E2%82%AC", "POST /keypress/Lit_%20",
            "POST /keypress/Lit_a", "POST /keypress/Backspace", "POST /keypress/Backspace", "POST /keypress/Enter",
        )
        assertEquals(expected, tv.log)
        // Command refuses these when it is made (iOS: the controller refuses them), so none reaches the TV.
        assertThrows<IllegalArgumentException> { Command.Text("a".repeat(Command.Limits.MAXIMUM_TEXT_LENGTH + 1)) }
        assertThrows<IllegalArgumentException> { Command.DeleteBackward(0) }
        assertEquals(expected.size, tv.log.size)
    }

    @Test
    fun launchesAppsWithDeepLinks() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        controller.perform(Command.LaunchApp("837", null))
        val reserved = "contentId=s1%3Ae2%20%26%20more%2Fx%3Fy%3Dz&mediaType=series"
        controller.perform(Command.LaunchApp("12", reserved))
        controller.perform(Command.LaunchApp("151908", "a1b2c3d4e5f60718"))
        val expected = listOf(
            "POST /launch/837", "POST /launch/12?$reserved", "POST /launch/151908?contentId=a1b2c3d4e5f60718",
        )
        assertEquals(expected, tv.log)
        assertEquals("151908", controller.state.value.foregroundAppId)
        controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap))
        assertNull(controller.state.value.foregroundAppId)
    }

    @Test
    fun launchingAnAppThatIsNotInstalledIsUnsupported() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        tv.respond("POST /launch/99999", FixtureTv.Answer.Fixture("launch-not-installed"))
        assertThrowsError(TVError.Unsupported) { controller.perform(Command.LaunchApp("99999", null)) }
        // An empty id cannot be made (iOS: the controller refuses it).
        assertThrows<IllegalArgumentException> { Command.LaunchApp("", null) }
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
    }

    @Test
    fun listsAppsInputsAndChannels() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        val apps = controller.apps()
        assertEquals(listOf("12", "837", "13", "151908", "41468", "74519", "600001"), apps.map { it.id })
        assertEquals(TVApp("12", "Netflix", FixtureTv.ORIGIN + "/query/icon/12"), apps.first())
        assertTrue("Tubi - Free Movies & TV" in apps.map { it.name })
        assertEquals("Müzik Dünyası", apps.last().name)
        val expectedInputs = listOf(
            TVInput("tvinput.dtv", "Live TV"),
            TVInput("tvinput.hdmi1", "Game console"),
            TVInput("tvinput.hdmi2", "HDMI 2"),
            TVInput("tvinput.hdmi3", "HDMI 3"),
            TVInput("tvinput.cvbs", "AV"),
        )
        assertEquals(expectedInputs, controller.inputs())
        // 9.1 is hidden by the user.
        val expectedChannels = listOf(
            TVChannel("2.1", "2.1", "WTLM-HD"),
            TVChannel("2.2", "2.2", "WTLM-SD"),
            TVChannel("7.1", "7.1", "Metro News"),
            TVChannel("11.1", "11.1", "Arts & Science"),
        )
        assertEquals(expectedChannels, controller.channels())
        // `inputs()` reads the input on screen alongside its list.
        val requests = listOf("GET /query/active-app", "GET /query/apps", "GET /query/apps", "GET /query/tv-channels")
        assertEquals(requests, tv.log.sorted())
    }

    @Test
    fun switchesInputsAndChannels() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        controller.perform(Command.SwitchInput("tvinput.hdmi2"))
        assertEquals("tvinput.hdmi2", controller.state.value.foregroundAppId)
        controller.perform(Command.OpenChannel("7.1"))
        assertEquals(listOf("POST /launch/tvinput.hdmi2", "POST /launch/tvinput.dtv?ch=7.1"), tv.log)
        assertEquals("tvinput.dtv", controller.state.value.foregroundAppId)
        assertThrowsError(TVError.Unsupported) { controller.perform(Command.SwitchInput("12")) }
    }

    @Test
    fun setsMuteFromTheReportedState() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        tv.respond("GET /query/audio-device", audioDevice(volume = 23, muted = true))
        controller.perform(Command.SetMute(true))
        // Already muted: nothing to send.
        controller.perform(Command.SetMute(true))
        assertEquals(listOf("POST /keypress/VolumeMute", "GET /query/audio-device"), tv.log)
        assertEquals(VolumeState(level = 23, isMuted = true), controller.state.value.volume)
        // ECP has no volume level.
        assertThrowsError(TVError.Unsupported) { controller.perform(Command.SetVolume(40)) }
    }

    @Test
    fun readsTheVolumeAgainAfterVolumeKeys() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        tv.respond("GET /query/audio-device", audioDevice(volume = 24, muted = false))
        controller.perform(Command.Key(RemoteKey.VolumeUp, KeyAction.Down))
        controller.perform(Command.Key(RemoteKey.VolumeUp, KeyAction.Up))
        assertEquals(listOf("POST /keydown/VolumeUp", "POST /keyup/VolumeUp", "GET /query/audio-device"), tv.log)
        assertEquals(24, controller.state.value.volume?.level)
    }

    @Test
    fun unsupportedCommandsSendNothing() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        val commands = listOf(
            Command.SetVolume(10), Command.ScreenOff, Command.PointerMove(1.0, 1.0), Command.PointerClick,
            Command.PointerScroll(0.0, 1.0),
        )
        for (command in commands) {
            assertThrowsError(TVError.Unsupported, "$command") { controller.perform(command) }
        }
        assertTrue(tv.log.isEmpty())
    }

    @Test
    fun fetchesAppIconsAsImages() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        val icon = controller.iconData("12")
        assertEquals(listOf(0x89, 0x50, 0x4E, 0x47), (0 until 4).map { icon.unsigned(it) })
        assertThrowsError(TVError.Unsupported) { controller.iconData("99999") }
        tv.respond("GET /query/icon/837", FixtureTv.Answer.Text(200, "<html></html>"))
        val error = thrownBy { controller.iconData("837") }
        assertTrue(error?.isProtocolViolation == true, "$error")
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
    }

    @Test
    fun readsTheActiveAppAndMediaPlayer() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        tv.respond("GET /query/active-app", FixtureTv.Answer.Fixture("active-app-input"))
        tv.respond("GET /query/media-player", FixtureTv.Answer.Fixture("media-player-play"))
        assertEquals("tvinput.hdmi1", controller.activeApp().appId)
        assertEquals("tvinput.hdmi1", controller.state.value.foregroundAppId)
        assertEquals(RokuMediaPlayer.State.Play, controller.mediaPlayer().state)
    }

    @Test
    fun requestsUseTheIpLiteralAndEmptyCommandBodies() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap))
        val command = tv.http.requests.last()
        assertEquals(HttpRequest.Method.Post, command.method)
        assertEquals(FixtureTv.ORIGIN + "/keypress/Home", command.url.toString())
        assertEquals(Bytes.EMPTY, command.body)
        assertTrue(command.headers.isEmpty())
        assertEquals(2.seconds, command.timeout)
        val query = tv.http.requests.first()
        assertEquals(HttpRequest.Method.Get, query.method)
        assertNull(query.body)
        assertEquals(3.seconds, query.timeout)
        assertEquals(1_048_576, query.maximumResponseBytes)
    }

    @Test
    fun sendsOneCommandAtATime() = runTest {
        val tv = fixtureTv(FixtureTv.Configuration(latency = 3.milliseconds))
        val controller = tv.connectedController()
        val presses = List(8) { launch { controller.perform(Command.Key(RemoteKey.Select, KeyAction.Tap)) } }
        presses.forEach { it.join() }
        assertEquals(8, tv.log.size)
        assertEquals(1, tv.maximumConcurrentRequests)
    }

    @Test
    fun disconnectReleasesHeldKeys() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        controller.perform(Command.Key(RemoteKey.Right, KeyAction.Down))
        controller.disconnect()
        assertEquals(listOf("POST /keydown/Right", "POST /keyup/Right"), tv.log)
        assertEquals(ControllerState(connection = ConnectionState.Disconnected), controller.state.value)
    }

    @Test
    fun disconnectStopsTypingAndCancelsWaitingCommands() = runTest {
        val tv = fixtureTv(FixtureTv.Configuration(latency = 20.milliseconds))
        val controller = tv.connectedController()
        val typing = async { thrownBy { controller.perform(Command.Text("abcdefgh")) } }
        while (tv.log.none { it.startsWith("POST /keypress/Lit_") }) {
            delay(2.milliseconds)
        }
        // Waits for its turn behind the typing.
        val waiting = async { thrownBy { controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap)) } }
        delay(2.milliseconds)
        controller.disconnect()
        assertEquals(TVError.Cancelled, typing.await())
        assertEquals(TVError.Cancelled, waiting.await())
        assertTrue(tv.log.size < 8, "${tv.log}")
        assertFalse("POST /keypress/Home" in tv.log)
        assertEquals(ConnectionState.Disconnected, controller.state.value.connection)
    }

    private fun audioDevice(volume: Int, muted: Boolean): FixtureTv.Answer {
        val body = "<audio-device><global><muted>$muted</muted><volume>$volume</volume></global></audio-device>"
        return FixtureTv.Answer.Text(200, body)
    }
}
