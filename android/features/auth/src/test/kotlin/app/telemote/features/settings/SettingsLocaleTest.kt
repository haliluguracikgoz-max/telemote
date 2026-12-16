package app.telemote.features.settings

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import app.telemote.designsystem.RecordingHaptics
import app.telemote.features.auth.FakeAuthService
import app.telemote.features.auth.SessionModel
import app.telemote.features.auth.make
import app.telemote.features.auth.showScreen
import app.telemote.features.auth.string
import app.telemote.l10n.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The settings screen in Arabic (right to left) and Turkish. */
@RunWith(RobolectricTestRunner::class)
class SettingsLocaleTest {
    @get:Rule
    val compose = createComposeRule()

    private val store = ViewModelStore()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After
    fun tearDown() {
        store.clear()
        scope.cancel()
    }

    private fun show() {
        val session = SessionModel(FakeAuthService.signedIn(), scope)
        runBlocking { session.restore() }
        val model = store.make(SettingsViewModel::class) {
            SettingsViewModel(
                session = session,
                appVersion = AppVersionInfo(name = "Telemote", version = "1.0.0", build = "42"),
                languages = FakeLanguages(),
            )
        }
        compose.showScreen(RecordingHaptics()) {
            SettingsScreen(viewModel = model, onBack = {}, onOpenLicenses = {}, openLink = {})
        }
    }

    private fun isArabic(text: String) = text.any { it in '؀'..'ۿ' }

    @Test
    @Config(qualifiers = "ar")
    fun arabicMirrorsTheScreen() {
        show()
        val root = compose.onRoot().getBoundsInRoot()
        val back = compose.onNodeWithTag("settings.back").getBoundsInRoot()
        val signOut = compose.onNodeWithTag("settings.account.signOut").getBoundsInRoot()

        assertTrue("root $root, back $back", back.left > root.right / 2)
        compose.onNodeWithText(string(R.string.settings_title)).assertExists()
        assertTrue(isArabic(string(R.string.settings_title)))
        compose.onNodeWithTag("settings.account.signOut").assert(hasText(string(R.string.settings_account_sign_out)))
        assertTrue("root $root, sign out $signOut", signOut.right > root.right / 2)
    }

    @Test
    @Config(qualifiers = "ar")
    fun arabicExplainsTheDeletionForGooglePlay() {
        show()

        compose.onNodeWithTag("settings.account.delete").performClick()

        val message = string(R.string.settings_android_delete_confirm_message)
        assertTrue(isArabic(message))
        assertTrue(message.contains("Google Play"))
        compose.onNodeWithText(message).assertExists()
    }

    @Test
    @Config(qualifiers = "tr")
    fun turkishShowsTheLanguageRowInTurkish() {
        show()

        compose.onNodeWithText("Ayarlar").assertExists()
        compose.onNodeWithTag("settings.language.row").assert(hasText("Uygulama dili")).assert(hasText("Sistem varsayılanı"))
        compose.onNodeWithText(string(R.string.settings_android_language_footer)).assertExists()
        compose.onNodeWithTag("settings.language.row").performClick()
        compose.onNodeWithText("Türkçe").assertExists()
        compose.onNodeWithText("Français").assertExists()
    }
}
