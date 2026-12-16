package app.telemote.features.settings

import app.cash.turbine.test
import app.telemote.backend.BackendError
import app.telemote.backend.SignOutReason
import app.telemote.features.auth.AuthCall
import app.telemote.features.auth.AuthIssue
import app.telemote.features.auth.FakeAuthService
import app.telemote.features.auth.MainDispatcherRule
import app.telemote.features.auth.SessionModel
import app.telemote.features.auth.SessionModel.DeletionState
import app.telemote.features.auth.failure
import java.net.URI
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The app's language as the language list sees it: a stored choice, or none. */
class FakeLanguages(var choice: String? = null) : AppLanguageSetting {
    /** The choices the list stored, in order. */
    val choices = mutableListOf<String?>()

    override fun current(): String? = choice

    override fun choose(language: String?) {
        choices += language
        choice = language
    }
}

/**
 * The app's consent store as the usage and diagnostics switch sees it (ADR 0004): sharing is off
 * until the user agrees, and turning it off empties the event queue before `record` returns.
 */
class FakeUsageConsentStore(var isAllowed: Boolean = false, initialQueuedEvents: Int = 0) {
    var queuedEvents = initialQueuedEvents
        private set

    /** The choices the switch stored, in order. */
    val records = mutableListOf<Boolean>()

    val setting = UsageSharingSetting(
        isOn = { isAllowed },
        record = { isOn ->
            records += isOn
            isAllowed = isOn
            if (!isOn) queuedEvents = 0
        },
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    @get:Rule
    val main = MainDispatcherRule(UnconfinedTestDispatcher())

    private val auth = FakeAuthService.signedIn()
    private var wipeCount = 0
    private val languages = FakeLanguages()

    private suspend fun TestScope.session(): SessionModel =
        SessionModel(auth, backgroundScope, wipeLocalData = { wipeCount += 1 }).also { it.restore() }

    private suspend fun TestScope.makeModels(
        links: SettingsLinks = SettingsLinks(),
        appName: String = "",
        usageSharing: UsageSharingSetting? = null,
        rateApp: (() -> Unit)? = null,
    ): Pair<SessionModel, SettingsViewModel> {
        val session = session()
        val settings = SettingsViewModel(
            session = session,
            appVersion = AppVersionInfo(name = appName, version = "1.0.0", build = "42"),
            links = links,
            languages = languages,
            usageSharing = usageSharing,
            rateApp = rateApp,
        )
        return session to settings
    }

    private val SettingsViewModel.ui: SettingsViewModel.UiState
        get() = state.value

    // Account

    @Test
    fun theAccountVersionAndLinksAreShown() = runTest {
        val privacy = URI("https://example.com/privacy")
        val (_, settings) = makeModels(links = SettingsLinks(privacyPolicy = privacy))

        assertEquals("user@example.com", settings.ui.email)
        assertEquals(AppVersionInfo(version = "1.0.0", build = "42"), settings.appVersion)
        assertEquals(privacy, settings.links.privacyPolicy)
        assertTrue(settings.links.hasAny)
        assertFalse(SettingsLinks().hasAny)
    }

    @Test
    fun signingOutAsksFirst() = runTest {
        val (session, settings) = makeModels()

        settings.requestSignOut()
        assertTrue(settings.ui.isConfirmingSignOut)
        settings.cancelSignOut()
        assertFalse(settings.ui.isConfirmingSignOut)
        assertTrue(session.isSignedIn)

        settings.requestSignOut()
        settings.confirmSignOut()
        runCurrent()

        assertFalse(settings.ui.isConfirmingSignOut)
        assertEquals(SessionModel.State.SignedOut(SignOutReason.UserInitiated), session.state.value)
        assertNull(settings.ui.email)
        assertEquals(1, auth.signOutCount)
        settings.requestSignOut()
        assertFalse(settings.ui.isConfirmingSignOut)
    }

    @Test
    fun theDeletionConfirmationFollowsTheSession() = runTest {
        val (session, settings) = makeModels()

        settings.requestAccountDeletion()
        assertEquals(DeletionState.Confirming, session.deletion.value)
        assertTrue(settings.ui.isConfirmingDeletion)
        settings.cancelAccountDeletion()
        assertEquals(DeletionState.Idle, session.deletion.value)
        assertFalse(settings.ui.isConfirmingDeletion)
        settings.dismissDeletionError()
        assertEquals(DeletionState.Idle, session.deletion.value)
    }

    @Test
    fun deletingTheAccountWipesTheDeviceAndSignsOut() = runTest {
        val (session, settings) = makeModels()
        settings.requestAccountDeletion()
        val gate = auth.hold(AuthCall.Delete)

        settings.confirmAccountDeletion()
        runCurrent()

        assertTrue(settings.ui.isDeleting)
        settings.requestSignOut()
        settings.showLanguages()
        assertFalse(settings.ui.isConfirmingSignOut)
        assertFalse(settings.ui.isChoosingLanguage)
        gate.complete(Unit)
        runCurrent()

        assertEquals(1, auth.deleteCount)
        assertEquals(1, wipeCount)
        assertFalse(settings.ui.isDeleting)
        assertEquals(SessionModel.State.SignedOut(SignOutReason.AccountDeleted), session.state.value)
    }

    @Test
    fun aFailedDeletionIsExplainedUntilDismissed() = runTest {
        auth.update { it.copy(delete = failure(BackendError.Offline)) }
        val (session, settings) = makeModels()
        settings.requestAccountDeletion()

        settings.confirmAccountDeletion()
        runCurrent()

        assertEquals(AuthIssue.Offline, settings.ui.deletionIssue)
        assertTrue(session.isSignedIn)
        assertEquals(0, wipeCount)
        settings.cancelAccountDeletion()
        assertEquals(AuthIssue.Offline, settings.ui.deletionIssue)
        settings.dismissDeletionError()
        assertNull(settings.ui.deletionIssue)
        assertEquals(DeletionState.Idle, session.deletion.value)
    }

    // Language

    @Test
    fun theLanguageListChangesTheAppLanguage() = runTest {
        val (_, settings) = makeModels()
        assertNull(settings.ui.language)
        assertEquals(listOf("en", "fr", "es", "tr", "ar"), settings.languageChoices)

        settings.showLanguages()
        assertTrue(settings.ui.isChoosingLanguage)
        settings.chooseLanguage("tr")

        assertFalse(settings.ui.isChoosingLanguage)
        assertEquals("tr", settings.ui.language)
        assertEquals(listOf<String?>("tr"), languages.choices)

        settings.chooseLanguage("tr")
        settings.chooseLanguage("de")
        settings.chooseLanguage(null)
        assertNull(settings.ui.language)
        assertEquals(listOf("tr", null), languages.choices)

        settings.showLanguages()
        settings.dismissLanguages()
        assertFalse(settings.ui.isChoosingLanguage)
        assertEquals(listOf("tr", null), languages.choices)
    }

    @Test
    fun theLanguageRowShowsAChoiceMadeElsewhere() = runTest {
        languages.choice = "ar"
        val (_, settings) = makeModels()
        assertEquals("ar", settings.ui.language)

        languages.choice = null
        settings.refresh()

        assertNull(settings.ui.language)
        assertTrue(languages.choices.isEmpty())
    }

    // Usage and diagnostics (ADR 0004)

    @Test
    fun withoutAStoreTheSwitchIsHiddenAndOff() = runTest {
        val (_, settings) = makeModels()

        assertFalse(settings.ui.showsUsageSharing)
        assertFalse(settings.ui.isUsageSharingOn)
        settings.setUsageSharing(true)
        assertFalse(settings.ui.isUsageSharingOn)
    }

    @Test
    fun theSwitchShowsTheStoredChoice() = runTest {
        for (isAllowed in listOf(false, true)) {
            val store = FakeUsageConsentStore(isAllowed = isAllowed)
            val (_, settings) = makeModels(usageSharing = store.setting)

            assertTrue(settings.ui.showsUsageSharing)
            assertEquals(isAllowed, settings.ui.isUsageSharingOn)
            assertTrue(store.records.isEmpty())
        }
    }

    /** Off takes effect before the call returns: by the next line the store has stopped sharing and emptied its queue. */
    @Test
    fun turningTheSwitchOffStopsSharingAtOnce() = runTest {
        val store = FakeUsageConsentStore(isAllowed = true, initialQueuedEvents = 12)
        val (_, settings) = makeModels(usageSharing = store.setting)

        settings.setUsageSharing(false)

        assertEquals(listOf(false), store.records)
        assertFalse(store.isAllowed)
        assertEquals(0, store.queuedEvents)
        assertFalse(settings.ui.isUsageSharingOn)
    }

    @Test
    fun turningTheSwitchOnStoresTheChoiceOnce() = runTest {
        val store = FakeUsageConsentStore()
        val (_, settings) = makeModels(usageSharing = store.setting)

        settings.setUsageSharing(true)
        settings.setUsageSharing(true)

        assertEquals(listOf(true), store.records)
        assertTrue(settings.ui.isUsageSharingOn)
    }

    /** Onboarding's consent step stores Share after the screen opened: coming back, the switch shows it. */
    @Test
    fun theSwitchFollowsAChoiceStoredElsewhere() = runTest {
        val store = FakeUsageConsentStore()
        val (_, settings) = makeModels(usageSharing = store.setting)
        assertFalse(settings.ui.isUsageSharingOn)

        store.isAllowed = true
        settings.refresh()

        assertTrue(settings.ui.isUsageSharingOn)
        assertTrue(store.records.isEmpty())
    }

    @Test
    fun turningTheSwitchRedrawsIt() = runTest {
        val store = FakeUsageConsentStore(isAllowed = true)
        val (_, settings) = makeModels(usageSharing = store.setting)

        settings.state.test {
            assertTrue(awaitItem().isUsageSharingOn)
            settings.setUsageSharing(false)
            assertFalse(awaitItem().isUsageSharingOn)
        }
    }

    // Rate <app>

    @Test
    fun theRateRowNeedsTheListingAndTheAppName() = runTest {
        var opens = 0
        val rate = { opens += 1 }

        val (_, settings) = makeModels(appName = "Telemote", rateApp = rate)
        assertTrue(settings.showsRateApp)
        settings.rate()
        assertEquals(1, opens)

        assertFalse(makeModels(appName = "Telemote").second.showsRateApp)
        val nameless = makeModels(appName = "", rateApp = rate).second
        assertFalse(nameless.showsRateApp)
        nameless.rate()
        assertEquals(1, opens)
        assertTrue(AppVersionInfo(version = "1.0.0", build = "42").name.isEmpty())
    }

    @Test
    fun theStateNeverPrintsTheAddress() = runTest {
        val (_, settings) = makeModels()

        assertFalse(settings.ui.toString().contains("example.com"))
    }
}
