package app.telemote.features.onboarding

import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.width
import app.telemote.core.TVProtocol
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.RecordingHaptics
import app.telemote.designsystem.TelemoteTheme
import app.telemote.l10n.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The value screen, the consent step and the local network explainer, in English. */
@RunWith(RobolectricTestRunner::class)
class OnboardingScreensTest {
    @get:Rule
    val compose = createComposeRule()

    private val haptics = RecordingHaptics()
    private val context: Context get() = RuntimeEnvironment.getApplication()

    private fun string(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            TelemoteTheme(darkTheme = false, haptics = haptics) { content() }
        }
        compose.waitForIdle()
    }

    @Test
    fun theValueScreenNamesTheSupportedBrandsAsAListAndContinues() {
        var continued = 0
        show {
            WelcomeScreen(
                content = WelcomeContent.of(Samples.phaseOneProtocols, isDemoAvailable = true),
                onContinue = { continued++ },
            )
        }

        compose.onNodeWithTag("onboarding.welcome.title").assertTextEquals(string(R.string.onboarding_welcome_title))
        compose.onNodeWithText(
            string(R.string.onboarding_welcome_highlight_brands_body, "Samsung, LG, Roku, Android TV, and Google TV"),
        ).assertExists()
        compose.onNodeWithText(string(R.string.onboarding_welcome_highlight_demo_title)).assertExists()
        compose.onNodeWithTag("onboarding.welcome.disclaimer").assertExists()

        compose.onNodeWithTag("onboarding.welcome.continue").performClick()
        assertEquals(1, continued)
        assertEquals(listOf(HapticPattern.FirmPress), haptics.played)
    }

    @Test
    fun withoutBrandsOrDemoTheValueScreenPromisesNeither() {
        show {
            WelcomeContent.of(supportedProtocols = setOf(TVProtocol.Demo), isDemoAvailable = false).let {
                WelcomeScreen(content = it, onContinue = {})
            }
        }

        compose.onNodeWithText(string(R.string.onboarding_welcome_highlight_brands_title)).assertDoesNotExist()
        compose.onNodeWithText(string(R.string.onboarding_welcome_highlight_demo_title)).assertDoesNotExist()
        compose.onNodeWithTag("onboarding.welcome.disclaimer").assertDoesNotExist()
        compose.onNodeWithText(string(R.string.onboarding_welcome_highlight_discovery_title)).assertExists()
        compose.onNodeWithText(string(R.string.onboarding_welcome_highlight_privacy_title)).assertExists()
    }

    @Test
    fun theConsentAnswersHaveEqualWeight() {
        val answers = mutableListOf<Boolean>()
        show { AnalyticsConsentScreen(onAnswer = { answers += it }) }

        compose.onNodeWithTag("onboarding.analytics.title")
            .assertTextEquals(string(R.string.onboarding_android_analytics_title))
        compose.onNodeWithText(string(R.string.onboarding_analytics_point_anonymous)).assertExists()
        val allow = compose.onNodeWithTag("onboarding.analytics.allow").getBoundsInRoot()
        val decline = compose.onNodeWithTag("onboarding.analytics.decline").getBoundsInRoot()
        assertEquals(allow.width, decline.width)
        assertEquals(allow.height, decline.height)

        compose.onNodeWithTag("onboarding.analytics.decline").performClick()
        compose.onNodeWithTag("onboarding.analytics.allow").performClick()
        assertEquals(listOf(false, true), answers)
        assertEquals(listOf(HapticPattern.Selection, HapticPattern.Selection), haptics.played)
    }

    /** Android sends usage events only (ADR 0005): the step promises no diagnostics, crash or performance reports. */
    @Test
    fun theConsentStepNamesUsageDataOnly() {
        show { AnalyticsConsentScreen(onAnswer = {}) }

        compose.onNodeWithTag("onboarding.analytics.title").assertTextEquals("Share Usage Data")
        compose.onNodeWithText("Anonymous usage events help us fix problems and make pairing with your TV more reliable.")
            .assertExists()
        for (word in listOf("Diagnostics", "crash", "performance")) {
            val naming = hasText(word, substring = true, ignoreCase = true) or
                hasContentDescription(word, substring = true, ignoreCase = true)
            compose.onAllNodes(naming, useUnmergedTree = true).assertCountEquals(0)
        }
    }

    @Test
    fun theExplainerUsesAndroidWording() {
        var continued = 0
        show { LocalNetworkExplainerScreen(onContinue = { continued++ }) }

        compose.onNodeWithTag("onboarding.permission.title").assertTextEquals(string(R.string.onboarding_local_network_title))
        compose.onNodeWithText(string(R.string.onboarding_android_local_network_next_step)).assertExists()
        // The iOS sentence names the iOS dialog: never on Android.
        compose.onAllNodesWithText(string(R.string.onboarding_local_network_next_step)).assertCountEquals(0)

        compose.onNodeWithTag("onboarding.permission.continue").performClick()
        assertEquals(1, continued)
        assertEquals(listOf(HapticPattern.FirmPress), haptics.played)
    }

    @Test
    fun aTitleSplitsIntoWordsWhereALineMayBreak() {
        val nbsp = "\u00A0"
        assertEquals(listOf("Choisissez", "votre", "téléviseur${nbsp}?"), TitleFitting.words("Choisissez votre téléviseur${nbsp}?"))
        assertTrue(TitleFitting.words("  ").isEmpty())
    }

    @Test
    fun aTitleShrinksOnlyWhenItsLongestWordCannotFitAndNeverBelowTheDefaultSize() {
        val measurer = TextMeasurer(createFontFamilyResolver(context), LocaleList("tr"), Density(1f), LayoutDirection.Ltr)
        val style = TextStyle(fontSize = 28.sp, lineHeight = 34.sp)
        val word = measurer.measure("Televizyonunuzu", style, softWrap = false, maxLines = 1).size.width

        assertEquals(style, TitleFitting.style("Televizyonunuzu Seçin", style, maxWidth = word, fontScale = 2f, measurer = measurer))
        val threeQuarters = word * 3 / 4
        val smaller = TitleFitting.style("Televizyonunuzu Seçin", style, maxWidth = threeQuarters, fontScale = 2f, measurer = measurer)
        assertEquals(28f * threeQuarters / word, smaller.fontSize.value, 0.01f)
        // At 200 %, half the user's size is the default size: a narrower screen keeps it.
        val narrow = TitleFitting.style("Televizyonunuzu Seçin", style, maxWidth = word / 4, fontScale = 2f, measurer = measurer)
        assertEquals(14f, narrow.fontSize.value, 0.01f)
        assertEquals(17f, narrow.lineHeight.value, 0.01f)
    }
}
