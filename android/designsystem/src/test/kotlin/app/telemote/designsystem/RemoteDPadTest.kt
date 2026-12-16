package app.telemote.designsystem

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.generated.Tokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class RemoteDPadTest {
    @get:Rule
    val compose = createComposeRule()

    private val haptics = RecordingHaptics()
    private val log = PressLog()
    private val geometry = DPadGeometry(Tokens.Size.dpadDiameter)
    private val pad get() = compose.onNodeWithTag("dpad")

    private fun setPad(withSelect: Boolean = true) {
        compose.setContent {
            TelemoteTheme(haptics = haptics) {
                RemoteDPad(
                    select = if (withSelect) log.action("OK", identifier = "remote.key.select") else null,
                    selectTitle = "OK",
                    direction = { log.action(it.name, identifier = "remote.key.${it.name.lowercase()}") },
                    modifier = Modifier.testTag("dpad"),
                )
            }
        }
    }

    private fun TouchInjectionScope.at(point: PadPoint): Offset =
        Offset((point.x * density).toFloat(), (point.y * density).toFloat())

    private fun tap(point: PadPoint) {
        pad.performTouchInput {
            down(at(point))
            up()
        }
    }

    @Test
    fun theMiddlePressesOK() {
        setPad()
        tap(PadPoint(geometry.outerRadius, geometry.outerRadius))
        assertEquals(log.tap("OK"), log.events)
        assertEquals(listOf(HapticPattern.KeyPress), haptics.played)
    }

    @Test
    fun eachSidePressesItsDirection() {
        setPad()
        for (direction in DPadDirection.entries) {
            tap(geometry.labelCenter(direction))
        }
        assertEquals(DPadDirection.entries.flatMap { log.tap(it.name) }, log.events)
    }

    @Test
    fun theGapNextToOKBelongsToTheNearestPart() {
        setPad()
        val up = DPadDirection.Up.angle
        val okEdge = geometry.centerDiameter / 2
        tap(polar(okEdge + 0.5, up))
        tap(polar(geometry.innerRadius - 0.5, up))
        assertEquals(log.tap("OK") + log.tap("Up"), log.events)
    }

    @Test
    fun cornersOutsideTheCircleDoNothing() {
        setPad()
        tap(PadPoint(2.0, 2.0))
        assertTrue(log.events.isEmpty())
        assertTrue(haptics.played.isEmpty())
    }

    @Test
    fun slidingToAnotherSegmentCancelsThePress() {
        setPad()
        pad.performTouchInput {
            down(at(geometry.labelCenter(DPadDirection.Up)))
            moveTo(at(geometry.labelCenter(DPadDirection.Down)))
            up()
        }
        assertEquals(listOf("Up:down", "Up:up"), log.events)
    }

    @Test
    fun aSmallSlideStillActivates() {
        setPad()
        val label = geometry.labelCenter(DPadDirection.Left)
        pad.performTouchInput {
            down(at(label))
            moveTo(at(PadPoint(label.x - 6, label.y + 4)))
            up()
        }
        assertEquals(log.tap("Left"), log.events)
    }

    @Test
    fun withoutOKTheMiddleDoesNothing() {
        setPad(withSelect = false)
        compose.onAllNodesWithTag("remote.key.select").assertCountEquals(0)
        tap(PadPoint(geometry.outerRadius, geometry.outerRadius))
        assertTrue(log.events.isEmpty())
    }

    @Test
    fun everyPartIsANamedButtonForTalkBack() {
        setPad()
        for (direction in DPadDirection.entries) {
            compose.onNodeWithContentDescription(direction.name).assert(isButton)
        }
        compose.onNodeWithContentDescription("OK").assert(isButton)
        compose.onNodeWithContentDescription("Up").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("Up:activate"), log.events)
    }

    @Test
    @Config(qualifiers = "ar")
    fun staysLeftToRightInArabic() {
        setPad()
        val left = compose.onNodeWithTag("remote.key.left").getBoundsInRoot().left
        val right = compose.onNodeWithTag("remote.key.right").getBoundsInRoot().left
        assertTrue(left < right)
        tap(geometry.labelCenter(DPadDirection.Left))
        assertEquals(log.tap("Left"), log.events)
    }

    private fun polar(radius: Double, angle: Double): PadPoint =
        PadPoint(geometry.outerRadius + radius * kotlin.math.cos(angle), geometry.outerRadius + radius * kotlin.math.sin(angle))
}

@RunWith(RobolectricTestRunner::class)
class RemoteNumberPadTest {
    @get:Rule
    val compose = createComposeRule()

    private val log = PressLog()

    private fun setPad() {
        compose.setContent {
            TelemoteTheme(haptics = RecordingHaptics()) {
                RemoteNumberPad(
                    digit = { log.action("digit$it", identifier = "digit$it", label = null) },
                    bottomStart = RemoteNumberPadAccessory(Icons.Rounded.History, log.action("Previous", "previous")),
                )
            }
        }
    }

    @Test
    fun everyDigitSendsItself() {
        setPad()
        for (digit in 0..9) {
            compose.onNodeWithTag("digit$digit").performTouchInput {
                down(center)
                up()
            }
        }
        assertEquals((0..9).flatMap { log.tap("digit$it") }, log.events)
    }

    @Test
    fun digitsAreInTelephoneOrderWithZeroAtTheBottom() {
        setPad()
        assertTrue(left("digit1") < left("digit3"))
        assertTrue(top("digit1") < top("digit7"))
        assertTrue(top("digit7") < top("digit0"))
        assertEquals(left("digit8"), left("digit0"), 0.5f)
        assertTrue(left("previous") < left("digit0"))
        compose.onNodeWithText("5").assert(isButton)
    }

    @Test
    @Config(qualifiers = "ar")
    fun arabicKeepsTheLayoutLeftToRight() {
        setPad()
        assertTrue(left("digit1") < left("digit3"))
        assertTrue(left("previous") < left("digit0"))
    }

    /**
     * Digits follow the user's numbering system, as the platform formats numbers: Android's ICU
     * writes Arabic-Indic digits for Egypt and Saudi Arabia, Western digits for plain Arabic.
     */
    @Test
    @Config(qualifiers = "ar-rEG")
    fun egyptianArabicUsesArabicIndicDigits() {
        setPad()
        compose.onNodeWithText("\u0665").assert(isButton)
        assertTrue(left("digit1") < left("digit3"))
    }

    @Test
    @Config(qualifiers = "tr")
    fun turkishUsesWesternDigits() {
        setPad()
        compose.onNodeWithText("5").assert(isButton)
        assertTrue(left("digit1") < left("digit3"))
    }

    private fun left(tag: String): Float = compose.onNodeWithTag(tag).getBoundsInRoot().left.value

    private fun top(tag: String): Float = compose.onNodeWithTag(tag).getBoundsInRoot().top.value
}
