package app.telemote.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class RemoteButtonTest {
    @get:Rule
    val compose = createComposeRule()

    private val haptics = RecordingHaptics()
    private val log = PressLog()
    private val key get() = compose.onNodeWithTag("remote.key.volumeUp")

    private fun setKey(pressDelay: Long = 0) {
        compose.setContent {
            TelemoteTheme(darkTheme = false, haptics = haptics) {
                CompositionLocalProvider(LocalRemotePressDelay provides pressDelay) {
                    Box(Modifier.size(240.dp)) {
                        RemoteButton(
                            icon = Icons.Rounded.Add,
                            action = log.action("Volume up", identifier = "remote.key.volumeUp"),
                            modifier = Modifier.size(64.dp),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun aTouchPressesAtOnceWithAHaptic() {
        setKey()
        key.performTouchInput { down(center) }
        assertEquals(listOf("Volume up:down"), log.events)
        assertEquals(listOf(HapticPattern.KeyPress), haptics.played)
    }

    @Test
    fun talkBackReadsWhatTheKeyDoes() {
        compose.setContent {
            TelemoteTheme(darkTheme = false, haptics = haptics) {
                RemoteButton(
                    icon = Icons.Rounded.Home,
                    action = RemoteControlAction(
                        label = "Source",
                        identifier = "remote.source",
                        clickLabel = "show your TV's sources",
                        onActivate = { log.events += "Source:activate" },
                    ),
                    modifier = Modifier.size(64.dp),
                )
            }
        }
        val source = compose.onNodeWithTag("remote.source")
        source.assert(
            SemanticsMatcher("click label") { node ->
                node.config.getOrNull(SemanticsActions.OnClick)?.label == "show your TV's sources"
            },
        )
        source.performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("Source:activate"), log.events)
    }

    @Test
    fun liftingTheFingerActivatesThenReleases() {
        setKey()
        key.performTouchInput {
            down(center)
            up()
        }
        assertEquals(log.tap("Volume up"), log.events)
        assertEquals(listOf(HapticPattern.KeyPress), haptics.played)
    }

    @Test
    fun slidingOffTheKeyCancelsWithoutActivating() {
        setKey()
        key.performTouchInput {
            down(center)
            moveTo(Offset(width * 3f, centerY))
            up()
        }
        assertEquals(listOf("Volume up:down", "Volume up:up"), log.events)
    }

    @Test
    fun talkBackActivatesWithoutAPressOrHaptic() {
        setKey()
        key.performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("Volume up:activate"), log.events)
        assertTrue(haptics.played.isEmpty())
    }

    @Test
    fun isAButtonNamedByItsLabel() {
        setKey()
        compose.onNodeWithContentDescription("Volume up").assert(isButton).assertHasClickAction()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun aHardwareEnterKeyPressesLikeAFinger() {
        setKey()
        key.requestFocus()
        key.performKeyInput { keyDown(Key.Enter) }
        assertEquals(listOf("Volume up:down"), log.events)
        key.performKeyInput { keyUp(Key.Enter) }
        assertEquals(log.tap("Volume up"), log.events)
    }

    @Test
    fun inScrollingContentAQuickTapStillPressesAndActivates() {
        setKey(pressDelay = SCROLLING_PRESS_DELAY_MILLIS)
        compose.mainClock.autoAdvance = false
        key.performTouchInput { down(center) }
        assertTrue(log.events.isEmpty())
        key.performTouchInput { up() }
        assertEquals(log.tap("Volume up"), log.events)
        assertEquals(listOf(HapticPattern.KeyPress), haptics.played)
    }

    @Test
    fun inScrollingContentAHeldKeyPressesAfterTheDelay() {
        setKey(pressDelay = SCROLLING_PRESS_DELAY_MILLIS)
        compose.mainClock.autoAdvance = false
        key.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(SCROLLING_PRESS_DELAY_MILLIS + 50)
        assertEquals(listOf("Volume up:down"), log.events)
        key.performTouchInput { up() }
        assertEquals(log.tap("Volume up"), log.events)
    }
}

@RunWith(RobolectricTestRunner::class)
class RemoteRockerAndRowTest {
    @get:Rule
    val compose = createComposeRule()

    private val log = PressLog()

    private fun setRocker() {
        compose.setContent {
            TelemoteTheme(haptics = RecordingHaptics()) {
                RemoteRocker(
                    caption = "VOL",
                    increase = log.action("Volume up", identifier = "up"),
                    decrease = log.action("Volume down", identifier = "down"),
                    increaseIcon = Icons.Rounded.Add,
                    decreaseIcon = Icons.Rounded.Remove,
                )
            }
        }
    }

    private fun setRow(keepsPhysicalDirection: Boolean) {
        compose.setContent {
            TelemoteTheme(haptics = RecordingHaptics()) {
                RemoteKeyRow(
                    items = listOf(
                        RemoteKeyItem("first", Icons.AutoMirrored.Rounded.ArrowBack, log.action("First", "first")),
                        RemoteKeyItem("second", Icons.Rounded.Home, log.action("Second", "second")),
                        RemoteKeyItem("third", Icons.AutoMirrored.Rounded.ArrowForward, log.action("Third", "third")),
                    ),
                    keepsPhysicalDirection = keepsPhysicalDirection,
                )
            }
        }
    }

    @Test
    fun rockerHalvesAreButtonsAndTheCaptionIsSilent() {
        setRocker()
        compose.onNodeWithContentDescription("Volume up").assert(isButton)
        compose.onNodeWithContentDescription("Volume down").assert(isButton)
        compose.onAllNodesWithText("VOL").assertCountEquals(0)
        assertTrue(
            compose.onNodeWithTag("up").getBoundsInRoot().top < compose.onNodeWithTag("down").getBoundsInRoot().top,
        )
    }

    @Test
    fun rockerHalvesPressSeparately() {
        setRocker()
        compose.onNodeWithTag("down").performTouchInput {
            down(center)
            up()
        }
        assertEquals(log.tap("Volume down"), log.events)
    }

    @Test
    fun keyRowsRunInReadingOrder() {
        setRow(keepsPhysicalDirection = false)
        assertTrue(left("first") < left("third"))
    }

    @Test
    @Config(qualifiers = "ar")
    fun keyRowsMirrorInArabic() {
        setRow(keepsPhysicalDirection = false)
        assertTrue(left("first") > left("third"))
    }

    @Test
    @Config(qualifiers = "ar")
    fun physicalRowsStayLeftToRightInArabic() {
        setRow(keepsPhysicalDirection = true)
        assertTrue(left("first") < left("third"))
    }

    private fun left(tag: String): Float = compose.onNodeWithTag(tag).getBoundsInRoot().left.value
}
