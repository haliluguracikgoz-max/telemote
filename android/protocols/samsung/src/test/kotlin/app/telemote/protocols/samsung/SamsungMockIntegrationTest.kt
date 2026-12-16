// Ported from ios/Packages/Protocols/Tests/SamsungTizenTests/SamsungMockIntegrationTests.swift.
package app.telemote.protocols.samsung

import app.telemote.core.Capability
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.InMemoryCredentialStore
import app.telemote.core.KeyAction
import app.telemote.core.PairingPrompt
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.protocols.samsung.MockSamsungTv.Companion.json
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestMethodOrder
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

/**
 * End-to-end tests against the mock Samsung TV (`tools/mock-tvs/samsung`, profile 2020) through
 * real sockets: the JDK's WebSocket with TOFU, HTTP and UDP ([JdkWebSocketConnector],
 * [JdkHttpClient], [MockWakeOnLanPort]). They run when `TELEMOTE_INTEGRATION=1` (CI sets it):
 *
 *     $env:TELEMOTE_INTEGRATION = "1"; & android/gw.ps1 -Tag samsung :protocols:samsung:test
 *
 * Each test uses the mock on its default ports ([MockSamsungTv]) and runs in real time. The last
 * one switches the TV off until it goes dark, then wakes it with Wake-on-LAN. The limit is two
 * minutes because one test keeps a silent channel open for 70 s (#21).
 */
@EnabledIfEnvironmentVariable(named = "TELEMOTE_INTEGRATION", matches = "1")
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
@Timeout(value = 2, unit = TimeUnit.MINUTES)
class SamsungMockIntegrationTest {
    @Test
    fun pairsThroughTheAllowPromptAndReconnectsWithTheToken() = mockTest { mock ->
        mock.control("/__mock/config", json("prompt" to "manual"))
        val store = InMemoryCredentialStore()
        val controller = mock.controller(store)
        val pairing = RecordingPairing()
        val connecting = async { controller.connect(pairing) }
        waitForState(controller) { it.connection == ConnectionState.Pairing(PairingPrompt.AcceptOnTV) }
        assertTrue(mock.answerPrompt("accept"))
        connecting.await()
        assertEquals(listOf<PairingPrompt>(PairingPrompt.AcceptOnTV), pairing.prompts)
        val stored = assertNotNull(store.credentials(MockSamsungTv.DEVICE_ID))
        assertTrue(stored.token?.isNotEmpty() == true)
        assertEquals(32, stored.pinnedCertificateSha256?.size)
        assertEquals("02:00:00:12:34:56", stored.extras["mac"])
        controller.disconnect()
        // The stored token skips the prompt.
        val again = mock.controller(store)
        again.connect(null)
        assertEquals(ConnectionState.Connected, again.state.value.connection)
        assertEquals(1, mock.state().promptsShown)
        again.disconnect()
    }

    @Test
    fun aDeniedPromptStopsPairing() = mockTest { mock ->
        mock.control("/__mock/config", json("prompt" to "deny"))
        val controller = mock.controller()
        assertThrowsTv(TVError.PairingRejected) { controller.connect(RecordingPairing()) }
        assertEquals(listOf("Telemote"), mock.state().denied)
    }

    @Test
    fun sendsKeysAndChannelNumbers() = mockTest { mock ->
        val controller = mock.pairedController()
        controller.perform(Command.Key(RemoteKey.VolumeUp, KeyAction.Tap))
        controller.perform(Command.Key(RemoteKey.Right, KeyAction.Down))
        controller.perform(Command.Key(RemoteKey.Right, KeyAction.Up))
        controller.perform(Command.OpenChannel("12"))
        val state = mock.state { it.keys.size >= 6 }
        val expected = listOf(
            "Click KEY_VOLUP", "Press KEY_RIGHT", "Release KEY_RIGHT", "Click KEY_1", "Click KEY_2", "Click KEY_ENTER",
        )
        assertEquals(expected, state.keys.map { "${it.cmd} ${it.key}" })
        controller.disconnect()
    }

    @Test
    fun typesIntoTheFocusedField() = mockTest { mock ->
        val controller = mock.pairedController()
        mock.control("/__mock/ime", json("action" to "start", "text" to ""))
        waitForState(controller) { it.isTextInputFocused }
        controller.perform(Command.Text("Merhaba"))
        controller.perform(Command.DeleteBackward(1))
        controller.perform(Command.Text("a dünya €"))
        controller.perform(Command.SubmitText)
        val state = mock.state { it.ime.ended }
        assertEquals("Merhaba dünya €", state.ime.text)
        assertEquals(listOf("Merhaba", "Merhab", "Merhaba dünya €"), state.texts.mapNotNull { it.text })
        assertEquals(1, state.textReceived)
        waitForState(controller) { !it.isTextInputFocused }
        controller.disconnect()
    }

    @Test
    fun movesThePointerWhileTouchIsOn() = mockTest { mock ->
        val controller = mock.pairedController()
        mock.control("/__mock/touch", json("enabled" to true))
        waitForState(controller) { Capability.Pointer in it.capabilities }
        controller.perform(Command.PointerMove(dx = 12.4, dy = -3.0))
        controller.perform(Command.PointerClick)
        val state = mock.state { it.mouse.size >= 2 }
        assertEquals(listOf("Move", "LeftClick"), state.mouse.map { it.cmd })
        assertEquals(12, state.mouse.firstOrNull()?.x)
        assertEquals(-3, state.mouse.firstOrNull()?.y)
        assertTrue(state.mouse.none { it.ignored })
        mock.control("/__mock/touch", json("enabled" to false))
        waitForState(controller) { Capability.Pointer !in it.capabilities }
        controller.disconnect()
    }

    @Test
    fun listsAndLaunchesApps() = mockTest { mock ->
        mock.control("/__mock/config", json("appList" to true))
        val controller = mock.pairedController()
        waitForState(controller) { Capability.AppList in it.capabilities }
        assertEquals(listOf("YouTube", "Netflix", "Prime Video", "Internet"), controller.apps().map { it.name })
        controller.perform(Command.LaunchApp("111299001912"))
        controller.perform(Command.LaunchApp("org.tizen.browser", deepLink = "https://example.com/"))
        assertThrowsTv(TVError.Unsupported) { controller.perform(Command.LaunchApp("3201901017640")) }
        val state = mock.state { it.launches.size >= 3 }
        assertEquals(listOf("DEEP_LINK", "NATIVE_LAUNCH", "DEEP_LINK"), state.launches.map { it.actionType })
        assertEquals(listOf(true, true, false), state.launches.map { it.ok })
        controller.disconnect()
    }

    @Test
    fun reconnectsAfterTheTvDropsTheChannel() = mockTest { mock ->
        val controller = mock.pairedController()
        mock.control("/__mock/disconnect", json("mode" to "eof"))
        waitForState(controller) { it.connection == ConnectionState.Disconnected }
        // A known token connects at once, so a denying prompt never comes up.
        mock.control("/__mock/config", json("prompt" to "deny"))
        controller.connect(null)
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        controller.disconnect()
    }

    /**
     * A TV that never pings and sends nothing: the channel stays open well past 60 s of silence,
     * and a key still reaches the TV afterwards (#21).
     */
    @Test
    fun staysConnectedThroughLongSilence() = mockTest(limit = 110.seconds) { mock ->
        mock.control("/__mock/config", json("pingIntervalMs" to 0))
        val controller = mock.pairedController()
        // The adapter never reconnects by itself: a drop now would still show at the end.
        delay(70.seconds)
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        controller.perform(Command.Key(RemoteKey.Home))
        val state = mock.state { current -> current.keys.any { it.key == "KEY_HOME" } }
        assertEquals(listOf("KEY_HOME"), state.keys.map { it.key })
        controller.disconnect()
    }

    /**
     * A TV that answers the stored token only after 3 s: the reconnect waits for it, without a
     * pairing screen and without a prompt (#21).
     */
    @Test
    fun reconnectsWithoutPairingWhenTheTvAnswersLate() = mockTest { mock ->
        val store = InMemoryCredentialStore()
        val paired = mock.controller(store)
        paired.connect(RecordingPairing())
        paired.disconnect()
        // A prompt would now be denied.
        mock.control("/__mock/config", json("connectDelayMs" to 3_000, "prompt" to "deny"))
        val controller = mock.controller(store)
        val started = TimeSource.Monotonic.markNow()
        controller.connect(null)
        assertTrue(started.elapsedNow() >= 3.seconds)
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        assertEquals(1, mock.state().promptsShown)
        controller.disconnect()
    }

    @Test
    fun switchesOffAndBackOnFromNetworkStandby() = mockTest { mock ->
        mock.control("/__mock/config", json("powerOffDelayMs" to 100))
        val controller = mock.pairedController()
        controller.perform(Command.PowerOff)
        waitForState(controller) { it.connection == ConnectionState.Asleep }
        assertEquals("standby", mock.state().power)
        controller.perform(Command.PowerOn)
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        val state = mock.state { it.power == "on" }
        assertEquals("on", state.power)
        controller.disconnect()
    }

    /** Runs last: the TV is unreachable until the magic packet arrives. */
    @Test
    @Order(Int.MAX_VALUE)
    fun wakesADarkTvWithWakeOnLan() = mockTest { mock ->
        mock.control("/__mock/config", json("powerOffDelayMs" to 100, "standbyWindowMs" to 300, "bootDelayMs" to 500))
        val controller = mock.pairedController()
        controller.perform(Command.PowerOff)
        waitForState(controller) { it.connection == ConnectionState.Asleep }
        mock.waitUntilDark()
        controller.perform(Command.PowerOn)
        val state = mock.waitUntilAwake()
        assertTrue(state.wol.isNotEmpty())
        assertTrue(state.wol.all { it.valid })
        controller.connect(null)
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        controller.disconnect()
    }
}

/** Runs [body] in real time against the mock in its start-up state, within [limit], then stops both. */
private fun mockTest(limit: Duration = 60.seconds, body: suspend CoroutineScope.(MockSamsungTv) -> Unit) {
    runBlocking {
        val mock = MockSamsungTv.start()
        try {
            withTimeout(limit) { body(mock) }
        } finally {
            mock.stop()
        }
    }
}

/** Returns once [controller] publishes a state that satisfies [condition]; fails after ten seconds. */
private suspend fun waitForState(controller: SamsungTizenController, condition: (ControllerState) -> Boolean) {
    withTimeoutOrNull(10.seconds) { controller.state.first(condition) }
        ?: fail("The controller never reached the state; it shows ${controller.state.value}")
}
