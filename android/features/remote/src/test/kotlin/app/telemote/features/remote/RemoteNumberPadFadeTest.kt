package app.telemote.features.remote

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.DpRect
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.designsystem.NoHaptics
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.generated.Tokens
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Where the number pad's rows are taller than the D-pad, the pad reaches beyond the controls' bounds
 * (RemoteNumberPadScreenTest). While the controls fade to a TV panel and back, every pad key is still
 * drawn whole: the fade must not cut what reaches beyond the controls.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RemoteNumberPadFadeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    @Config(qualifiers = SMALL_PHONE)
    fun aSmallPhoneDrawsTheWholePadWhileItFades() = checkFades(withCompanion = false)

    @Test
    @Config(qualifiers = "ar-$SMALL_PHONE")
    fun aSmallPhoneDrawsTheWholePadWhileItFadesInArabic() = checkFades(withCompanion = false)

    @Test
    @Config(qualifiers = SCREENSHOT_PHONE)
    fun theScreenshotPhoneDrawsTheWholePadWhileItFades() = checkFades(withCompanion = true)

    @Test
    @Config(qualifiers = "ar-$SCREENSHOT_PHONE")
    fun theScreenshotPhoneDrawsTheWholePadWhileItFadesInArabic() = checkFades(withCompanion = true)

    private fun checkFades(withCompanion: Boolean) {
        val model = RemoteViewModel(device = Fixtures.device, controller = CONNECTED, sink = RecordingSink())
        compose.setContent {
            TelemoteTheme(darkTheme = true, haptics = NoHaptics) {
                // The Demo TV's place: the layout depends only on there being a companion.
                if (withCompanion) RemoteScreen(model) { Box(Modifier.fillMaxSize()) } else RemoteScreen(model)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("remote.numberPadToggle").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        val keys = PAD_KEYS.associateWith { compose.onNodeWithTag(it).getUnclippedBoundsInRoot() }
        assertPadDrawn("at rest", keys)

        compose.mainClock.autoAdvance = false
        model.apply(UNREACHABLE)
        advanceToTheFadesMidpoint()
        assertPadDrawn("halfway to the panel", keys)

        compose.mainClock.advanceTimeBy(2L * FADE_MILLIS)
        model.apply(CONNECTED)
        advanceToTheFadesMidpoint()
        assertPadDrawn("halfway back from the panel", keys)
    }

    /** One frame takes the new state into composition, the next starts the fade; then half of it. */
    private fun advanceToTheFadesMidpoint() {
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(FADE_MILLIS / 2L)
    }

    /**
     * Each pad key's middle column of pixels, from just below its top edge to just above its bottom
     * edge, differs from the screen's background: the key is drawn there, however faded. Where the
     * panel that fades in or out lies over a key, its texts and buttons can hide the faded key, so those
     * pixels are left out; what reaches beyond the controls is never under the panel.
     */
    private fun assertPadDrawn(moment: String, keys: Map<String, DpRect>) {
        val panels = compose.onAllNodesWithTag("remote.panel")
        val panelBounds = List(panels.fetchSemanticsNodes().size) { panels[it].getUnclippedBoundsInRoot() }
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        val scale = compose.density.density
        fun px(dp: Float): Int = (dp * scale).roundToInt()
        fun underPanel(xDp: Float, yDp: Float) =
            panelBounds.any { xDp in it.left.value..it.right.value && yDp in it.top.value..it.bottom.value }
        val firstRow = keys.values.minOf { it.top.value }
        val background = pixels[px(EDGE_DP), px(firstRow + EDGE_DP)]
        var checked = 0
        for ((tag, key) in keys) {
            val xDp = (key.left.value + key.right.value) / 2
            for (y in px(key.top.value + EDGE_DP)..px(key.bottom.value - EDGE_DP)) {
                if (underPanel(xDp, y / scale)) continue
                checked += 1
                val pixel = pixels[px(xDp), y]
                if (difference(pixel, background) < MIN_DIFFERENCE) {
                    fail("$moment: $tag is not drawn at $y px, from ${px(key.top.value)} to ${px(key.bottom.value)} px ($pixel)")
                }
            }
        }
        assertTrue("$moment: no pixel was checked", checked > 0)
    }

    private fun difference(a: Color, b: Color): Float =
        maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))

    private companion object {
        /** Google Play's phone screenshot size: 1080 x 1920 px. */
        const val SCREENSHOT_PHONE = "w432dp-h768dp-port-night-400dpi"
        const val SMALL_PHONE = "w360dp-h640dp-port-night-xhdpi"

        val CONNECTED = ControllerState(connection = ConnectionState.Connected, supportedKeys = Fixtures.typicalKeys)
        val UNREACHABLE = ControllerState(
            connection = ConnectionState.Failed(TVError.Unreachable),
            supportedKeys = Fixtures.typicalKeys,
        )

        val PAD_KEYS = (0..9).mapNotNull { RemoteKey.digit(it)?.identifier } +
            listOf(RemoteKey.PreviousChannel.identifier, RemoteKey.Select.identifier)

        /** The crossfade between the controls and a panel. */
        val FADE_MILLIS = motionMillis(Tokens.Motion.normal)

        /** Keeps clear of a key's outline and of the screen's edge. */
        const val EDGE_DP = 2f

        /** Three steps of an 8-bit channel: a key faded to a fifth still differs by more. */
        const val MIN_DIFFERENCE = 3f / 255f
    }
}
