package app.telemote.features.remote

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.RemoteKey
import app.telemote.designsystem.NoHaptics
import app.telemote.designsystem.TelemoteTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The number pad in the D-pad's place on phones: all four rows keep full-size keys, nothing clips them,
 * and the rest of the remote stays where it was. The Play screenshot phone (432 x 768 dp) with the Demo
 * TV above the remote and a small phone (360 x 640 dp) are the tight cases: there the pad's rows are
 * taller than the D-pad.
 */
@RunWith(RobolectricTestRunner::class)
class RemoteNumberPadScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    @Config(qualifiers = SCREENSHOT_PHONE)
    fun theScreenshotPhoneShowsFullKeysBesideTheDemoTv() = checkNumberPad(withCompanion = true)

    @Test
    @Config(qualifiers = "ar-$SCREENSHOT_PHONE")
    fun theScreenshotPhoneShowsFullKeysInArabic() = checkNumberPad(withCompanion = true)

    @Test
    @Config(qualifiers = SMALL_PHONE)
    fun aSmallPhoneShowsFullKeys() = checkNumberPad(withCompanion = false)

    @Test
    @Config(qualifiers = "ar-$SMALL_PHONE")
    fun aSmallPhoneShowsFullKeysInArabic() = checkNumberPad(withCompanion = false)

    @Test
    @Config(qualifiers = SMALL_PHONE, fontScale = 2.0f)
    fun aSmallPhoneWithLargeTextShowsFullKeys() = checkNumberPad(withCompanion = false)

    @Test
    @Config(qualifiers = SCREENSHOT_PHONE, fontScale = 2.0f)
    fun theScreenshotPhoneWithLargeTextShowsFullKeys() = checkNumberPad(withCompanion = true)

    private fun checkNumberPad(withCompanion: Boolean) {
        show(withCompanion)
        val scrolls = compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty()
        val before = OTHER_KEYS.associateWith { unclipped(it) }

        compose.onNodeWithTag("remote.numberPadToggle").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()

        val one = visible(RemoteKey.Digit1.identifier, scrolls)
        assertTrue("$one is smaller than the touch target", one.width.value >= 48f - TOLERANCE)
        assertEquals("the 1 key is round", one.width.value, one.height.value, TOLERANCE)
        val bottomRow = listOf(RemoteKey.PreviousChannel, RemoteKey.Digit0, RemoteKey.Select).map { visible(it.identifier, scrolls) }
        for (key in bottomRow) {
            assertEquals("bottom row width $key vs $one", one.width.value, key.width.value, TOLERANCE)
            assertEquals("bottom row height $key vs $one", one.height.value, key.height.value, TOLERANCE)
        }
        // The pad keeps its physical layout in every language: previous channel, 0, OK from left to right.
        assertTrue(bottomRow[0].left < bottomRow[1].left && bottomRow[1].left < bottomRow[2].left)
        assertTrue(one.left < unclipped(RemoteKey.Digit3.identifier).left)

        if (!scrolls) {
            // Where the remote fits the screen, opening the pad moves no other key, and its rows stay
            // clear of the keys above and below it, at least as far from them as from each other.
            for ((tag, bounds) in before) assertSame(tag, bounds, unclipped(tag))
            val rowGap = unclipped(RemoteKey.Digit4.identifier).top - one.bottom
            assertTrue("gap above the pad", one.top - unclipped("remote.power").bottom >= rowGap - TOLERANCE_DP)
            assertTrue("gap below the pad", unclipped(RemoteKey.Back.identifier).top - bottomRow[1].bottom >= rowGap - TOLERANCE_DP)
        }
    }

    private fun show(withCompanion: Boolean) {
        val model = RemoteViewModel(
            device = Fixtures.device,
            controller = ControllerState(connection = ConnectionState.Connected, supportedKeys = Fixtures.typicalKeys),
            sink = RecordingSink(),
        )
        compose.setContent {
            TelemoteTheme(haptics = NoHaptics) {
                // The Demo TV's place: the layout depends only on there being a companion.
                if (withCompanion) RemoteScreen(model) { Box(Modifier.fillMaxSize()) } else RemoteScreen(model)
            }
        }
        compose.waitForIdle()
    }

    /** [tag]'s whole node, scrolled into view where the remote scrolls; it must not be clipped. */
    private fun visible(tag: String, scrolls: Boolean): DpRect {
        val node = compose.onNodeWithTag(tag)
        if (scrolls) {
            node.performScrollTo()
            compose.waitForIdle()
        }
        val whole = node.getUnclippedBoundsInRoot()
        assertSame("$tag is clipped", whole, node.getBoundsInRoot())
        return whole
    }

    private fun unclipped(tag: String): DpRect = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()

    private fun assertSame(message: String, expected: DpRect, actual: DpRect) {
        assertEquals("$message (left)", expected.left.value, actual.left.value, TOLERANCE)
        assertEquals("$message (top)", expected.top.value, actual.top.value, TOLERANCE)
        assertEquals("$message (right)", expected.right.value, actual.right.value, TOLERANCE)
        assertEquals("$message (bottom)", expected.bottom.value, actual.bottom.value, TOLERANCE)
    }

    private companion object {
        /** Google Play's phone screenshot size: 1080 x 1920 px. */
        const val SCREENSHOT_PHONE = "w432dp-h768dp-port-400dpi"
        const val SMALL_PHONE = "w360dp-h640dp-port-xhdpi"

        /** Keys outside the pad that must stay put when it opens. */
        val OTHER_KEYS = listOf(
            "remote.power",
            "remote.numberPadToggle",
            RemoteKey.Back.identifier,
            RemoteKey.Menu.identifier,
            RemoteKey.VolumeUp.identifier,
            RemoteKey.ChannelDown.identifier,
            RemoteKey.PlayPause.identifier,
            RemoteKey.SkipForward.identifier,
        )

        const val TOLERANCE = 0.5f

        /** Gaps come from two rounded edges: up to a pixel each. */
        val TOLERANCE_DP: Dp = Dp(1f)
    }
}
