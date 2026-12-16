package app.telemote.features.settings

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelStore
import app.telemote.backend.BackendError
import app.telemote.backend.SignOutReason
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.RecordingHaptics
import app.telemote.features.auth.AuthCall
import app.telemote.features.auth.FakeAuthService
import app.telemote.features.auth.SessionModel
import app.telemote.features.auth.failure
import app.telemote.features.auth.make
import app.telemote.features.auth.showScreen
import app.telemote.features.auth.string
import app.telemote.l10n.R
import java.net.URI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The settings screen in English: the account, its dialogs, the language list, the switch and the links. */
@RunWith(RobolectricTestRunner::class)
class SettingsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val haptics = RecordingHaptics()
    private val store = ViewModelStore()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val auth = FakeAuthService.signedIn()
    private val languages = FakeLanguages()
    private var wipes = 0
    private val opened = mutableListOf<URI>()
    private var backs = 0
    private var licenseOpens = 0
    private var rates = 0

    @After
    fun tearDown() {
        store.clear()
        scope.cancel()
    }

    private fun show(
        links: SettingsLinks = LINKS,
        usageSharing: UsageSharingSetting? = null,
        canRate: Boolean = true,
        planSection: (@Composable (Boolean) -> Unit)? = null,
    ): SessionModel {
        val session = SessionModel(auth, scope, wipeLocalData = { wipes += 1 })
        runBlocking { session.restore() }
        val model = store.make(SettingsViewModel::class) {
            SettingsViewModel(
                session = session,
                appVersion = AppVersionInfo(name = "Telemote", version = "1.0.0", build = "42"),
                links = links,
                languages = languages,
                usageSharing = usageSharing,
                rateApp = if (canRate) ({ rates += 1 }) else null,
            )
        }
        compose.showScreen(haptics) {
            SettingsScreen(
                viewModel = model,
                onBack = { backs += 1 },
                onOpenLicenses = { licenseOpens += 1 },
                openLink = { opened += it },
                planSection = planSection,
            )
        }
        return session
    }

    @Test
    fun theAccountAndTheVersionAreShown() {
        show()

        compose.onNodeWithText(string(R.string.settings_title)).assertExists()
        compose.onNodeWithTag("settings.account.email").assert(hasText("user@example.com"))
        compose.onNodeWithTag("settings.about.version").performScrollTo().assert(hasText("1.0.0"))
        compose.onNodeWithTag("settings.about.build").assert(hasText("42"))
        compose.onNodeWithText(string(R.string.settings_account_delete_footer)).assertExists()
    }

    @Test
    fun theAppsPlanSectionComesFirstAndWaitsWhileTheAccountIsDeleted() {
        var isPlanEnabled: Boolean? = null
        val gate = auth.hold(AuthCall.Delete)
        show(planSection = { enabled ->
            isPlanEnabled = enabled
            Text("Plan", Modifier.testTag("plan"))
        })
        val plan = compose.onNodeWithTag("plan").getBoundsInRoot()
        val account = compose.onNodeWithTag("settings.account.signOut").getBoundsInRoot()

        assertTrue("plan $plan, account $account", plan.bottom <= account.top)
        assertEquals(true, isPlanEnabled)

        compose.onNodeWithTag("settings.account.delete").performClick()
        compose.onNodeWithTag("settings.delete.confirm").performClick()
        compose.waitForIdle()
        assertEquals(false, isPlanEnabled)

        gate.complete(Unit)
        compose.waitForIdle()
    }

    @Test
    fun signingOutAsksFirst() {
        val session = show()

        compose.onNodeWithTag("settings.account.signOut").performClick()
        compose.onNodeWithText(string(R.string.settings_account_sign_out_message)).assertExists()
        compose.onNodeWithTag("settings.signOut.cancel").performClick()
        compose.onNodeWithTag("settings.signOut.dialog").assertDoesNotExist()
        assertTrue(session.isSignedIn)

        compose.onNodeWithTag("settings.account.signOut").performClick()
        compose.onNodeWithTag("settings.signOut.confirm").performClick()
        compose.waitForIdle()

        assertEquals(SessionModel.State.SignedOut(SignOutReason.UserInitiated), session.state.value)
        assertEquals(1, auth.signOutCount)
        compose.onNodeWithTag("settings.account.email").assertDoesNotExist()
    }

    @Test
    fun deletingTheAccountBlocksTheScreenUntilTheServerAnswers() {
        val session = show()
        val gate = auth.hold(AuthCall.Delete)

        compose.onNodeWithTag("settings.account.delete").performClick()
        val message = string(R.string.settings_android_delete_confirm_message)
        assertTrue(message.contains("Google Play"))
        assertFalse(message.contains("Apple"))
        compose.onNodeWithText(message).assertExists()
        compose.onNodeWithTag("settings.delete.confirm").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("settings.delete.progress").assertExists()
        compose.onNodeWithText(string(R.string.settings_delete_deleting)).assertExists()
        compose.onNodeWithTag("settings.back").assertDoesNotExist()

        gate.complete(Unit)
        compose.waitForIdle()

        compose.onNodeWithTag("settings.delete.progress").assertDoesNotExist()
        assertEquals(SessionModel.State.SignedOut(SignOutReason.AccountDeleted), session.state.value)
        assertEquals(1, wipes)
    }

    @Test
    fun aFailedDeletionIsExplained() {
        auth.update { it.copy(delete = failure(BackendError.Offline)) }
        val session = show()

        compose.onNodeWithTag("settings.account.delete").performClick()
        compose.onNodeWithTag("settings.delete.confirm").performClick()
        compose.waitForIdle()

        compose.onNodeWithText(string(R.string.settings_delete_failed_title)).assertExists()
        compose.onNodeWithText(string(R.string.auth_issue_offline)).assertExists()
        assertEquals(HapticPattern.Error, haptics.played.last())
        compose.onNodeWithTag("settings.deleteFailed.ok").performClick()
        compose.onNodeWithTag("settings.deleteFailed").assertDoesNotExist()
        assertTrue(session.isSignedIn)
        assertEquals(0, wipes)
    }

    @Test
    fun theLanguageListChangesTheAppLanguage() {
        show()
        val row = compose.onNodeWithTag("settings.language.row")
        row.assert(hasText(string(R.string.settings_android_language_system)))
        compose.onNodeWithText(string(R.string.settings_android_language_footer)).assertExists()

        row.performClick()
        for (name in listOf("English", "Français", "Español", "Türkçe", "العربية")) {
            compose.onNodeWithText(name).assertExists()
        }
        compose.onNodeWithTag("settings.language.option.system").assertIsSelected()
        compose.onNodeWithTag("settings.language.option.tr").performClick()

        assertEquals(listOf<String?>("tr"), languages.choices)
        compose.onNodeWithTag("settings.language.dialog").assertDoesNotExist()
        row.assert(hasText("Türkçe"))
        assertEquals(HapticPattern.Selection, haptics.played.last())
    }

    @Test
    fun withoutAConsentStoreThereIsNoUsageSwitch() {
        show()

        compose.onNodeWithTag("settings.privacy.usageSharing").assertDoesNotExist()
        compose.onNodeWithText(string(R.string.settings_privacy_header)).assertDoesNotExist()
    }

    @Test
    fun theUsageSwitchNamesUsageDataOnly() {
        show(usageSharing = FakeUsageConsentStore(isAllowed = false).setting)

        compose.onNodeWithTag("settings.privacy.usageSharing").performScrollTo()
            .assert(hasText(string(R.string.settings_android_usage_sharing)))
        compose.onNodeWithText(string(R.string.settings_android_usage_sharing_footer)).assertExists()
        compose.onNodeWithText(string(R.string.settings_privacy_usage_sharing)).assertDoesNotExist()
        compose.onNodeWithText(string(R.string.settings_privacy_usage_sharing_footer)).assertDoesNotExist()
    }

    @Test
    fun turningTheUsageSwitchOffStopsSharing() {
        val store = FakeUsageConsentStore(isAllowed = true, initialQueuedEvents = 3)
        show(usageSharing = store.setting)
        val switch = compose.onNodeWithTag("settings.privacy.usageSharing").performScrollTo()

        switch.assertIsOn().performClick()

        switch.assertIsOff()
        assertEquals(listOf(false), store.records)
        assertEquals(0, store.queuedEvents)
        assertEquals(HapticPattern.Selection, haptics.played.last())
    }

    @Test
    fun helpLinksOpenOutsideTheApp() {
        show()

        compose.onNodeWithTag("settings.help.privacy").performScrollTo().performClick()
        compose.onNodeWithTag("settings.help.terms").performScrollTo().performClick()
        compose.onNodeWithTag("settings.help.support").performScrollTo().performClick()

        assertEquals(listOf(LINKS.privacyPolicy, LINKS.termsOfUse, LINKS.support), opened)
    }

    @Test
    fun onlyConfiguredLinksAreShown() {
        show(links = SettingsLinks(privacyPolicy = LINKS.privacyPolicy))

        compose.onNodeWithTag("settings.help.privacy").assertExists()
        compose.onNodeWithTag("settings.help.terms").assertDoesNotExist()
        compose.onNodeWithTag("settings.help.support").assertDoesNotExist()
    }

    @Test
    fun noLinkHidesTheWholeHelpSection() {
        show(links = SettingsLinks())

        compose.onNodeWithText(string(R.string.settings_help_header)).assertDoesNotExist()
    }

    @Test
    fun rateOpensTheStoreListing() {
        show()

        compose.onNodeWithTag("settings.about.rate").performScrollTo()
            .assertTextEquals(string(R.string.settings_about_rate, "Telemote"))
            .performClick()

        assertEquals(1, rates)
    }

    @Test
    fun withoutTheListingThereIsNoRateRow() {
        show(canRate = false)

        compose.onNodeWithTag("settings.about.rate").assertDoesNotExist()
    }

    @Test
    fun backAndLicensesAreTheAppsToShow() {
        show()

        compose.onNodeWithTag("settings.about.licenses").performScrollTo().performClick()
        compose.onNodeWithTag("settings.back").performClick()

        assertEquals(1, licenseOpens)
        assertEquals(1, backs)
    }

    private companion object {
        val LINKS = SettingsLinks(
            privacyPolicy = URI("https://example.com/privacy"),
            termsOfUse = URI("https://example.com/terms"),
            support = URI("mailto:support@example.com"),
        )
    }
}
