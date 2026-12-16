package app.telemote.features.onboarding

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Port of the iOS suite "Onboarding progress store". */
@RunWith(RobolectricTestRunner::class)
class OnboardingProgressStoreTest {
    private val preferences: SharedPreferences =
        RuntimeEnvironment.getApplication().getSharedPreferences("onboarding-tests", Context.MODE_PRIVATE)

    @Test
    fun theMemoryStoreKeepsTheLastSave() {
        val store = InMemoryOnboardingProgressStore()
        assertEquals(OnboardingProgress(), store.load())
        val progress = OnboardingProgress(hasSeenWelcome = true)
        store.save(progress)
        assertEquals(progress, store.load())
    }

    @Test
    fun preferencesKeepTheProgressAcrossLaunches() {
        val first = SharedPreferencesOnboardingProgressStore(preferences)
        assertEquals(OnboardingProgress(), first.load())
        val progress = OnboardingProgress(hasSeenWelcome = true, hasSeenLocalNetworkExplainer = true)
        first.save(progress)

        val relaunched = SharedPreferencesOnboardingProgressStore(preferences)
        assertEquals(progress, relaunched.load())
        assertNotNull(preferences.getString(SharedPreferencesOnboardingProgressStore.DEFAULT_KEY, null))
    }

    @Test
    fun storesWithDifferentKeysAreSeparate() {
        val one = SharedPreferencesOnboardingProgressStore(preferences, key = "one")
        val other = SharedPreferencesOnboardingProgressStore(preferences, key = "other")
        one.save(OnboardingProgress(isCompleted = true))
        assertEquals(OnboardingProgress(), other.load())
        assertTrue(one.load().isCompleted)
    }

    @Test
    fun aDamagedRecordStartsFresh() {
        for (damaged in listOf("not json", "[]", "{\"hasSeenWelcome\":\"yes\"}", "")) {
            preferences.edit { putString(SharedPreferencesOnboardingProgressStore.DEFAULT_KEY, damaged) }
            assertEquals(damaged, OnboardingProgress(), SharedPreferencesOnboardingProgressStore(preferences).load())
        }
    }

    @Test
    fun missingFieldsReadAsNotSeen() {
        val json = Json { ignoreUnknownKeys = true }
        assertEquals(OnboardingProgress(), json.decodeFromString(OnboardingProgress.serializer(), "{}"))
        assertEquals(
            OnboardingProgress(hasSeenWelcome = true),
            json.decodeFromString(OnboardingProgress.serializer(), """{"hasSeenWelcome":true}"""),
        )
    }

    @Test
    fun aRecordFromANewerVersionStillLoads() {
        preferences.edit {
            putString(SharedPreferencesOnboardingProgressStore.DEFAULT_KEY, """{"hasSeenWelcome":true,"somethingNew":1}""")
        }
        assertEquals(OnboardingProgress(hasSeenWelcome = true), SharedPreferencesOnboardingProgressStore(preferences).load())
    }

    @Test
    fun encodingRoundTrips() {
        val store = SharedPreferencesOnboardingProgressStore(preferences, key = "round-trip")
        val progress = OnboardingProgress(hasSeenWelcome = true, hasSeenLocalNetworkExplainer = false, isCompleted = true)
        store.save(progress)
        assertEquals(progress, store.load())
    }
}
