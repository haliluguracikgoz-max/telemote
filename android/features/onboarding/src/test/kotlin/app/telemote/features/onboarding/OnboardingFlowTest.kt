package app.telemote.features.onboarding

import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import app.telemote.designsystem.RecordingHaptics
import app.telemote.designsystem.TelemoteTheme
import app.telemote.features.onboarding.discovery.DiscoveryListViewModel
import app.telemote.features.onboarding.discovery.DiscoveryUpdate
import app.telemote.features.onboarding.discovery.LocalNetworkAccess
import kotlin.time.TimeSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The first run on Android 17, where the app must ask for local network access. */
@RunWith(RobolectricTestRunner::class)
class OnboardingFlowTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val store = ViewModelStore()
    private val discovery = FakeDiscovery()
    private val dependencies = testDependencies(discovery, TimeSource.Monotonic)
    private var isSignedIn = false
    private val answers = mutableListOf<Boolean>()

    @After
    fun tearDown() {
        store.clear()
    }

    private fun show(progress: OnboardingProgress = OnboardingProgress()): OnboardingViewModel {
        val onboarding = store.make(OnboardingViewModel::class) {
            OnboardingViewModel(
                store = InMemoryOnboardingProgressStore(progress),
                discovery = dependencies,
                isSignedIn = { isSignedIn },
                analyticsConsent = AnalyticsConsentPrompt(isNeeded = { answers.isEmpty() }, record = { answers += it }),
                needsLocalNetworkRequest = { LocalNetworkPermissionCheck.needsRequest(RuntimeEnvironment.getApplication()) },
            )
        }
        val list = store.make(DiscoveryListViewModel::class) { DiscoveryListViewModel(dependencies) }
        compose.setContent {
            TelemoteTheme(darkTheme = false, haptics = RecordingHaptics()) {
                OnboardingFlow(
                    viewModel = onboarding,
                    discovery = list,
                    onSelectTV = {},
                    onNeedHelp = {},
                    onTryDemo = {},
                    openSettings = {},
                ) {
                    Box(Modifier.testTag("signIn"))
                }
            }
        }
        compose.waitForIdle()
        return onboarding
    }

    @Test
    fun aFirstRunGoesFromTheValueScreenThroughTheRequestToTheList() {
        val onboarding = show()

        compose.onNodeWithTag("onboarding.welcome.continue").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("signIn").assertExists()
        assertEquals(0, discovery.scanCount)

        isSignedIn = true
        compose.runOnIdle { onboarding.signInCompleted() }
        compose.waitForIdle()
        compose.onNodeWithTag("onboarding.analytics.allow").performClick()
        compose.waitForIdle()
        assertEquals(listOf(true), answers)

        compose.onNodeWithTag("onboarding.permission.continue").performClick()
        compose.waitForIdle()
        val request = shadowOf(compose.activity).lastRequestedPermission
        assertEquals(listOf(LocalNetworkPermissionCheck.PERMISSION), request.requestedPermissions.toList())
        assertEquals(OnboardingStep.LocalNetwork, onboarding.step.value)

        // Refused in the dialog: the list comes anyway, and shows the recovery screen once discovery
        // reports the refusal.
        compose.runOnUiThread {
            @Suppress("DEPRECATION")
            compose.activity.onRequestPermissionsResult(
                request.requestCode,
                request.requestedPermissions,
                intArrayOf(PackageManager.PERMISSION_DENIED),
            )
        }
        compose.waitForIdle()
        assertEquals(OnboardingStep.Discovery, onboarding.step.value)
        assertTrue(onboarding.currentProgress.hasSeenLocalNetworkExplainer)
        assertEquals(1, discovery.scanCount)

        compose.runOnIdle { discovery.send(DiscoveryUpdate.Access(LocalNetworkAccess.Denied)) }
        compose.waitForIdle()
        compose.onNodeWithTag("discovery.denied.title", useUnmergedTree = true).assertExists()
    }

    @Test
    fun withAccessAlreadyAllowedTheExplainerIsSkipped() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(LocalNetworkPermissionCheck.PERMISSION)
        isSignedIn = true
        answers += false
        val onboarding = show(OnboardingProgress(hasSeenWelcome = true))

        assertEquals(OnboardingStep.Discovery, onboarding.step.value)
        compose.onNodeWithTag("onboarding.permission.continue").assertDoesNotExist()
        compose.onNodeWithTag("discovery.list.title", useUnmergedTree = true).assertExists()
        assertEquals(1, discovery.scanCount)
    }

    @Test
    fun theCheckFollowsTheAndroidVersion() {
        val context = RuntimeEnvironment.getApplication()
        assertTrue(LocalNetworkPermissionCheck.isRequired(sdkInt = 37))
        assertEquals(false, LocalNetworkPermissionCheck.isRequired(sdkInt = 36))
        assertEquals(false, LocalNetworkPermissionCheck.needsRequest(context, sdkInt = 36))
        assertTrue(LocalNetworkPermissionCheck.needsRequest(context, sdkInt = 37))
        shadowOf(context).grantPermissions(LocalNetworkPermissionCheck.PERMISSION)
        assertEquals(false, LocalNetworkPermissionCheck.needsRequest(context, sdkInt = 37))
    }
}
