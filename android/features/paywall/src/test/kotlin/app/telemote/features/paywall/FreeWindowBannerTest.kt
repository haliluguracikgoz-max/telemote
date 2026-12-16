package app.telemote.features.paywall

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.RecordingHaptics
import app.telemote.designsystem.TelemoteSizes
import app.telemote.designsystem.TelemoteTheme
import app.telemote.l10n.R
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class FreeWindowBannerTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val haptics = RecordingHaptics()
    private var subscribes = 0
    private var remaining: Duration? by mutableStateOf(null)

    private fun show(initial: Duration?, fontScale: Float = 1f) {
        remaining = initial
        compose.setContent {
            TelemoteTheme(haptics = haptics) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                    FreeWindowBanner(remaining = remaining, onSubscribe = { subscribes += 1 })
                }
            }
        }
    }

    private fun hoursLeft(hours: Int) =
        context.resources.getQuantityString(R.plurals.paywall_banner_hours_left, hours, hours)

    private fun minutesLeft(minutes: Int) =
        context.resources.getQuantityString(R.plurals.paywall_banner_minutes_left, minutes, minutes)

    @Test
    fun theBannerShowsTheHoursLeftAndOpensThePaywall() {
        show(5.hours + 2.minutes)
        compose.onNodeWithTag(FreeWindowBannerTags.TIME_LEFT).assertTextEquals(hoursLeft(5))
        compose.onNodeWithTag(FreeWindowBannerTags.SUBSCRIBE)
            .assertTextEquals(context.getString(R.string.paywall_action_subscribe))
            .assertHeightIsAtLeast(TelemoteSizes.minTouchTarget)
            .assertWidthIsAtLeast(TelemoteSizes.minTouchTarget)
            .performClick()
        assertEquals(1, subscribes)
        assertEquals(listOf(HapticPattern.KeyPress), haptics.played)
    }

    @Test
    fun theLastHourCountsMinutesAndTheBannerFollowsTheTimeLeft() {
        show(90.seconds)
        compose.onNodeWithTag(FreeWindowBannerTags.TIME_LEFT).assertTextEquals(minutesLeft(2))
        remaining = 1.hours
        compose.onNodeWithTag(FreeWindowBannerTags.TIME_LEFT).assertTextEquals(hoursLeft(1))
        remaining = 24.hours
        compose.onNodeWithTag(FreeWindowBannerTags.TIME_LEFT).assertTextEquals(hoursLeft(24))
    }

    @Test
    fun withoutTimeLeftNothingShows() {
        show(null)
        compose.onNodeWithTag(FreeWindowBannerTags.BANNER).assertDoesNotExist()
        remaining = Duration.ZERO
        compose.onNodeWithTag(FreeWindowBannerTags.BANNER).assertDoesNotExist()
        remaining = (-5).minutes
        compose.onNodeWithTag(FreeWindowBannerTags.BANNER).assertDoesNotExist()
        remaining = 30.seconds
        compose.onNodeWithTag(FreeWindowBannerTags.BANNER).assertExists()
    }

    @Test
    fun atTheDefaultSizesSubscribeSharesTheLine() {
        show(5.hours)
        val text = compose.onNodeWithTag(FreeWindowBannerTags.TIME_LEFT).getUnclippedBoundsInRoot()
        val subscribe = compose.onNodeWithTag(FreeWindowBannerTags.SUBSCRIBE).getUnclippedBoundsInRoot()
        assertTrue("Subscribe sits after the text", subscribe.left >= text.right)
        assertTrue("on the same line", subscribe.top < text.bottom)
    }

    @Test
    fun atTheLargestSizesSubscribeMovesUnderTheText() {
        show(5.hours, fontScale = 2f)
        val text = compose.onNodeWithTag(FreeWindowBannerTags.TIME_LEFT).getUnclippedBoundsInRoot()
        val subscribe = compose.onNodeWithTag(FreeWindowBannerTags.SUBSCRIBE).getUnclippedBoundsInRoot()
        assertTrue("Subscribe moves under the text", subscribe.top >= text.bottom)
    }

    @Test
    @Config(qualifiers = "ar")
    fun arabicUsesItsPluralFormsAndMirrors() {
        show(3.hours)
        compose.onNodeWithTag(FreeWindowBannerTags.TIME_LEFT).assertTextEquals(hoursLeft(3))
        assertTrue(hoursLeft(3) != hoursLeft(11))
        val text = compose.onNodeWithTag(FreeWindowBannerTags.TIME_LEFT).getUnclippedBoundsInRoot()
        val subscribe = compose.onNodeWithTag(FreeWindowBannerTags.SUBSCRIBE).getUnclippedBoundsInRoot()
        assertTrue("Subscribe sits on the left in Arabic", subscribe.right <= text.left)
    }

    @Test
    @Config(qualifiers = "tr")
    fun turkishCountsTheHours() {
        show(2.hours)
        compose.onNodeWithTag(FreeWindowBannerTags.TIME_LEFT).assertTextEquals(hoursLeft(2))
        assertTrue(hoursLeft(2).contains("2"))
    }
}
