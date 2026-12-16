package app.telemote.approot

import android.content.Context
import android.content.res.Configuration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.RecordingHaptics
import app.telemote.designsystem.TelemoteTheme
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import app.telemote.l10n.R as Strings

@RunWith(RobolectricTestRunner::class)
class UpdateRequiredScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val haptics = RecordingHaptics()

    @Test
    fun saysWhyAndOpensGooglePlay() {
        var opened = 0
        compose.setContent {
            TelemoteTheme(haptics = haptics) { UpdateRequiredScreen(onUpdate = { opened += 1 }) }
        }
        compose.onNodeWithTag("update.title")
            .assertTextEquals(context.getString(Strings.string.app_update_title))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithTag("update.body").assertTextEquals(context.getString(Strings.string.app_android_update_body))
        compose.onNodeWithTag("update.open").assertTextEquals(context.getString(Strings.string.app_update_action))

        compose.onNodeWithTag("update.open").performClick()

        assertEquals(1, opened)
        assertEquals(listOf(HapticPattern.Selection), haptics.played)
    }

    @Test
    fun withoutAListingThereIsNoButton() {
        compose.setContent { TelemoteTheme(haptics = haptics) { UpdateRequiredScreen(onUpdate = null) } }
        compose.onNodeWithTag("update.title").assertExists()
        compose.onNodeWithTag("update.open").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "ar")
    fun readsInArabic() {
        compose.setContent { TelemoteTheme(haptics = haptics) { UpdateRequiredScreen(onUpdate = {}) } }
        val title = context.getString(Strings.string.app_update_title)
        assertTrue(title.any { Character.UnicodeBlock.of(it) == Character.UnicodeBlock.ARABIC })
        compose.onNodeWithTag("update.title").assertTextEquals(title)
    }

    // Android shows Google Play where iOS says App Store (android/README.md), in every language.
    @Test
    fun theTextNamesGooglePlayAndNeverTheAppStore() {
        for (language in listOf("en", "fr", "es", "tr", "ar")) {
            val localized = context.createConfigurationContext(
                Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) },
            )
            val body = localized.getString(Strings.string.app_android_update_body)
            assertTrue("$language: $body", body.contains("Google Play") || body.contains("Google Play"))
            assertFalse("$language: $body", body.contains("App Store") || body.contains("App Store"))
        }
    }
}
