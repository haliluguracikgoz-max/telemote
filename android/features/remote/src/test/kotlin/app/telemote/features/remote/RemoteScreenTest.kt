package app.telemote.features.remote

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Dp
import app.telemote.core.Capability
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.core.TVInput
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.RecordingHaptics
import app.telemote.designsystem.TelemoteTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import app.telemote.l10n.R as L10n

/** The remote screen as people and TalkBack meet it: what shows, what a press sends, what fails. */
@RunWith(RobolectricTestRunner::class)
class RemoteScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val sink = RecordingSink()
    private val haptics = RecordingHaptics()
    private val routes = RouteRecorder()

    private fun show(
        keys: Set<RemoteKey> = Fixtures.typicalKeys,
        connection: ConnectionState = ConnectionState.Connected,
        capabilities: Set<Capability> = emptySet(),
        commands: RemoteCommandSink = sink,
    ): RemoteViewModel {
        val model = RemoteViewModel(
            device = Fixtures.device,
            controller = ControllerState(connection = connection, capabilities = capabilities, supportedKeys = keys),
            sink = commands,
        )
        routes.attach(model)
        compose.setContent {
            TelemoteTheme(haptics = haptics) {
                RemoteScreen(model)
            }
        }
        return model
    }

    private fun key(key: RemoteKey): SemanticsNodeInteraction = compose.onNodeWithTag(key.identifier)

    /** Activates [node] as TalkBack's double tap does: the screen may scroll it out of view. */
    private fun activate(node: SemanticsNodeInteraction) {
        node.performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    /** Where [tag]'s node starts, also below the fold of a remote that scrolls. */
    private fun left(tag: String): Dp = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot().left

    @Test
    fun showsOnlyTheKeysTheTvSupports() {
        show(keys = setOf(RemoteKey.Up, RemoteKey.Down, RemoteKey.Left, RemoteKey.Right, RemoteKey.Select, RemoteKey.Back))
        key(RemoteKey.Up).assertExists()
        key(RemoteKey.Back).assertExists()
        for (missing in listOf(RemoteKey.Home, RemoteKey.VolumeUp, RemoteKey.ChannelUp, RemoteKey.Mute, RemoteKey.PlayPause)) {
            key(missing).assertDoesNotExist()
        }
        compose.onNodeWithTag("remote.power").assertDoesNotExist()
        compose.onNodeWithTag("remote.source").assertDoesNotExist()
        compose.onNodeWithTag("remote.numberPadToggle").assertDoesNotExist()
    }

    @Test
    fun aTypicalTvGetsEveryControl() {
        show()
        for (shown in listOf(RemoteKey.Up, RemoteKey.Home, RemoteKey.VolumeUp, RemoteKey.ChannelDown, RemoteKey.Mute, RemoteKey.PlayPause)) {
            key(shown).assertExists()
        }
        compose.onNodeWithTag("remote.power").assertExists()
        compose.onNodeWithTag("remote.numberPadToggle").assertExists()
        compose.onNodeWithTag("remote.status").assertIsDisplayed()
        compose.onNodeWithText(string(L10n.string.remote_status_connected)).assertExists()
    }

    @Test
    fun aPressSendsItsKey() {
        show()
        activate(key(RemoteKey.Home))
        activate(key(RemoteKey.VolumeUp))
        assertEquals(listOf(tap(RemoteKey.Home), tap(RemoteKey.VolumeUp)), sink.calls)
    }

    @Test
    fun theNumberPadTakesTheDPadsPlace() {
        show()
        key(RemoteKey.Digit5).assertDoesNotExist()
        activate(compose.onNodeWithTag("remote.numberPadToggle"))
        key(RemoteKey.Digit5).assertExists()
        key(RemoteKey.Up).assertDoesNotExist()
        activate(key(RemoteKey.Digit5))
        assertEquals(listOf(tap(RemoteKey.Digit5)), sink.calls)
    }

    @Test
    fun aFailedPressShowsAToastWithTheErrorHaptic() {
        sink.fail(tap(RemoteKey.Home), TVError.Unreachable)
        show()
        activate(key(RemoteKey.Home))
        compose.onNodeWithText(string(L10n.string.remote_issue_unreachable)).assertIsDisplayed()
        assertTrue(HapticPattern.Error in haptics.played)
        activate(compose.onNodeWithText(string(L10n.string.remote_action_troubleshoot)))
        assertEquals(1, routes.routes.size)
    }

    @Test
    fun aPanelReplacesTheControlsAndOffersTheNextStep() {
        show(connection = ConnectionState.Failed(TVError.Unreachable))
        compose.onNodeWithTag("remote.panel").assertIsDisplayed()
        compose.onNodeWithText(string(L10n.string.remote_panel_failed_title)).assertIsDisplayed()
        compose.onNodeWithText(string(L10n.string.remote_panel_unreachable_body)).assertIsDisplayed()
        key(RemoteKey.Up).assertDoesNotExist()
        activate(compose.onNodeWithTag("remote.panel.action"))
        assertEquals(listOf(RecordingSink.Call.Reconnect), sink.calls)
    }

    /** "Make sure it's on..." beside the panel that says to restart the TV would contradict it (#28). */
    @Test
    fun aFailedTryAgainPlaysTheErrorHapticButAddsNoToast() {
        sink.fail(RecordingSink.Call.Reconnect, TVError.Unreachable)
        show(connection = ConnectionState.Failed(TVError.Unreachable))
        activate(compose.onNodeWithTag("remote.panel.action"))
        assertTrue(HapticPattern.Error in haptics.played)
        compose.onNodeWithText(string(L10n.string.remote_issue_unreachable)).assertDoesNotExist()
        compose.onNodeWithText(string(L10n.string.remote_panel_unreachable_body)).assertIsDisplayed()
    }

    /** In place of the toast. TalkBack reads a live region that appears, and one that turns on. */
    @Test
    fun talkBackReadsThePanelAfterAFailedTryAgain() {
        val answer = CompletableDeferred<Unit>()
        val waiting = object : RemoteCommandSink by sink {
            override suspend fun reconnect() = answer.await()
        }
        show(connection = ConnectionState.Failed(TVError.Unreachable), commands = waiting)
        val message = compose.onNodeWithText(string(L10n.string.remote_panel_unreachable_body))
        val isAnnounced = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        message.assert(isAnnounced)
        activate(compose.onNodeWithTag("remote.panel.action"))
        message.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        answer.completeExceptionally(TVError.Unreachable)
        compose.waitForIdle()
        message.assert(isAnnounced)
    }

    @Test
    fun theSourceKeyListsTheInputsAndSwitches() {
        sink.tvInputs = listOf(TVInput("hdmi1", "HDMI 1"), TVInput("hdmi2", "HDMI 2"))
        show(capabilities = setOf(Capability.InputList, Capability.InputSwitch))
        val source = compose.onNodeWithTag("remote.source")
        source.assert(hasClickLabel(string(L10n.string.remote_android_source_list_action)))
        activate(source)
        compose.onNodeWithText(string(L10n.string.remote_source_title)).assertExists()
        activate(compose.onNodeWithTag("remote.source.input.hdmi2"))
        assertEquals(listOf(RecordingSink.Call.Inputs, RecordingSink.Call.SwitchInput("hdmi2")), sink.calls)
        compose.onNodeWithTag("remote.source.list").assertDoesNotExist()
    }

    @Test
    fun aTvWithoutAnInputListGetsItsSourceKey() {
        show(keys = Fixtures.typicalKeys + RemoteKey.Input)
        val source = compose.onNodeWithTag("remote.source")
        source.assert(hasClickLabel(string(L10n.string.remote_android_source_key_action)))
        activate(source)
        assertEquals(listOf(tap(RemoteKey.Input)), sink.calls)
        compose.onNodeWithTag("remote.source.list").assertDoesNotExist()
    }

    @Test
    fun talkBackNamesEveryKey() {
        show()
        key(RemoteKey.Up).assertContentDescriptionEquals(string(L10n.string.remote_key_up))
        key(RemoteKey.Home).assertContentDescriptionEquals(string(L10n.string.remote_key_home))
        compose.onNodeWithTag("remote.power").assertContentDescriptionEquals(string(L10n.string.remote_key_power))
    }

    @Test
    fun theHeaderAndNavigationKeysFollowTheReadingDirection() {
        show(keys = Fixtures.typicalKeys + RemoteKey.Input)
        assertTrue(left("remote.status") < left("remote.power"))
        assertTrue(left(RemoteKey.Back.identifier) < left(RemoteKey.Menu.identifier))
    }

    @Test
    @Config(qualifiers = "ar")
    fun theHeaderAndNavigationKeysMirrorInArabic() {
        show(keys = Fixtures.typicalKeys + RemoteKey.Input)
        assertTrue(left("remote.status") > left("remote.power"))
        assertTrue(left(RemoteKey.Back.identifier) > left(RemoteKey.Menu.identifier))
        compose.onNodeWithText("متصل").assertExists()
    }

    @Test
    @Config(qualifiers = "ar")
    fun physicalControlsStayLeftToRightInArabic() {
        show()
        assertTrue(left(RemoteKey.Left.identifier) < left(RemoteKey.Right.identifier))
        assertTrue(left(RemoteKey.Rewind.identifier) < left(RemoteKey.FastForward.identifier))
        activate(compose.onNodeWithTag("remote.numberPadToggle"))
        assertTrue(left(RemoteKey.Digit1.identifier) < left(RemoteKey.Digit3.identifier))
    }

    @Test
    @Config(qualifiers = "tr")
    fun speaksTurkish() {
        show(capabilities = setOf(Capability.InputList, Capability.InputSwitch))
        compose.onNodeWithText("Bağlı").assertExists()
        compose.onNodeWithText("Kaynak").assertExists()
        key(RemoteKey.Up).assertContentDescriptionEquals("Yukarı")
        compose.onNodeWithTag("remote.source").assert(hasClickLabel("TV’nizin kaynaklarını göstermek"))
    }

    private fun hasClickLabel(label: String): SemanticsMatcher = SemanticsMatcher("click label \"$label\"") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == label
    }

    private fun string(id: Int, vararg args: Any): String = RuntimeEnvironment.getApplication().getString(id, *args)
}
