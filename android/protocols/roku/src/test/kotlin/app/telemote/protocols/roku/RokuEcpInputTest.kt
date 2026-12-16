// Ported from ios/Packages/Protocols/Tests/RokuECPTests/RokuECPInputTests.swift.
package app.telemote.protocols.roku

import app.telemote.core.Capability
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.KeyAction
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.core.TVInput
import app.telemote.transport.TransportError
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * The Source button (#27). A Roku TV lists its inputs (the `tvin` entries of `query/apps`, with the
 * names the TV shows) and switches by launching an input's `tvinput.*` id; players have neither.
 * Roku has no generic input key, only one key per input (`InputHDMI1`...), so [RemoteKey.Input] is
 * never offered and the button opens the in-app list.
 */
class RokuEcpInputTest {
    /**
     * Only a Roku TV (`is-tv`) whose app list has `tvin` entries offers the list and the switch, and
     * reports the input on screen. Everything else refuses both without a request and leaves
     * `currentInputId` null, and [RemoteKey.Input] is never a supported key.
     */
    @Test
    fun onlyARokuTvThatListsInputsOffersThem() = runTest {
        for (setup in SETUPS) {
            val tv = fixtureTv(FixtureTv.Configuration(profile = setup.profile))
            tv.respond("GET /query/apps", setup.apps)
            tv.respond("GET /query/active-app", FixtureTv.Answer.Fixture("active-app-input"))
            val controller = tv.connectedController()
            val state = controller.state.value
            val expected = if (setup.offersInputs) INPUT_CAPABILITIES else emptySet()
            assertEquals(expected, state.capabilities.intersect(INPUT_CAPABILITIES), setup.name)
            assertEquals("tvinput.hdmi1", state.foregroundAppId, setup.name)
            assertEquals(if (setup.offersInputs) "tvinput.hdmi1" else null, state.currentInputId, setup.name)
            assertFalse(RemoteKey.Input in state.supportedKeys, setup.name)
            assertThrowsError(TVError.Unsupported, setup.name) {
                controller.perform(Command.Key(RemoteKey.Input, KeyAction.Tap))
            }
            if (!setup.offersInputs) {
                assertThrowsError(TVError.Unsupported, setup.name) { controller.inputs() }
                assertThrowsError(TVError.Unsupported, setup.name) {
                    controller.perform(Command.SwitchInput("tvinput.hdmi1"))
                }
            }
            assertTrue(tv.log.isEmpty(), setup.name)
        }
    }

    /**
     * The `tvin` entries in the TV's order, with the names the TV shows: Live TV included, renamed
     * inputs as renamed, entities decoded, any script; the id when a name is empty.
     */
    @Test
    fun inputsKeepTheTvsOrderAndNames() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        val inputs = controller.inputs()
        val ids = listOf("tvinput.dtv", "tvinput.hdmi1", "tvinput.hdmi2", "tvinput.hdmi3", "tvinput.cvbs")
        assertEquals(ids, inputs.map { it.id })
        assertEquals("Live TV", inputs.first().name)
        assertTrue(TVInput("tvinput.hdmi1", "Game console") in inputs)
        val entries = listOf(
            """<app id="tvinput.dtv" type="tvin" version="1.0.0">Antenna TV</app>""",
            """<app id="12" type="appl" version="5.2.6100">Netflix</app>""",
            """<app id="tvinput.hdmi2" type="tvin" version="1.0.0">PS5 &amp; Xbox</app>""",
            """<app id="tvinput.hdmi1" type="tvin" version="1.0.0"> Uydu alıcısı </app>""",
            """<app id="tvinput.hdmi3" type="tvin" version="1.0.0"></app>""",
        )
        tv.respond("GET /query/apps", FixtureTv.Answer.Text(200, "<apps>" + entries.joinToString("") + "</apps>"))
        val expected = listOf(
            TVInput("tvinput.dtv", "Antenna TV"),
            TVInput("tvinput.hdmi2", "PS5 & Xbox"),
            TVInput("tvinput.hdmi1", "Uydu alıcısı"),
            TVInput("tvinput.hdmi3", "tvinput.hdmi3"),
        )
        assertEquals(expected, controller.inputs())
        assertEquals(listOf("12"), controller.apps().map { it.id })
    }

    /**
     * Reading the inputs also reads `query/active-app`, so `state.currentInputId` names the input on
     * screen (an HDMI input or Live TV) even after a switch with the TV's own remote. An app or the
     * home screen is no input, and a failed answer keeps the last known value.
     */
    @Test
    fun readingTheInputsFindsTheOneOnScreen() = runTest {
        val tv = fixtureTv()
        tv.respond("GET /query/active-app", FixtureTv.Answer.Fixture("active-app-input"))
        val controller = tv.connectedController()
        // Known from the connection already.
        assertEquals("tvinput.hdmi1", controller.state.value.currentInputId)
        val screens = listOf(
            "active-app-live-tv" to "tvinput.dtv",
            "active-app-app" to null,
            "active-app-home" to null,
            "active-app-input" to "tvinput.hdmi1",
        )
        for ((fixture, input) in screens) {
            tv.respond("GET /query/active-app", FixtureTv.Answer.Fixture(fixture))
            val inputs = controller.inputs()
            val state = controller.state.value
            assertEquals(input, state.currentInputId, fixture)
            if (input != null) {
                assertEquals(input, state.foregroundAppId, fixture)
                assertTrue(inputs.any { it.id == input }, fixture)
            }
        }
        tv.clearLog()
        val failures = listOf(FixtureTv.Answer.Text(503, ""), FixtureTv.Answer.Failure(TransportError.TimedOut))
        for (failure in failures) {
            tv.respond("GET /query/active-app", failure)
            assertEquals(5, controller.inputs().size)
            assertEquals("tvinput.hdmi1", controller.state.value.currentInputId)
        }
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        val requests = listOf("GET /query/active-app", "GET /query/active-app", "GET /query/apps", "GET /query/apps")
        assertEquals(requests, tv.log.sorted())
    }

    /**
     * `SwitchInput` launches the input's `tvinput.*` id and marks it as on screen. Ids that are not
     * inputs are refused without a request.
     */
    @Test
    fun switchingLaunchesTheInputsId() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        val ids = listOf("tvinput.dtv", "tvinput.hdmi1", "tvinput.cvbs")
        for (id in ids) {
            controller.perform(Command.SwitchInput(id))
            assertEquals(id, controller.state.value.currentInputId)
        }
        assertEquals(ids.map { "POST /launch/$it" }, tv.log)
        tv.clearLog()
        for (id in listOf("12", "tvinputhdmi1", "TVINPUT.hdmi1")) {
            assertThrowsError(TVError.Unsupported, id) { controller.perform(Command.SwitchInput(id)) }
        }
        // An empty id cannot be made (iOS: the controller refuses it).
        assertThrows<IllegalArgumentException> { Command.SwitchInput("") }
        assertTrue(tv.log.isEmpty())
        assertEquals("tvinput.cvbs", controller.state.value.currentInputId)
    }

    /**
     * Launching an app or pressing Home leaves no input on screen; tuning a channel shows Live TV, and
     * so does `activeApp()` when the TV reports it.
     */
    @Test
    fun otherCommandsMoveTheInputOnScreen() = runTest {
        val tv = fixtureTv()
        val controller = tv.connectedController()
        val steps = listOf(
            Command.SwitchInput("tvinput.hdmi2") to "tvinput.hdmi2",
            Command.LaunchApp("12", null) to null,
            Command.OpenChannel("7.1") to "tvinput.dtv",
            Command.Key(RemoteKey.Home, KeyAction.Tap) to null,
        )
        for ((command, input) in steps) {
            controller.perform(command)
            assertEquals(input, controller.state.value.currentInputId, "$command")
        }
        tv.respond("GET /query/active-app", FixtureTv.Answer.Fixture("active-app-live-tv"))
        assertEquals("tvinput.dtv", controller.activeApp().appId)
        assertEquals("tvinput.dtv", controller.state.value.currentInputId)
    }

    /**
     * A switch the TV refuses or never answers throws the error the remote shows (a toast, or the
     * panel for Limited and for a TV that is gone), leaves the connection as that failure requires,
     * and does not mark the input.
     */
    @Test
    fun failedSwitchesMapToErrors() = runTest {
        for (refusal in REFUSALS) {
            val tv = fixtureTv()
            tv.respond("POST /launch/tvinput.hdmi1", refusal.answer)
            val controller = tv.connectedController()
            assertThrowsError(refusal.error, refusal.name) { controller.perform(Command.SwitchInput("tvinput.hdmi1")) }
            val state = controller.state.value
            assertEquals(refusal.connection, state.connection, refusal.name)
            assertNull(state.foregroundAppId, refusal.name)
            assertNull(state.currentInputId, refusal.name)
            assertEquals(listOf("POST /launch/tvinput.hdmi1"), tv.log, refusal.name)
        }
    }

    /** A device and the app list it answers. */
    private class Setup(
        val name: String,
        val profile: FixtureTv.Profile,
        val apps: FixtureTv.Answer,
        val offersInputs: Boolean,
    )

    /** An answer to a switch, the error it gives and the connection it leaves. */
    private class Refusal(
        val name: String,
        val answer: FixtureTv.Answer,
        val error: TVError,
        val connection: ConnectionState,
    )

    private companion object {
        val INPUT_CAPABILITIES = setOf(Capability.InputList, Capability.InputSwitch)

        val SETUPS = listOf(
            Setup("TV", FixtureTv.Profile.Tv, FixtureTv.Answer.Fixture("apps-tv"), offersInputs = true),
            Setup("TV without inputs", FixtureTv.Profile.Tv, FixtureTv.Answer.Fixture("apps-stick"), offersInputs = false),
            Setup("TV without an app list", FixtureTv.Profile.Tv, FixtureTv.Answer.Text(503, ""), offersInputs = false),
            Setup("player", FixtureTv.Profile.Stick, FixtureTv.Answer.Fixture("apps-stick"), offersInputs = false),
            Setup("player listing inputs", FixtureTv.Profile.Stick, FixtureTv.Answer.Fixture("apps-tv"), offersInputs = false),
        )

        val REFUSALS = listOf(
            Refusal(
                "input not on this TV (404)",
                FixtureTv.Answer.Fixture("launch-not-installed"),
                TVError.Unsupported,
                ConnectionState.Connected,
            ),
            Refusal(
                "unexpected status",
                FixtureTv.Answer.Text(503, ""),
                TVError.ProtocolViolation("Unexpected ECP status"),
                ConnectionState.Connected,
            ),
            Refusal(
                "Limited",
                FixtureTv.Answer.Fixture("launch-limited-strict"),
                TVError.LimitedMode,
                ConnectionState.Failed(TVError.LimitedMode),
            ),
            Refusal(
                "Disabled",
                FixtureTv.Answer.Text(401, ""),
                TVError.LimitedMode,
                ConnectionState.Failed(TVError.LimitedMode),
            ),
            Refusal(
                "no answer",
                FixtureTv.Answer.Failure(TransportError.ConnectionFailed),
                TVError.Unreachable,
                ConnectionState.Disconnected,
            ),
            Refusal(
                "timeout",
                FixtureTv.Answer.Failure(TransportError.TimedOut),
                TVError.TimedOut,
                ConnectionState.Disconnected,
            ),
            Refusal(
                "connection refused",
                FixtureTv.Answer.Failure(TransportError.ConnectionRefused),
                TVError.ConnectionRefused,
                ConnectionState.Disconnected,
            ),
        )
    }
}
