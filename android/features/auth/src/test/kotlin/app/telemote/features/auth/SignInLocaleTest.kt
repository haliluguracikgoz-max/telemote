package app.telemote.features.auth

import android.icu.text.NumberFormat
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import app.telemote.backend.BackendError
import app.telemote.designsystem.RecordingHaptics
import app.telemote.l10n.R
import java.util.Locale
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
import org.robolectric.annotation.Config

/** The sign-in screens in Arabic (right to left) and Turkish. */
@RunWith(RobolectricTestRunner::class)
class SignInLocaleTest {
    @get:Rule
    val compose = createComposeRule()

    private val store = ViewModelStore()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val auth = FakeAuthService()

    @After
    fun tearDown() {
        store.clear()
        scope.cancel()
    }

    private fun showCodeStep(language: String) {
        val model = store.make(SignInViewModel::class) {
            SignInViewModel(SessionModel(auth, scope), locale = { language }, clock = TestClock())
        }
        compose.showScreen(RecordingHaptics()) { SignInScreen(model) }
        compose.onNodeWithTag("auth.email.field").performTextInput("user@example.com")
        compose.onNodeWithTag("auth.email.send").performClick()
        compose.waitForIdle()
    }

    private fun isArabic(text: String) = text.any { it in '؀'..'ۿ' }

    @Test
    @Config(qualifiers = "ar")
    fun arabicMirrorsTheScreenButNotTheDigits() {
        showCodeStep("ar")
        val root = compose.onRoot().getBoundsInRoot()
        val title = compose.onNodeWithTag("auth.code.title").getBoundsInRoot()
        val back = compose.onNodeWithTag("auth.code.back").getBoundsInRoot()
        val first = compose.onNodeWithTag("auth.code.box.0").getBoundsInRoot()
        val last = compose.onNodeWithTag("auth.code.box.5").getBoundsInRoot()

        assertTrue("root $root, title $title", root.right - title.right < 32.dp)
        assertTrue("root $root, back $back", back.left > root.right / 2)
        assertTrue("first $first, last $last", first.left < last.left)
        assertEquals(listOf(StartCall("user@example.com", "ar")), auth.starts)
        compose.onNodeWithTag("auth.code.title").assertTextEquals(string(R.string.auth_code_title))
        assertTrue(isArabic(string(R.string.auth_code_title)))
    }

    @Test
    @Config(qualifiers = "ar")
    fun arabicCountsDownWithTheLocalesDigits() {
        showCodeStep("ar")
        val arabic = Locale.forLanguageTag("ar")
        val countdown = AuthTime.countdown(60, arabic)
        val text = string(R.string.auth_code_resend_countdown, countdown)

        assertTrue(countdown, countdown.contains(NumberFormat.getIntegerInstance(arabic).format(0)))
        assertTrue(isArabic(text))
        compose.onNodeWithTag("auth.code.resend").assertTextEquals(text)
    }

    @Test
    @Config(qualifiers = "tr")
    fun turkishExplainsAWaitInTurkish() {
        auth.update { it.copy(start = failure(BackendError.RateLimited(retryAfterSeconds = 90))) }
        val model = store.make(SignInViewModel::class) {
            SignInViewModel(SessionModel(auth, scope), locale = { "tr" }, clock = TestClock())
        }
        compose.showScreen(RecordingHaptics()) { SignInScreen(model) }

        compose.onNodeWithTag("auth.email.field").performTextInput("user@example.com")
        compose.onNodeWithTag("auth.email.send").performClick()

        val wait = AuthTime.waitText(90, Locale.forLanguageTag("tr"))
        assertEquals("1 dakika 30 saniye", wait)
        compose.onNodeWithTag("auth.email.issue").assertTextEquals(string(R.string.auth_issue_rate_limited, wait))
        compose.onNodeWithTag("auth.email.title").assertTextEquals("Giriş yapın")
    }

    @Test
    @Config(qualifiers = "tr")
    fun turkishShowsTheCodeStepInTurkish() {
        showCodeStep("tr")

        compose.onNodeWithTag("auth.code.title").assertTextEquals("E‑postanızı kontrol edin")
        compose.onNodeWithTag("auth.code.changeEmail").assertTextEquals("Başka bir e‑posta kullan")
        val subtitle = testContext.resources.getQuantityString(R.plurals.auth_code_subtitle, 6, 6)
        compose.onNodeWithTag("auth.code.sentTo").assertTextEquals(subtitle, "user@example.com")
    }
}
