// Ported from ios/Packages/Protocols/Tests/LGWebOSTests/LGMockTVIntegrationTests.swift and
// LGMockFrameTests.swift.
package app.telemote.protocols.lg

import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.InMemoryCredentialStore
import app.telemote.core.MacAddress
import app.telemote.core.RemoteKey
import app.telemote.core.VolumeState
import app.telemote.protocols.support.JsonValue
import app.telemote.transport.testing.Fixtures
import java.security.MessageDigest
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

/**
 * End-to-end tests against the mock LG TV (`tools/mock-tvs/lg`, profile webos26) over real sockets and
 * TLS, with `TELEMOTE_INTEGRATION=1`. [JdkWebSocketConnector] stands in for the app's OkHttp connector
 * until :transport has it on main:
 *
 *     TELEMOTE_INTEGRATION=1 ./gradlew :protocols:lg:test --tests '*LgMockTvIntegrationTest*'
 *
 * The mock listens on ports 13001 (wss) and 13000 (ws). A mock already running there
 * (`node tools/mock-tvs/lg/server.mjs --wss-port 13001 --ws-port 13000 --wol-port off`) is reset and
 * used; otherwise each test starts its own (`node` must be on the PATH) and stops it at the end. The
 * tests never switch the TV off: the mock would stay dark until a Wake-on-LAN packet arrives. Real
 * time, and every wait on the mock ends by itself.
 */
@EnabledIfEnvironmentVariable(named = "TELEMOTE_INTEGRATION", matches = "1")
internal class LgMockTvIntegrationTest {
    @Test
    fun pairsThroughThePromptAndReconnectsWithTheKey() = withMock { mock ->
        val keysBefore = mock.state()["clientKeyCount"]?.intValue ?: fail("a key count")
        val store = InMemoryCredentialStore()
        val pairing = RecordingPairing()
        val controller = mock.controller(store)
        controller.connect(pairing)
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        assertEquals(listOf("show", "finish"), pairing.events)
        val stored = store.credentials(MockLgTv.DEVICE_ID) ?: fail("credentials")
        assertEquals(true, stored.clientKey?.let(LgClientKey::isUsable))
        val certificate = Fixtures.pemCertificate(MockLgTv.CERTIFICATE)
        val pin = MessageDigest.getInstance("SHA-256").digest(certificate.toByteArray())
        assertTrue(pin.contentEquals(stored.pinnedCertificateSha256?.toByteArray()))
        controller.disconnect()

        // The stored key connects at once: no prompt, no new key.
        val again = mock.controller(store)
        again.connect(null)
        assertEquals(ConnectionState.Connected, again.state.value.connection)
        assertEquals(keysBefore + 1, mock.state()["clientKeyCount"]?.intValue)
        again.disconnect()
    }

    @Test
    fun reportsWhatTheTVSupports() = withMock { mock ->
        val controller = mock.pairedController()
        val expected = LgConnectionTest.WEBOS26_CAPABILITIES
        val state = MockLgTv.settledState(controller) { it.capabilities == expected }
        assertEquals(expected, state.capabilities)
        assertEquals(LgConnectionTest.POINTER_KEYS, state.supportedKeys)
        assertTrue(state.holdableKeys.isEmpty())
        assertEquals(VolumeState(level = 9, isMuted = false), state.volume)
        assertEquals(LgForegroundApp.LIVE_TV, state.foregroundAppId)
        assertEquals(null, state.currentInputId)
        val refreshed = controller.refreshedDevice()
        assertEquals("OLED65C25LB", refreshed?.model)
        assertEquals(MacAddress.parse("00:00:5E:00:53:01"), refreshed?.macAddress)
        controller.disconnect()
    }

    @Test
    fun changesVolumeAppsAndInputs() = withMock { mock ->
        val controller = mock.pairedController()
        controller.perform(Command.Key(RemoteKey.VolumeUp))
        var state = MockLgTv.settledState(controller) { it.volume?.level == 10 }
        assertEquals(10, state.volume?.level)
        controller.perform(Command.SetMute(true))
        state = MockLgTv.settledState(controller) { it.volume?.isMuted == true }
        assertEquals(true, state.volume?.isMuted)
        controller.perform(Command.LaunchApp("netflix"))
        state = MockLgTv.settledState(controller) { it.foregroundAppId == "netflix" }
        assertEquals("netflix", state.foregroundAppId)
        assertEquals(null, state.currentInputId)
        controller.perform(Command.SwitchInput("HDMI_2"))
        state = MockLgTv.settledState(controller) { it.currentInputId == "HDMI_2" }
        assertEquals("com.webos.app.hdmi2", state.foregroundAppId)
        assertEquals("HDMI_2", state.currentInputId)
        val tv = mock.state()
        assertEquals(10, tv["volume"]?.intValue)
        assertEquals(true, tv["muted"]?.boolValue)
        assertEquals("com.webos.app.hdmi2", tv["foregroundAppId"]?.stringValue)
        controller.disconnect()
    }

    @Test
    fun sendsButtonsPointerMovesAndText() = withMock { mock ->
        val controller = mock.pairedController()
        val mark = mock.lastEventSequence()
        controller.perform(Command.Key(RemoteKey.Home))
        controller.perform(Command.Key(RemoteKey.Right))
        controller.perform(Command.PointerMove(3.0, -2.0))
        controller.perform(Command.PointerClick)
        controller.perform(Command.Text("Merhaba"))
        controller.perform(Command.DeleteBackward(1))
        controller.perform(Command.Text("a dünya €"))
        controller.perform(Command.SubmitText)
        val events = mock.events(mark) { pointerMessages(it).size >= 4 }
        assertEquals(listOf("button HOME", "button RIGHT", "move 3 -2", "click"), pointerMessages(events))
        assertEquals("Merhaba dünya €", mock.state()["imeText"]?.stringValue)
        controller.disconnect()
    }

    @Test
    fun listsAppsInputsAndChannels() = withMock { mock ->
        val controller = mock.pairedController()
        val apps = controller.apps()
        assertEquals(listOf("com.webos.app.livetv", "netflix", "youtube.leanback.v4", "com.webos.app.browser"), apps.map { it.id })
        val icons = "http://${MockLgTv.HOST}:${MockLgProcess.PLAIN_PORT}/resources/"
        assertTrue(apps.all { it.iconUrl?.startsWith(icons) == true })
        assertEquals(listOf("PC", "HDMI 2", "HDMI 3", "HDMI 4"), controller.inputs().map { it.name })
        val channels = controller.channels()
        assertEquals(listOf("14", "15", "16"), channels.map { it.number })
        val last = channels.last()
        controller.perform(Command.OpenChannel(last.id))
        val tv = mock.state { it["channelId"]?.stringValue == last.id }
        assertEquals(last.id, tv["channelId"]?.stringValue)
        controller.disconnect()
    }

    /**
     * Malformed and oversized WebSocket frames from the TV ([LgMalformedFrames]) through the WebSocket
     * transport with the app's 8 MiB message limit. Reading frames is the transport's work; the
     * adapter's is what follows: the link ends with `Disconnected`, or the frame is ignored and the
     * link keeps working. A transport that stalls on a frame gets no further: the keep-alive,
     * shortened here, ends the link. Either way nothing hangs, the key stays, and the next automatic
     * connect uses it without a prompt.
     */
    @ParameterizedTest
    @MethodSource("malformedFrames")
    fun aMalformedFrameEndsTheLinkOrIsIgnored(frame: String) = withMock { mock ->
        val store = InMemoryCredentialStore()
        val timing = LgTiming(commandTimeout = 3.seconds, keepAliveInterval = 500.milliseconds, keepAliveTimeout = 2.seconds)
        val controller = mock.controller(store, timing)
        controller.connect(RecordingPairing())
        val paired = store.credentials(MockLgTv.DEVICE_ID) ?: fail("credentials")
        val keys = mock.state()["clientKeyCount"]?.intValue

        val injected = mock.control("inject", mapOf("frame" to JsonValue.Str(frame), "to" to JsonValue.Str("registered")))
        assertEquals(1, injected["sentTo"]?.intValue)
        val alive = answers(controller)
        val expected = if (alive) ConnectionState.Connected else ConnectionState.Disconnected
        assertEquals(expected, MockLgTv.settledState(controller) { it.connection == expected }.connection)
        if (frame in LgMalformedFrames.END_THE_LINK) {
            assertFalse(alive, "The link outlived $frame")
        }

        // The key stays, and the next automatic connect uses it: no prompt, no new key.
        if (!alive) {
            controller.connect(null)
        }
        assertTrue(answers(controller))
        assertEquals(paired, store.credentials(MockLgTv.DEVICE_ID))
        assertEquals(keys, mock.state()["clientKeyCount"]?.intValue)
        controller.disconnect()
    }

    companion object {
        @JvmStatic
        fun malformedFrames(): List<String> = LgMalformedFrames.NAMES

        /** Runs [body] against a fresh mock within a minute, and stops what the test started. */
        fun withMock(body: suspend CoroutineScope.(MockLgTv) -> Unit): Unit = runBlocking {
            withTimeout(60.seconds) {
                val mock = MockLgTv.start()
                try {
                    body(mock)
                } finally {
                    mock.stop()
                }
            }
        }

        /** True when the TV answers a command on the controller's link. */
        suspend fun answers(controller: LgController): Boolean = try {
            controller.perform(Command.SetMute(false))
            true
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            false
        }

        /** The pointer-socket messages the mock decoded, as `button HOME`, `move 3 -2` or `click`. */
        fun pointerMessages(events: List<Map<String, JsonValue>>): List<String> =
            events.filter { it["type"]?.stringValue == "pointer" }.map { event ->
                val message = event["message"]?.objectValue.orEmpty()
                when (val type = message["type"]?.stringValue ?: "?") {
                    "button" -> "button " + (message["name"]?.stringValue ?: "?")
                    "move", "scroll" -> {
                        val dx = message["dx"]?.intValue?.toString() ?: "?"
                        val dy = message["dy"]?.intValue?.toString() ?: "?"
                        "$type $dx $dy"
                    }
                    else -> type
                }
            }
    }
}
