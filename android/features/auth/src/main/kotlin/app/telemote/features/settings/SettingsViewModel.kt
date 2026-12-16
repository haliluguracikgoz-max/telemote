package app.telemote.features.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.telemote.backend.BackendUser
import app.telemote.features.auth.AuthIssue
import app.telemote.features.auth.SessionModel
import app.telemote.features.auth.SessionModel.DeletionState
import java.net.URI
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The app's name and version as the about section shows them. */
data class AppVersionInfo(
    /** The name under the launcher icon, for the "Rate <app>" row. Empty hides that row. */
    val name: String = "",
    /** `versionName`, e.g. `1.0.0`. */
    val version: String,
    /** `versionCode`, e.g. `42`. */
    val build: String,
)

/** Links for help and legal text. A row shows only when its link is configured. */
data class SettingsLinks(
    val privacyPolicy: URI? = null,
    val termsOfUse: URI? = null,
    /** A `mailto:` link to the support address. */
    val support: URI? = null,
) {
    /** True when at least one help or legal link is configured. */
    val hasAny: Boolean
        get() = privacyPolicy != null || termsOfUse != null || support != null
}

/**
 * The "Share usage and diagnostics" switch (ADR 0004, #25). The app builds it from its consent
 * store: onboarding's consent step writes the same store, and the event queue reads it, so all of
 * them see a change at once.
 *
 * @property isOn true while the user shares anonymous usage events and diagnostics; false before
 *   any answer. Read when the screen opens and each time it comes back, so it must answer at once
 *   without waiting on the network.
 * @property record stores the choice: true shares, false stops sharing. Off takes effect before it
 *   returns (ADR 0004): collection stops and the events still queued on the device are deleted.
 */
class UsageSharingSetting(val isOn: () -> Boolean, val record: (isOn: Boolean) -> Unit)

/**
 * The settings screen: the account (email, sign out, delete account), the app language (per-app
 * languages), the usage and diagnostics switch, help and legal links, "Rate <app>", the app version
 * and the open-source licenses. A port of the iOS `SettingsModel`.
 *
 * Account actions go through the [SessionModel], so the whole app sees them; the deletion runs in
 * the app's scope and finishes even when this screen closes. The locked paywall can reuse a model
 * for its Sign out and Delete account buttons ([AccountActionDialogs]).
 *
 * @param session the app's session.
 * @param appVersion name, version and build for the about section.
 * @param links privacy policy, terms of use and support; rows without a link are hidden.
 * @param languages the app's language; the language list changes it.
 * @param usageSharing the usage and diagnostics switch, backed by the app's consent store; null hides it.
 * @param rateApp opens the Google Play listing for "Rate <app>" (Play In-App Review waits for the
 *   owner's approval); null hides the row.
 */
class SettingsViewModel(
    private val session: SessionModel,
    val appVersion: AppVersionInfo,
    val links: SettingsLinks = SettingsLinks(),
    private val languages: AppLanguageSetting,
    private val usageSharing: UsageSharingSetting? = null,
    private val rateApp: (() -> Unit)? = null,
) : ViewModel() {
    /**
     * What the settings screen shows.
     *
     * @property email the account's address; null while signed out.
     * @property isConfirmingSignOut the sign-out confirmation is showing.
     * @property language the chosen app language, or null while the app follows the phone's language.
     * @property isChoosingLanguage the language list is showing.
     * @property isUsageSharingOn the switch's value; false while it is hidden.
     */
    data class UiState(
        val email: String? = null,
        val deletion: DeletionState = DeletionState.Idle,
        val isConfirmingSignOut: Boolean = false,
        val language: String? = null,
        val isChoosingLanguage: Boolean = false,
        val showsUsageSharing: Boolean = false,
        val isUsageSharingOn: Boolean = false,
    ) {
        /** The account is being deleted: the screen shows progress and accepts no other action. */
        val isDeleting: Boolean
            get() = deletion == DeletionState.Deleting

        /** The deletion confirmation is showing. */
        val isConfirmingDeletion: Boolean
            get() = deletion == DeletionState.Confirming

        /** Why the last deletion failed, while its message shows. */
        val deletionIssue: AuthIssue?
            get() = (deletion as? DeletionState.Failed)?.issue

        override fun toString(): String =
            "UiState(hasEmail=${email != null}, deletion=$deletion, isConfirmingSignOut=$isConfirmingSignOut, " +
                "language=$language, isChoosingLanguage=$isChoosingLanguage, showsUsageSharing=$showsUsageSharing, " +
                "isUsageSharingOn=$isUsageSharingOn)"
    }

    /** What this screen keeps itself; the account comes from the session. */
    private data class LocalState(
        val isConfirmingSignOut: Boolean = false,
        val language: String? = null,
        val isChoosingLanguage: Boolean = false,
        val isUsageSharingOn: Boolean = false,
    )

    private val local = MutableStateFlow(
        LocalState(language = languages.current(), isUsageSharingOn = usageSharing?.isOn() ?: false),
    )

    val state: StateFlow<UiState> = combine(session.state, session.deletion, local) { sessionState, deletion, kept ->
        uiState(sessionState, deletion, kept)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, uiState(session.state.value, session.deletion.value, local.value))

    /** The languages the list offers, after "System default" (null). */
    val languageChoices: List<String> = AppLanguages.supported

    /** "Rate <app>" shows: the app can open its Google Play listing and has a name for the row. */
    val showsRateApp: Boolean
        get() = rateApp != null && appVersion.name.isNotEmpty()

    private fun uiState(sessionState: SessionModel.State, deletion: DeletionState, local: LocalState) =
        UiState(
            email = (sessionState as? SessionModel.State.SignedIn)?.user?.let(BackendUser::email),
            deletion = deletion,
            isConfirmingSignOut = local.isConfirmingSignOut,
            language = local.language,
            isChoosingLanguage = local.isChoosingLanguage,
            showsUsageSharing = usageSharing != null,
            isUsageSharingOn = usageSharing != null && local.isUsageSharingOn,
        )

    private val isDeleting: Boolean
        get() = session.deletion.value == DeletionState.Deleting

    /** Reads the stored choices again (the screen came back to the front): another screen may have changed them. */
    fun refresh() {
        local.update { it.copy(language = languages.current(), isUsageSharingOn = usageSharing?.isOn() ?: false) }
    }

    // Account

    /** Asks before signing out (signing in again needs a new emailed code). */
    fun requestSignOut() {
        if (!session.isSignedIn || isDeleting) return
        local.update { it.copy(isConfirmingSignOut = true) }
    }

    fun cancelSignOut() {
        local.update { it.copy(isConfirmingSignOut = false) }
    }

    /** Signs out; the app returns to the sign-in screen. */
    fun confirmSignOut() {
        local.update { it.copy(isConfirmingSignOut = false) }
        viewModelScope.launch { session.signOut() }
    }

    /** Shows the deletion confirmation. */
    fun requestAccountDeletion() {
        session.requestAccountDeletion()
    }

    /** Hides the deletion confirmation. */
    fun cancelAccountDeletion() {
        if (session.deletion.value == DeletionState.Confirming) session.cancelAccountDeletion()
    }

    /** Deletes the account on the server and everything on this phone, then signs out. */
    fun confirmAccountDeletion() {
        viewModelScope.launch { session.confirmAccountDeletion() }
    }

    /** Hides the deletion failure. */
    fun dismissDeletionError() {
        if (session.deletion.value is DeletionState.Failed) session.cancelAccountDeletion()
    }

    // Language

    /** Shows the list of languages. */
    fun showLanguages() {
        if (isDeleting) return
        local.update { it.copy(isChoosingLanguage = true) }
    }

    fun dismissLanguages() {
        local.update { it.copy(isChoosingLanguage = false) }
    }

    /** Sets the app's language ([AppLanguages.supported]); null follows the phone's language. */
    fun chooseLanguage(language: String?) {
        val choice = language?.let(AppLanguages::supportedOrNull)
        local.update { it.copy(isChoosingLanguage = false) }
        if (choice == local.value.language) return
        local.update { it.copy(language = choice) }
        languages.choose(choice)
    }

    // Privacy

    /**
     * Stores the usage and diagnostics choice. Turning it off stops sharing before this returns.
     * Nothing happens while the switch is hidden or when the choice is already stored.
     */
    fun setUsageSharing(isOn: Boolean) {
        val setting = usageSharing ?: return
        if (isOn == setting.isOn()) {
            local.update { it.copy(isUsageSharingOn = isOn) }
            return
        }
        setting.record(isOn)
        local.update { it.copy(isUsageSharingOn = setting.isOn()) }
    }

    // About

    /** Opens the Google Play listing, where the user rates the app. */
    fun rate() {
        if (showsRateApp) rateApp?.invoke()
    }
}
