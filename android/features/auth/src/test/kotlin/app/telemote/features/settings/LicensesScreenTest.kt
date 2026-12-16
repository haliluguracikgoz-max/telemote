package app.telemote.features.settings

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.RecordingHaptics
import app.telemote.features.auth.showScreen
import app.telemote.features.auth.string
import app.telemote.l10n.R
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The open-source licenses screen: the app's notices file, a missing file, and the layout in Arabic. */
@RunWith(RobolectricTestRunner::class)
class LicensesScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val haptics = RecordingHaptics()
    private var backs = 0

    private fun show(load: suspend () -> ThirdPartyNotices?) {
        compose.showScreen(haptics) { LicensesScreen(onBack = { backs += 1 }, load = load) }
        compose.waitForIdle()
    }

    @Test
    fun theAppsNoticesShowEverySection() {
        val notices = ThirdPartyNotices.parse(noticesFile.readText())
        show { notices }

        compose.onNodeWithText(string(R.string.settings_licenses_title)).assertExists()
        compose.onNodeWithText(checkNotNull(notices.title)).assertExists()
        compose.onAllNodesWithTag("settings.licenses.section").onFirst().assertTextEquals(notices.sections.first().title)
        val last = notices.sections.last().title
        compose.onNodeWithTag("settings.licenses.content").performScrollToNode(hasText(last))
        compose.onNodeWithText(last).assertExists()
        compose.onAllNodesWithTag("settings.licenses.text").onFirst().assertExists()

        compose.onNodeWithTag("settings.licenses.back").performClick()
        assertEquals(1, backs)
    }

    @Test
    fun aMissingFileShowsAnError() {
        show { null }

        compose.onNodeWithTag("settings.licenses.error").assertExists()
        compose.onNodeWithText(string(R.string.settings_licenses_unavailable)).assertExists()
        assertEquals(HapticPattern.Error, haptics.played.last())
    }

    @Test
    fun aFailingReadShowsAnError() {
        show { error("unreadable") }

        compose.onNodeWithTag("settings.licenses.error").assertExists()
    }

    @Test
    @Config(qualifiers = "ar")
    fun arabicKeepsTheEnglishNoticesLeftToRight() {
        val notices = ThirdPartyNotices.parse(noticesFile.readText())
        show { notices }
        val root = compose.onRoot().getBoundsInRoot()
        val back = compose.onNodeWithTag("settings.licenses.back").getBoundsInRoot()
        val section = compose.onAllNodesWithTag("settings.licenses.section").onFirst().getBoundsInRoot()

        assertTrue("root $root, back $back", back.left > root.right / 2)
        assertTrue("root $root, section $section", section.left - root.left < 32.dp)
        assertTrue(string(R.string.settings_licenses_title).any { it in '؀'..'ۿ' })
    }

    @Test
    fun codeSpansAreMonospaced() {
        val text = inlineCode("Uses `polo.proto`, `a` and `b")

        assertEquals("Uses polo.proto, a and `b", text.text)
        val spans = text.spanStyles.map { Triple(it.start, it.end, it.item.fontFamily) }
        assertEquals(listOf(Triple(5, 15, FontFamily.Monospace), Triple(17, 18, FontFamily.Monospace)), spans)
        assertEquals("plain", inlineCode("plain").text)
        assertTrue(inlineCode("").text.isEmpty())
    }

    private companion object {
        /** `android/legal/THIRD_PARTY_NOTICES.md`, found from the module folder (the tests' working folder). */
        val noticesFile: File = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "legal/${ThirdPartyNotices.ASSET_NAME}") }
            .first { it.isFile }
    }
}
