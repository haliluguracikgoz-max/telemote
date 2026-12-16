package app.telemote.analytics

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The answer to "Share usage and diagnostics" (ADR 0004): asked once during onboarding, off until the
 * user agrees, changed later with the Settings switch. Nothing is recorded or sent before a yes.
 * [UsageAnalytics] owns it and acts on a change.
 */
class UsageSharingConsent(private val store: UsageSharingChoiceStoring) {
    enum class Answer(val rawValue: String) {
        Shared("shared"),
        Declined("declined"),
        ;

        companion object {
            /** The answer [rawValue] names; null for anything else. */
            fun fromRawValue(rawValue: String?): Answer? = entries.firstOrNull { it.rawValue == rawValue }
        }
    }

    private val mutableAnswer = MutableStateFlow(store.load())

    /** null until the user answers. */
    val answer: StateFlow<Answer?> = mutableAnswer.asStateFlow()

    /** True only after a yes. */
    val isSharing: Boolean get() = answer.value == Answer.Shared

    /**
     * Stores the answer. Only [UsageAnalytics.setSharing] calls it, so that turning sharing off also
     * deletes what waits to be sent.
     */
    internal fun record(isOn: Boolean) {
        val answer = if (isOn) Answer.Shared else Answer.Declined
        mutableAnswer.value = answer
        store.save(answer)
    }
}

/** Keeps the usage-sharing answer on this device; it never goes to our backend. */
interface UsageSharingChoiceStoring {
    fun load(): UsageSharingConsent.Answer?

    fun save(answer: UsageSharingConsent.Answer)
}

/**
 * Keeps the answer under one [SharedPreferences] key as its raw value; a missing or unknown value
 * reads as no answer.
 */
class SharedPreferencesUsageSharingChoiceStore(
    private val preferences: SharedPreferences,
    private val key: String = DEFAULT_KEY,
) : UsageSharingChoiceStoring {
    override fun load(): UsageSharingConsent.Answer? =
        UsageSharingConsent.Answer.fromRawValue(preferences.getString(key, null))

    override fun save(answer: UsageSharingConsent.Answer) {
        preferences.edit { putString(key, answer.rawValue) }
    }

    companion object {
        const val DEFAULT_KEY: String = "app.telemote.usageSharing.answer"

        /** The preferences file the app keeps the answer in. */
        const val PREFERENCES_NAME: String = "app.telemote.usageSharing"
    }
}

/** Keeps the answer in memory: tests and launches that start fresh. */
class InMemoryUsageSharingChoiceStore(private var answer: UsageSharingConsent.Answer? = null) :
    UsageSharingChoiceStoring {
    override fun load(): UsageSharingConsent.Answer? = answer

    override fun save(answer: UsageSharingConsent.Answer) {
        this.answer = answer
    }
}
