package app.telemote.approot

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What the app root shows. */
data class AppState(
    /** The state kept on this device is loaded: the splash screen may go. */
    val isReady: Boolean = false,
    /** The server's minimum version is newer than this build: only the update screen shows. */
    val requiresUpdate: Boolean = false,
)

/**
 * The app across its screens: the launch work, the foreground hook and the app-level gates (the
 * minimum version now; sign-in, access and the TV session join as their modules land). A port of
 * the iOS `AppModel`. One per activity; the services live in [AppEnvironment], one per process.
 *
 * @param foreground an element each time the app comes to the foreground, and one at once when it
 *   is there already (`ProcessForeground.events()`).
 */
class AppModel(
    private val environment: AppEnvironment,
    foreground: Flow<Unit>,
) : ViewModel() {
    private val mutableState = MutableStateFlow(AppState())

    /** What the root shows now. */
    val state: StateFlow<AppState> = mutableState.asStateFlow()

    private var configRefresh: Job? = null

    init {
        viewModelScope.launch {
            // The splash screen waits for the state kept on this device, but never long: a cache
            // that cannot be read in time counts as none.
            withTimeoutOrNull(LOCAL_STATE_LIMIT) { environment.remoteConfig.load() }
            followMinimumVersion()
            mutableState.update { it.copy(isReady = true) }
            launch { environment.remoteConfig.current.collect { followMinimumVersion() } }
            foreground.collect { didBecomeActive() }
        }
    }

    /**
     * Asks the server for the remote configuration again (the minimum version, the kill switches,
     * the free window). Returns whether it answered; without an answer the last one stays.
     */
    suspend fun refreshRemoteConfig(): Boolean =
        environment.remoteConfig.refresh { previous -> environment.backend.remoteConfig(previous) }

    /** The app came to the foreground: at launch and after each return from the background. */
    private fun didBecomeActive() {
        // One refresh at a time; a slow network never holds up the rest of the foreground work.
        if (configRefresh?.isActive != true) {
            configRefresh = viewModelScope.launch { refreshRemoteConfig() }
        }
    }

    private fun followMinimumVersion() {
        val requiresUpdate = environment.remoteConfig.requiresUpdate(environment.configuration.appVersion)
        mutableState.update { it.copy(requiresUpdate = requiresUpdate) }
    }

    companion object {
        /** The longest the splash screen waits for the state kept on this device. */
        val LOCAL_STATE_LIMIT = 600.milliseconds

        /** Creates the activity's model over the process's [environment]. */
        fun factory(environment: AppEnvironment, foreground: () -> Flow<Unit>) = viewModelFactory {
            initializer { AppModel(environment, foreground()) }
        }
    }
}
