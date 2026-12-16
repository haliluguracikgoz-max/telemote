package app.telemote.features.onboarding

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.icu.text.ListFormatter
import android.view.View
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import app.telemote.designsystem.RecordingHaptics
import app.telemote.designsystem.TelemoteTheme
import app.telemote.features.onboarding.discovery.DiscoveryListScreen
import app.telemote.features.onboarding.discovery.DiscoveryListViewModel
import app.telemote.features.onboarding.discovery.DiscoveryUpdate
import app.telemote.features.onboarding.discovery.LocalNetworkAccess
import app.telemote.l10n.R
import java.text.NumberFormat
import java.util.Locale
import kotlin.time.TimeSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The screens in Arabic (right to left) and Turkish, against English. */
@RunWith(RobolectricTestRunner::class)
class OnboardingLocaleTest {
    @get:Rule
    val compose = createComposeRule()

    private val store = ViewModelStore()
    private val discovery = FakeDiscovery()
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        store.clear()
    }

    private fun string(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun showWelcome(): WelcomeContent {
        val content = WelcomeContent.of(Samples.phaseOneProtocols, isDemoAvailable = true)
        compose.setContent {
            TelemoteTheme(darkTheme = false, haptics = RecordingHaptics()) {
                WelcomeScreen(content = content, onContinue = {})
            }
        }
        compose.waitForIdle()
        return content
    }

    private fun showList() {
        val model = store.make(DiscoveryListViewModel::class) {
            DiscoveryListViewModel(testDependencies(discovery, TimeSource.Monotonic))
        }
        compose.setContent {
            TelemoteTheme(darkTheme = false, haptics = RecordingHaptics()) {
                DiscoveryListScreen(viewModel = model, onSelectTV = {}, onNeedHelp = {}, onTryDemo = {}, openSettings = {})
            }
        }
        compose.waitForIdle()
    }

    private fun deny() {
        compose.runOnIdle { discovery.send(DiscoveryUpdate.Access(LocalNetworkAccess.Denied)) }
        compose.waitForIdle()
    }

    private fun brandsBody(content: WelcomeContent, locale: Locale): String =
        string(R.string.onboarding_welcome_highlight_brands_body, ListFormatter.getInstance(locale).format(content.brandNames))

    private fun resources(languageTag: String): Resources {
        val configuration = Configuration(context.resources.configuration)
        configuration.setLocale(Locale.forLanguageTag(languageTag))
        return context.createConfigurationContext(configuration).resources
    }

    /**
     * Android sends usage events only (ADR 0005). In every language the consent step's title is the
     * Settings switch's label, and no text on the step names diagnostics, crash or performance
     * reports, including the points and answers it shares with iOS.
     */
    @Test
    fun theAndroidConsentNamesUsageDataOnlyInEveryLanguage() {
        val diagnosticsWords = mapOf(
            "en" to listOf("diagnos", "crash", "performance"),
            "fr" to listOf("diagnostic", "plantage", "performance"),
            "es" to listOf("diagnóstico", "fallo", "rendimiento"),
            "tr" to listOf("tanılama", "çökme", "performans"),
            "ar" to listOf("تشخيص", "أعطال", "أداء"),
        )
        val step = listOf(
            R.string.onboarding_android_analytics_title,
            R.string.onboarding_android_analytics_body,
            R.string.onboarding_analytics_point_events,
            R.string.onboarding_analytics_point_anonymous,
            R.string.onboarding_analytics_point_settings,
            R.string.onboarding_analytics_allow_button,
            R.string.onboarding_analytics_decline_button,
        )
        val englishTitle = resources("en").getString(R.string.onboarding_android_analytics_title)
        for ((language, words) in diagnosticsWords) {
            val localized = resources(language)
            val title = localized.getString(R.string.onboarding_android_analytics_title)
            assertEquals(language, localized.getString(R.string.settings_android_usage_sharing), title)
            if (language != "en") assertNotEquals("$language is translated", englishTitle, title)
            for (id in step) {
                val text = localized.getString(id)
                for (word in words) {
                    assertFalse("$language: \"$text\" names $word", text.contains(word, ignoreCase = true))
                }
            }
        }
    }

    @Test
    fun englishLinksLineUpOnTheLeft() {
        showList()
        val help = compose.onNodeWithTag("discovery.list.help").getBoundsInRoot()
        assertTrue(help.left < 24.dp)
    }

    @Test
    @Config(qualifiers = "ar")
    fun arabicMirrorsTheListAndUsesArabicText() {
        showList()
        val root = compose.onRoot().getBoundsInRoot()
        val help = compose.onNodeWithTag("discovery.list.help").getBoundsInRoot()
        assertEquals(View.LAYOUT_DIRECTION_RTL, context.resources.configuration.layoutDirection)
        assertTrue("root $root, help $help", root.right - help.right < 24.dp)
        compose.onNodeWithTag("discovery.list.title", useUnmergedTree = true)
            .assertTextEquals(string(R.string.discovery_searching_title))
        assertTrue(string(R.string.discovery_searching_title).any { it in '\u0600'..'\u06FF' })
    }

    @Test
    @Config(qualifiers = "ar")
    fun arabicFormatsTheBrandList() {
        val content = showWelcome()
        compose.onNodeWithText(brandsBody(content, Locale.forLanguageTag("ar")), useUnmergedTree = true).assertExists()
    }

    @Test
    @Config(qualifiers = "ar")
    fun arabicNumbersTheStepsWithArabicDigits() {
        showList()
        deny()
        val one = NumberFormat.getIntegerInstance(Locale.forLanguageTag("ar")).format(1)
        compose.onNodeWithText(one, useUnmergedTree = true).assertExists()
        compose.onNodeWithText(string(R.string.discovery_android_denied_step_turn_on), useUnmergedTree = true).assertExists()
    }

    @Test
    @Config(qualifiers = "tr")
    fun turkishJoinsTheBrandsWithVe() {
        val content = showWelcome()
        val body = brandsBody(content, Locale.forLanguageTag("tr"))
        assertTrue(body, body.contains(" ve "))
        compose.onNodeWithText(body, useUnmergedTree = true).assertExists()
    }

    @Test
    @Config(qualifiers = "tr")
    fun turkishShowsTheAndroidSteps() {
        showList()
        deny()
        assertEquals(
            "İzinler > Yakındaki cihazlar bölümüne gidip “İzin ver” seçeneğini belirleyin.",
            string(R.string.discovery_android_denied_step_turn_on),
        )
        compose.onNodeWithText(string(R.string.discovery_android_denied_step_turn_on), useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("discovery.denied.openSettings").assertTextEquals("Ayarları Aç")
    }
}
