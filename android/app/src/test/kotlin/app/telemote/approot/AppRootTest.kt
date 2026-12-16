package app.telemote.approot

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.telemote.core.SavedDevices
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.features.onboarding.InMemoryOnboardingProgressStore
import app.telemote.features.onboarding.OnboardingProgress
import app.telemote.protocols.demotv.DemoTvController
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The root screen around the features: the remote's top bar, Settings and the add-a-TV list. */
@RunWith(RobolectricTestRunner::class)
class AppRootTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val demo: TVDevice = DemoTvController.makeDevice("Demo TV")
    private val samsung = TVDevice(tvProtocol = TVProtocol.SamsungTizen, name = "Living room", host = "192.168.1.20")
    private val environments = mutableListOf<AppEnvironment>()
    private val models = mutableListOf<AppModel>()

    @After
    fun tearDown() {
        models.forEach { it.viewModelScope.cancel() }
        environments.forEach { it.scope.cancel() }
    }

    @Test
    fun theGearOpensSettingsOverTheRemote() {
        val model = show(saved = SavedDevices(listOf(demo), lastUsedId = demo.id))
        compose.onNodeWithTag(AppTags.TV_MENU).assertIsDisplayed()

        compose.onNodeWithTag(AppTags.SETTINGS).performClick()
        compose.waitForIdle()

        assertTrue(model.state.value.isSettingsPresented)
        compose.onNodeWithTag("settings.back").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(AppRoute.Remote(demo), model.state.value.screen)
        compose.onNodeWithTag(AppTags.SETTINGS).assertIsDisplayed()
    }

    @Test
    fun theTvMenuAddsATvAndTheListCanBeClosed() {
        val model = show(saved = SavedDevices(listOf(samsung, demo), lastUsedId = demo.id))

        compose.onNodeWithTag(AppTags.TV_MENU).performClick()
        compose.onNodeWithTag(AppTags.TV_MENU_ADD).assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(AppRoute.Setup, model.state.value.screen)

        compose.onNodeWithTag(AppTags.SETUP_CANCEL).assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(AppRoute.Remote(demo), model.state.value.screen)
    }

    /** Shows the app of a signed-in user who finished the first run and saved [saved]. */
    private fun show(saved: SavedDevices): AppModel {
        val environment = testEnvironment(
            context,
            backend = offlineBackend(storedSession()),
            onboardingProgress = InMemoryOnboardingProgressStore(OnboardingProgress(isCompleted = true)),
            tvs = TestTVs(saved = saved),
        ).also(environments::add)
        val model = AppModel(environment).also(models::add)
        compose.setContent { AppRoot(model, environment) }
        compose.waitUntil(WAIT_MILLISECONDS) { model.state.value.isReady && model.state.value.isAccountReady }
        compose.waitForIdle()
        return model
    }

    private companion object {
        const val WAIT_MILLISECONDS = 5_000L
    }
}
