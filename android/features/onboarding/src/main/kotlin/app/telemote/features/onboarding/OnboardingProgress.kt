package app.telemote.features.onboarding

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What the first-run flow has already shown, so each step appears once. */
@Serializable
data class OnboardingProgress(
    /** The value screen was shown and the user went on. */
    val hasSeenWelcome: Boolean = false,
    /**
     * The local network explainer was shown (and the permission asked), or the step was not needed
     * on this device; discovery started.
     */
    val hasSeenLocalNetworkExplainer: Boolean = false,
    /** Onboarding ended with a paired TV ([OnboardingViewModel.complete]). */
    val isCompleted: Boolean = false,
)

/** Keeps [OnboardingProgress] between launches. Called on the main thread. */
interface OnboardingProgressStore {
    fun load(): OnboardingProgress

    fun save(progress: OnboardingProgress)
}

/**
 * Keeps the progress as JSON under one [SharedPreferences] key. Missing fields read as false, so a
 * record from an older version still loads; a damaged record reads as a fresh start, which only
 * shows the first-run screens again.
 */
class SharedPreferencesOnboardingProgressStore(
    private val preferences: SharedPreferences,
    private val key: String = DEFAULT_KEY,
) : OnboardingProgressStore {
    override fun load(): OnboardingProgress {
        val text = preferences.getString(key, null) ?: return OnboardingProgress()
        return try {
            json.decodeFromString(OnboardingProgress.serializer(), text)
        } catch (damaged: SerializationException) {
            OnboardingProgress()
        } catch (damaged: IllegalArgumentException) {
            OnboardingProgress()
        }
    }

    override fun save(progress: OnboardingProgress) {
        preferences.edit { putString(key, json.encodeToString(OnboardingProgress.serializer(), progress)) }
    }

    companion object {
        const val DEFAULT_KEY = "app.telemote.onboarding.progress"

        /** The preferences file the app keeps the progress in. */
        const val PREFERENCES_NAME = "app.telemote.onboarding"

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}

/** Keeps the progress in memory: tests, previews and UI tests that start fresh. */
class InMemoryOnboardingProgressStore(progress: OnboardingProgress = OnboardingProgress()) : OnboardingProgressStore {
    var progress: OnboardingProgress = progress
        private set

    override fun load(): OnboardingProgress = progress

    override fun save(progress: OnboardingProgress) {
        this.progress = progress
    }
}
