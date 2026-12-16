// Ported from ios/Packages/Protocols/Tests/LGWebOSTests/LGInputTests.swift.
package app.telemote.protocols.lg

import app.telemote.core.Capability
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.protocols.support.JsonValue
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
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
import org.junit.jupiter.params.provider.NullSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * The Source button (#27): the TV's own input picker, the input list and switching inputs
 * (docs/protocols/lg.md sections 7.3 and 9.3).
 */
internal class LgInputTest {
    /** A switch the TV refuses, and what the remote gets: a `TVError` it shows as a toast. */
    data class Refusal(val file: String, val name: String, val error: TVError) {
        override fun toString(): String = name
    }

    /** `deviceOSReleaseVersion` values of the TVs where `INPUT_HUB` was seen working (2025, webOS 26). */
    @ParameterizedTest
    @ValueSource(strings = ["10.3.2", "11.2.0"])
    fun theInputKeyOpensTheTVsInputPicker(release: String) = runTest {
        val (tv, controller) = connected(release)
        assertTrue(RemoteKey.Input in controller.state.value.supportedKeys)
        controller.perform(Command.Key(RemoteKey.Input))
        assertEquals(LgFixtures.texts("pointer.json", "session.input-hub", "client", "pointer"), tv.core.pointerTexts)
    }

    /**
     * Without the key, the Source button still has the TV's input list and switches inputs. The
     * values are what real TVs reported on releases where no source shows `INPUT_HUB` (webOS 3.5 to
     * 22); null is a hello without `deviceOSReleaseVersion`.
     */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = ["3.5.0", "4.4.3", "4.10.2", "5.6.2", "6.5.3", "7.0.0"])
    fun olderFirmwareKeepsTheInputList(release: String?) = runTest {
        val (tv, controller) = connected(release)
        val state = controller.state.value
        assertFalse(RemoteKey.Input in state.supportedKeys)
        assertTrue(RemoteKey.Home in state.supportedKeys)
        assertTrue(state.capabilities.containsAll(listOf(Capability.InputList, Capability.InputSwitch)))
        assertEquals(TVError.Unsupported, assertThrows<TVError> { controller.perform(Command.Key(RemoteKey.Input)) })
        assertTrue(tv.core.pointerTexts.isEmpty())
        assertEquals(listOf("HDMI_1", "HDMI_2", "HDMI_3", "HDMI_4"), controller.inputs().map { it.id })
        controller.perform(Command.SwitchInput("HDMI_2"))
        assertEquals(listOf(obj("inputId" to "HDMI_2")), tv.core.requests(LgUri.SWITCH_INPUT).mapNotNull { it["payload"] })
    }

    /**
     * Names are the TV's labels: what the user sees and may change on the TV, in any script. An
     * input without a label is named by its id. The TV's order is kept.
     */
    @Test
    fun inputsAreNamedByTheTVsLabels() = runTest {
        val options = FakeLgTv.Options.webOs26()
        val renamed = LgFixtures.reply("ssap-tv.json", "getExternalInputList.renamed")
        options.replies = options.replies + (LgUri.GET_EXTERNAL_INPUT_LIST to renamed)
        val (_, controller) = FakeLgTv.connected(this, options)
        val inputs = controller.inputs()
        assertEquals(listOf("HDMI_1", "HDMI_2", "HDMI_3", "HDMI_4"), inputs.map { it.id })
        assertEquals(listOf("PlayStation 5", "Oturma odası – Apple TV", "جهاز الألعاب", "HDMI_4"), inputs.map { it.name })
    }

    /** Every refusal reaches the remote as a `TVError` it shows as a toast, and the link stays. */
    @ParameterizedTest
    @MethodSource("refusals")
    fun aRefusedSwitchIsReported(refusal: Refusal) = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        val reply = LgFixtures.reply(refusal.file, refusal.name)
        tv.core.update { it.replies = it.replies + (LgUri.SWITCH_INPUT to reply) }
        assertEquals(refusal.error, assertThrows<TVError> { controller.perform(Command.SwitchInput("HDMI_2")) })
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        controller.perform(Command.SetMute(false))
        assertEquals(1, tv.core.requests(LgUri.SWITCH_INPUT).size)
    }

    /**
     * A link that ends while the switch waits for its answer gives `Unreachable` (no answer in time
     * gives `TimedOut`: `LgCommandTest.mapsFailedRequests`).
     */
    @Test
    fun aSwitchCutOffByADropIsUnreachable() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        tv.core.update { it.silentUris = setOf(LgUri.SWITCH_INPUT) }
        val switching = async { runCatching { controller.perform(Command.SwitchInput("HDMI_3")) } }
        waitUntil { tv.core.requests(LgUri.SWITCH_INPUT).isNotEmpty() }
        assertEquals(1, tv.core.requests(LgUri.SWITCH_INPUT).size)
        tv.core.drop()
        assertEquals(TVError.Unreachable, switching.await().exceptionOrNull())
    }

    /**
     * The input on screen is the input whose `appId` is the foreground app. Any other app, an app id
     * no input has, or the home screen (no app id) gives null (lg.md section 7.3).
     */
    @Test
    fun theInputOnScreenIsCurrent() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        assertNull(controller.state.value.currentInputId)
        val frames = LgFixtures.frames("subscriptions.json", "foreground-app.after-switchInput", "tv")
        val onHdmi2 = frames.last()["payload"] ?: fail("a payload")
        tv.core.push(LgUri.GET_FOREGROUND_APP_INFO, onHdmi2)
        controller.perform(Command.SetMute(false))
        assertEquals("HDMI_2", controller.state.value.currentInputId)
        assertTrue("HDMI_2" in controller.inputs().map { it.id })
        for (appId in listOf("netflix", "com.webos.app.hdmi9", "")) {
            tv.core.push(LgUri.GET_FOREGROUND_APP_INFO, onHdmi2.setting("appId", json(appId)))
            controller.perform(Command.SetMute(false))
            val state = controller.state.value
            assertEquals(appId.ifEmpty { null }, state.foregroundAppId)
            assertNull(state.currentInputId, appId)
        }
    }

    /**
     * Only an input's own app id makes it current: one without an app id, or with one that is not a
     * usable identifier, never is.
     */
    @Test
    fun theCurrentInputComesFromTheList() {
        val devices = LgInputs.devices(LgFixtures.replyPayload("ssap-tv.json", "getExternalInputList")) ?: fail("inputs")
        assertEquals((1..4).map { "com.webos.app.hdmi$it" }, devices.map { it.appId })
        assertEquals("HDMI_3", LgInputs.current(devices, "com.webos.app.hdmi3"))
        assertNull(LgInputs.current(devices, "com.webos.app.hdmi9"))
        assertNull(LgInputs.current(devices, null))
        assertNull(LgInputs.current(null, "com.webos.app.hdmi1"))
        val bare = JsonValue.Arr(
            listOf(
                JsonValue.Obj(mapOf("id" to JsonValue.Str("HDMI_1"), "label" to JsonValue.Str("PC"))),
                JsonValue.Obj(mapOf("id" to JsonValue.Str("HDMI_2"), "appId" to JsonValue.Str("bad\u0007app"))),
            ),
        )
        val unusable = LgInputs.devices(mapOf("devices" to bare)) ?: fail("inputs")
        assertEquals(listOf("HDMI_1", "HDMI_2"), unusable.map { it.input.id })
        assertTrue(unusable.all { it.appId == null })
        assertNull(LgInputs.current(unusable, "bad\u0007app"))
    }

    /** A TV paired before whose `hello` reports [release] (null: no `deviceOSReleaseVersion`). */
    private suspend fun TestScope.connected(release: String?): Pair<FakeLgTv, LgController> {
        val options = FakeLgTv.Options.webOs26()
        options.hello = if (release == null) {
            options.hello.removing("deviceOSReleaseVersion")
        } else {
            options.hello.setting("deviceOSReleaseVersion", json(release))
        }
        return FakeLgTv.connected(this, options)
    }

    companion object {
        private val FAILED = TVError.ProtocolViolation("SSAP request failed")

        @JvmStatic
        fun refusals(): List<Refusal> = listOf(
            Refusal("errors.json", "401.insufficient-permissions", TVError.Unsupported),
            Refusal("errors.json", "404.no-such-service", TVError.Unsupported),
            Refusal("ssap-tv.json", "switchInput.unknown-input", FAILED),
            Refusal("errors.json", "response.returnValue-false", FAILED),
        )
    }
}
