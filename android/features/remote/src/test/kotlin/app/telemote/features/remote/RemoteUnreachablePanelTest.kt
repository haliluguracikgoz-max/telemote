package app.telemote.features.remote

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.height
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.TVError
import app.telemote.designsystem.NoHaptics
import app.telemote.designsystem.TelemoteTheme
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import app.telemote.l10n.R as L10n

/**
 * The panel that says to restart a TV that is on this network but does not answer (#28) has the longest
 * text of all panels. In every language, on a phone held upright or on its side and with large text,
 * nothing of it is cut and both buttons can be reached.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RemoteUnreachablePanelTest(private val language: String, private val window: Window) {
    /** [remoteScrolls]: the whole remote scrolls, the header included. */
    enum class Window(val qualifiers: String, val fontScale: Float = 1f, val remoteScrolls: Boolean = false) {
        Phone("w411dp-h891dp-port-420dpi"),
        PhoneOnItsSide("w640dp-h360dp-land-xhdpi"),
        SmallPhoneWithLargeText("w360dp-h640dp-port-xhdpi", fontScale = 1.4f),
        SmallPhoneWithTheLargestText("w360dp-h640dp-port-xhdpi", fontScale = 2f, remoteScrolls = true),
    }

    /** Takes effect before [compose] opens the screen. */
    @get:Rule(order = 0)
    val configuration = object : ExternalResource() {
        override fun before() {
            RuntimeEnvironment.setQualifiers("$language-${window.qualifiers}")
            RuntimeEnvironment.setFontScale(window.fontScale)
        }
    }

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private val status get() = compose.onNodeWithTag("remote.status")
    private val message get() = compose.onNodeWithText(string(L10n.string.remote_panel_unreachable_body))
    private val tryAgain get() = compose.onNodeWithTag("remote.panel.action")
    private val help get() = compose.onNodeWithTag("remote.panel.help")

    @Test
    fun showsItsWholeTextAndBothButtons() {
        show()
        val direction = if (language == "ar") ResolvedTextDirection.Rtl else ResolvedTextDirection.Ltr
        for (text in listOf(compose.onNodeWithText(string(L10n.string.remote_panel_failed_title)), message)) {
            val layout = layout(text)
            assertFalse("cut: ${layout.layoutInput.text}", layout.didOverflowHeight)
            assertEquals(direction, layout.getParagraphDirection(0))
        }
        // Only what does not fit scrolls: buttons in a scroll container show a press a moment late.
        val scrolling = compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().size
        assertEquals("scroll containers", if (isWhole(help)) 0 else 1, scrolling)
        for (button in listOf(tryAgain, help)) {
            bringIntoView(button)
            val height = button.getUnclippedBoundsInRoot().height.value
            assertTrue("a button is $height dp tall", height >= TOUCH_TARGET - TOLERANCE)
        }
    }

    /** The panel goes by under the header, which stays in place unless the whole remote scrolls. */
    @Test
    fun neverCoversTheHeader() {
        show()
        val header = status.getUnclippedBoundsInRoot()
        assertTrue(message.getBoundsInRoot().top >= header.bottom)
        bringIntoView(help)
        if (window.remoteScrolls) return
        status.assertIsDisplayed()
        assertTrue(isClose(header, status.getUnclippedBoundsInRoot()))
        val visible = message.getBoundsInRoot()
        assertTrue("$visible is over $header", visible.height.value == 0f || visible.top >= header.bottom)
    }

    private fun show() {
        val model = RemoteViewModel(
            device = Fixtures.device,
            controller = ControllerState(
                connection = ConnectionState.Failed(TVError.Unreachable),
                supportedKeys = Fixtures.typicalKeys,
            ),
            sink = RecordingSink(),
        )
        compose.setContent {
            TelemoteTheme(haptics = NoHaptics) { RemoteScreen(model) }
        }
        compose.waitForIdle()
    }

    /** Scrolls to [node] if any of it is out of view. */
    private fun bringIntoView(node: SemanticsNodeInteraction) {
        if (!isWhole(node)) {
            node.performScrollTo()
            compose.waitForIdle()
        }
        assertTrue("only ${node.getBoundsInRoot()} of ${node.getUnclippedBoundsInRoot()} shows", isWhole(node))
    }

    /** All of [node] is in view: nothing around it cuts it. */
    private fun isWhole(node: SemanticsNodeInteraction): Boolean =
        isClose(node.getUnclippedBoundsInRoot(), node.getBoundsInRoot())

    private fun isClose(a: DpRect, b: DpRect): Boolean =
        listOf(a.left - b.left, a.top - b.top, a.right - b.right, a.bottom - b.bottom).all { abs(it.value) <= TOLERANCE }

    private fun layout(node: SemanticsNodeInteraction): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(results)) }
        return results.single()
    }

    private fun string(id: Int): String = RuntimeEnvironment.getApplication().getString(id)

    companion object {
        private const val TOUCH_TARGET = 48f
        private const val TOLERANCE = 0.5f

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, {1}")
        fun cases(): List<Array<Any>> = listOf("en", "fr", "es", "tr", "ar").flatMap { language ->
            Window.entries.map { arrayOf(language, it) }
        }
    }
}
