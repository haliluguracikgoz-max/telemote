package app.telemote.features.pairing

import android.content.Context
import android.text.TextUtils
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import app.telemote.core.CodeFormat
import app.telemote.core.PairingPrompt
import app.telemote.core.TVProtocol
import app.telemote.designsystem.RecordingHaptics
import app.telemote.designsystem.TelemoteTheme
import app.telemote.features.pairing.troubleshooting.TroubleshootingTestResult
import app.telemote.l10n.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The screen in Arabic (right to left) and Turkish. */
@RunWith(RobolectricTestRunner::class)
class PairingScreenLocaleTest {
    @get:Rule
    val compose = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun string(id: Int): String = context.getString(id)

    private fun show(controller: FakeTVController) {
        val model = PairingViewModel(controller, credentials = null, timing = null, scope = scope)
        // The app declares supportsRtl; this library's test manifest does not, so the locale's
        // direction is set here, as the app's window sets it.
        val locale = context.resources.configuration.locales[0]
        val direction = if (TextUtils.getLayoutDirectionFromLocale(locale) == View.LAYOUT_DIRECTION_RTL) {
            LayoutDirection.Rtl
        } else {
            LayoutDirection.Ltr
        }
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                TelemoteTheme(haptics = RecordingHaptics()) {
                    PairingScreen(
                        model = model,
                        troubleshootingTest = { TroubleshootingTestResult.Passed },
                        openSettings = {},
                        onPaired = {},
                        onClose = {},
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun codeController(received: Recorder<String>) =
        FakeTVController(fixtureDevice(TVProtocol.AndroidTvRemote)) { _, pairing ->
            pairing.show(PairingPrompt.EnterCode(CodeFormat.SIX_HEX))
            received.append(pairing.requestCode(CodeFormat.SIX_HEX, 1))
            pairing.finish()
        }

    @Test
    @Config(qualifiers = "ar")
    fun arabicMirrorsTheScreenButKeepsTheCodeLeftToRight() {
        assertEquals("ar", context.resources.configuration.locales[0].language)
        val received = Recorder<String>()
        show(codeController(received))
        compose.onNodeWithTag("pairing.title").assertTextEquals(string(R.string.pairing_code_title))

        // The close button sits at the start of the bar: on the right in Arabic.
        val root = compose.onRoot().getBoundsInRoot()
        val close = compose.onNodeWithTag("pairing.close").getBoundsInRoot()
        assertTrue(close.left > (root.right - root.left) / 2)
        // The code's boxes keep the TV's left-to-right order.
        val first = compose.onNodeWithTag("pairing.code.box.0").getBoundsInRoot()
        val second = compose.onNodeWithTag("pairing.code.box.1").getBoundsInRoot()
        assertTrue(first.left < second.left)

        // Arabic-Indic digits become the TV's digits.
        compose.onNodeWithTag("pairing.code.field").performTextInput("١٢٣abc")
        compose.waitForIdle()
        assertEquals(listOf("123ABC"), received.values)
    }

    @Test
    @Config(qualifiers = "ar")
    fun arabicCountsDownWithItsPluralForms() {
        val tvAnswer = Gate()
        show(
            FakeTVController(fixtureDevice(TVProtocol.LgWebOs)) { _, pairing ->
                pairing.show(PairingPrompt.AcceptOnTV)
                tvAnswer.await()
            },
        )
        val seconds = context.resources.getQuantityString(R.plurals.pairing_accept_seconds_left, 120, 120)
        compose.onNodeWithTag("pairing.countdown")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, seconds))
        compose.onNodeWithTag("pairing.title").assertTextEquals(string(R.string.pairing_accept_accept_title))
    }

    @Test
    @Config(qualifiers = "tr")
    fun turkishShowsTurkishTextsAndTakesTheCode() {
        assertEquals("tr", context.resources.configuration.locales[0].language)
        val received = Recorder<String>()
        show(codeController(received))
        compose.onNodeWithTag("pairing.title").assertTextEquals(string(R.string.pairing_code_title))
        compose.onNodeWithTag("pairing.message").assertTextEquals(string(R.string.pairing_code_body))

        compose.onNodeWithTag("pairing.code.field").performTextInput("abcdef")
        compose.waitForIdle()
        assertEquals(listOf("ABCDEF"), received.values)
    }
}
