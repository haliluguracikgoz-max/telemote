package app.telemote.features.remote.demo

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import app.telemote.core.CommandEngine
import app.telemote.core.RemoteKey
import app.telemote.designsystem.RecordingHaptics
import app.telemote.designsystem.TelemoteTheme
import app.telemote.features.remote.EngineCommandSink
import app.telemote.features.remote.RemoteViewModel
import app.telemote.features.remote.identifier
import app.telemote.protocols.demotv.DemoApp
import app.telemote.protocols.demotv.DemoScreen
import app.telemote.protocols.demotv.DemoTvController
import app.telemote.protocols.demotv.DemoTvNames
import app.telemote.protocols.demotv.DemoTvStation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Demo TV remote end to end: the remote's keys go through the command engine to the Demo TV, and
 * its screen shows (and tells TalkBack) what the TV does.
 */
@RunWith(RobolectricTestRunner::class)
class DemoRemoteScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val controller = DemoTvController(DemoTvController.makeDevice("Demo TV"), DemoTvNames(), scope)
    private val station = DemoTvStation(makeController = { _, _ -> controller })

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun show() {
        runBlocking { controller.connect(null) }
        val model = RemoteViewModel(
            device = controller.device,
            controller = controller.state.value,
            sink = EngineCommandSink(CommandEngine(controller, scope), controller),
        )
        compose.setContent {
            TelemoteTheme(haptics = RecordingHaptics()) {
                DemoRemoteScreen(model, station = station)
            }
        }
        compose.waitForIdle()
    }

    private val screen: SemanticsNodeInteraction get() = compose.onNodeWithTag("demo.screen")

    private fun press(key: RemoteKey) = press(key.identifier)

    private fun press(tag: String) {
        compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    private fun hasState(state: String): SemanticsMatcher = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state)

    @Test
    fun theScreenShowsWhatTheRemoteDoes() {
        show()
        screen.assertIsDisplayed()
        screen.assertContentDescriptionEquals("Home screen")
        screen.assert(hasState("Volume 18"))
        press(RemoteKey.VolumeUp)
        screen.assert(hasState("Volume 19"))
        press(RemoteKey.Mute)
        screen.assert(hasState("Muted"))
        assertEquals("key.mute", controller.screen.value.lastCommand)
    }

    @Test
    fun theArrowsAndOkOpenAnApp() {
        show()
        press(RemoteKey.Right)
        press(RemoteKey.Select)
        assertEquals(DemoScreen.App(DemoApp.Movies), controller.screen.value.screen)
        screen.assertContentDescriptionEquals("Movies")
        press(RemoteKey.Home)
        screen.assertContentDescriptionEquals("Home screen")
    }

    @Test
    fun theTvSitsAboveTheRemoteInPortrait() {
        show()
        val tv = screen.getUnclippedBoundsInRoot()
        val home = compose.onNodeWithTag(RemoteKey.Home.identifier).getUnclippedBoundsInRoot()
        assertTrue(tv.bottom <= home.top)
    }

    @Test
    fun powerTurnsTheScreenOff() {
        show()
        press("remote.power")
        screen.assertContentDescriptionEquals("Off")
        screen.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
    }

    @Test
    @Config(qualifiers = "ar")
    fun theScreenSpeaksArabic() {
        show()
        screen.assertContentDescriptionEquals("الشاشة الرئيسية")
        press(RemoteKey.Right)
        press(RemoteKey.Select)
        screen.assertContentDescriptionEquals("أفلام")
    }

    @Test
    @Config(qualifiers = "tr")
    fun theScreenSpeaksTurkish() {
        show()
        screen.assertContentDescriptionEquals("Ana ekran")
        screen.assert(hasState("Ses 18"))
    }
}
