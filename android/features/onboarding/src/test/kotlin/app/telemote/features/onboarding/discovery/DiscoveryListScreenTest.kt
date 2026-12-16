package app.telemote.features.onboarding.discovery

import android.content.Context
import android.content.pm.PackageManager
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.RecordingHaptics
import app.telemote.designsystem.TelemoteTheme
import app.telemote.features.onboarding.FakeDiscovery
import app.telemote.features.onboarding.LocalNetworkPermissionCheck
import app.telemote.features.onboarding.Samples
import app.telemote.features.onboarding.make
import app.telemote.features.onboarding.testDependencies
import app.telemote.l10n.R
import java.util.concurrent.TimeUnit
import kotlin.time.TimeSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The discovery list, the recovery screen and manual IP entry, driven by a fake discovery service. */
@RunWith(RobolectricTestRunner::class)
class DiscoveryListScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val haptics = RecordingHaptics()
    private val store = ViewModelStore()
    private val discovery = FakeDiscovery()
    private val selected = mutableListOf<TVDevice>()
    private val helpRequests = mutableListOf<DiscoveryHelpRequest>()
    private var demoCount = 0
    private var settingsCount = 0
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        store.clear()
    }

    private fun string(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun plural(id: Int, count: Int): String = context.resources.getQuantityString(id, count, count)

    private fun show(isDemoAvailable: Boolean = true): DiscoveryListViewModel {
        val model = store.make(DiscoveryListViewModel::class) {
            DiscoveryListViewModel(testDependencies(discovery, TimeSource.Monotonic, isDemoAvailable = isDemoAvailable))
        }
        compose.setContent {
            TelemoteTheme(darkTheme = false, haptics = haptics) {
                DiscoveryListScreen(
                    viewModel = model,
                    onSelectTV = { selected += it },
                    onNeedHelp = { helpRequests += it },
                    onTryDemo = { demoCount++ },
                    openSettings = { settingsCount++ },
                )
            }
        }
        compose.waitForIdle()
        return model
    }

    private fun send(update: DiscoveryUpdate) {
        compose.runOnIdle { discovery.send(update) }
        compose.waitForIdle()
    }

    private fun title(): String = string(R.string.discovery_searching_title)

    @Test
    fun theSearchStartsWhenTheScreenShowsAndTVsAppearWithBrandAndModel() {
        show()
        compose.onNodeWithTag("discovery.list.title", useUnmergedTree = true).assertTextEquals(title())
        assertEquals(1, discovery.scanCount)

        send(DiscoveryUpdate.Access(LocalNetworkAccess.Granted))
        send(DiscoveryUpdate.Devices(listOf(Samples.samsung, Samples.lg)))

        compose.onNodeWithTag("discovery.list.title", useUnmergedTree = true)
            .assertTextEquals(string(R.string.discovery_found_title))
        compose.onAllNodesWithTag("discovery.list.tv").assertCountEquals(2)
        compose.onNodeWithText("Living Room TV", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Samsung · QN65Q80C", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("LG · OLED55C3", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("discovery.list.searching").assertExists()
        compose.onAllNodesWithText(string(R.string.discovery_hint_confirm_on_tv), useUnmergedTree = true).assertCountEquals(2)
    }

    @Test
    fun tappingATVHandsItToPairing() {
        show()
        send(DiscoveryUpdate.Devices(listOf(Samples.samsung)))

        compose.onNodeWithTag("discovery.list.tv").performClick()
        compose.waitForIdle()
        assertEquals(listOf(Samples.samsung.id), selected.map { it.id })
        assertEquals(listOf(HapticPattern.Selection), haptics.played)
    }

    @Test
    fun aSearchThatEndsEmptyShowsTipsAndSearchesAgain() {
        show()
        compose.runOnIdle { discovery.finishScan() }
        compose.waitForIdle()

        compose.onNodeWithTag("discovery.list.title", useUnmergedTree = true)
            .assertTextEquals(string(R.string.discovery_empty_title))
        compose.onNodeWithTag("discovery.list.tips").assertExists()
        compose.onAllNodesWithTag("discovery.list.manualIP").assertCountEquals(1)

        compose.onNodeWithTag("discovery.list.searchAgain").performClick()
        compose.waitForIdle()
        assertEquals(2, discovery.scanCount)
        compose.onNodeWithTag("discovery.list.title", useUnmergedTree = true).assertTextEquals(title())
    }

    @Test
    fun aSlowSearchMovesManualEntryUp() {
        show()
        compose.onNodeWithTag("discovery.list.manualIP").assertExists()

        // The model's timers run on the main looper.
        shadowOf(Looper.getMainLooper()).idleFor(DiscoveryTimings.standard.slowAfter.inWholeMilliseconds + 100, TimeUnit.MILLISECONDS)
        compose.waitForIdle()
        compose.onNodeWithTag("discovery.list.title", useUnmergedTree = true)
            .assertTextEquals(string(R.string.discovery_slow_title))
        // Promoted: the button, and no second link below.
        compose.onAllNodesWithTag("discovery.list.manualIP").assertCountEquals(1)
    }

    @Test
    fun withoutWiFiTheScreenSaysSoAndOffersANewSearch() {
        show()
        send(DiscoveryUpdate.Network(isAvailable = false))

        compose.onNodeWithTag("discovery.list.title", useUnmergedTree = true)
            .assertTextEquals(string(R.string.discovery_no_network_title))
        compose.onNodeWithTag("discovery.list.searchAgain").assertExists()
    }

    @Test
    fun devicesTheAppCannotControlAreCountedInAFootnote() {
        show()
        send(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
        send(DiscoveryUpdate.Unsupported(listOf(Samples.tv(TVProtocol.SamsungTizen, name = "Old TV", host = "192.168.1.62"))))

        compose.onNodeWithTag("discovery.list.unsupported")
            .assertTextEquals(plural(R.plurals.discovery_unsupported_footnote, 1))
    }

    @Test
    fun helpAndTheDemoTVAreHandedToTheApp() {
        show()
        compose.onNodeWithTag("discovery.list.help").performClick()
        compose.onNodeWithTag("discovery.list.demo").performClick()
        compose.waitForIdle()

        assertEquals(listOf(DiscoveryHelpRequest(DiscoveryHelpRequest.Reason.TvNotFound)), helpRequests)
        assertEquals(1, demoCount)
        assertEquals(listOf(HapticPattern.KeyPress, HapticPattern.KeyPress), haptics.played)
    }

    @Test
    fun withoutTheDemoTVThereIsNoDemoCard() {
        show(isDemoAvailable = false)
        compose.onNodeWithTag("discovery.list.demo").assertDoesNotExist()
    }

    @Test
    fun refusedAccessShowsTheAndroidStepsAndOpensSettings() {
        val model = show()
        send(DiscoveryUpdate.Access(LocalNetworkAccess.Denied))

        compose.onNodeWithTag("discovery.denied.title", useUnmergedTree = true)
            .assertTextEquals(string(R.string.discovery_denied_title))
        compose.onNodeWithText(string(R.string.discovery_android_denied_step_settings), useUnmergedTree = true).assertExists()
        compose.onNodeWithText(string(R.string.discovery_android_denied_step_turn_on), useUnmergedTree = true).assertExists()
        compose.onNodeWithText(string(R.string.discovery_denied_step_return), useUnmergedTree = true).assertExists()
        // The iOS step names the iOS switch: never on Android.
        compose.onNodeWithText(string(R.string.discovery_denied_step_turn_on), useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("discovery.denied.openSettings")
            .assertTextEquals(string(R.string.discovery_android_denied_open_settings))

        compose.onNodeWithTag("discovery.denied.openSettings").performClick()
        compose.waitForIdle()
        assertEquals(1, settingsCount)
        assertEquals(LocalNetworkPermission.Status.InSettings, model.state.value.permission.status)
    }

    @Test
    fun checkAgainChecksAccessAgain() {
        show()
        send(DiscoveryUpdate.Access(LocalNetworkAccess.Denied))
        // Already allowed in Settings: no system dialog, the check starts at once.
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(LocalNetworkPermissionCheck.PERMISSION)

        compose.onNodeWithTag("discovery.denied.checkAgain").performClick()
        compose.waitForIdle()

        assertEquals(2, discovery.scanCount)
        compose.onNodeWithTag("discovery.denied.checkAgain").assertIsNotEnabled()
        compose.onNodeWithText(string(R.string.discovery_denied_checking), useUnmergedTree = true).assertExists()

        send(DiscoveryUpdate.Access(LocalNetworkAccess.Granted))
        compose.onNodeWithTag("discovery.list.title", useUnmergedTree = true).assertTextEquals(title())
    }

    @Test
    fun checkAgainAsksForAccessWhileItIsMissing() {
        show()
        send(DiscoveryUpdate.Access(LocalNetworkAccess.Denied))

        compose.onNodeWithTag("discovery.denied.checkAgain").performClick()
        compose.waitForIdle()
        val request = shadowOf(compose.activity).lastRequestedPermission
        assertEquals(listOf(LocalNetworkPermissionCheck.PERMISSION), request.requestedPermissions.toList())
        // Nothing is checked before the answer.
        assertEquals(1, discovery.scanCount)

        compose.runOnUiThread {
            @Suppress("DEPRECATION")
            compose.activity.onRequestPermissionsResult(
                request.requestCode,
                request.requestedPermissions,
                intArrayOf(PackageManager.PERMISSION_GRANTED),
            )
        }
        compose.waitForIdle()
        assertEquals(2, discovery.scanCount)
    }

    @Test
    fun aTypedAddressThatAnswersHandsTheTVToPairingOnceTheSheetIsGone() {
        val model = show()
        discovery.probeHandler = { ProbeResult.Found(Samples.samsung) }

        compose.onNodeWithTag("discovery.list.manualIP").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("discovery.manual.field").performTextInput("192.168.1.20")
        compose.onNodeWithTag("discovery.manual.connect").performClick()
        compose.waitForIdle()

        assertEquals(listOf("192.168.1.20"), discovery.probedHosts)
        assertEquals(listOf(Samples.samsung.id), selected.map { it.id })
        assertFalse(model.isManualEntryPresented.value)
        compose.onNodeWithTag("discovery.manual.field").assertDoesNotExist()
        assertEquals(listOf(HapticPattern.KeyPress, HapticPattern.FirmPress, HapticPattern.Success), haptics.played)
    }

    @Test
    fun anAddressOutsideTheHomeIsRefusedBeforeAnyCheck() {
        show()
        compose.onNodeWithTag("discovery.list.manualIP").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("discovery.manual.field").performTextInput("8.8.8.8")
        compose.onNodeWithTag("discovery.manual.connect").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("discovery.manual.issue", useUnmergedTree = true)
            .assertTextEquals(string(R.string.discovery_manual_error_not_local))
        assertTrue(discovery.probedHosts.isEmpty())
        assertEquals(HapticPattern.Error, haptics.played.last())
    }

    @Test
    fun anAddressWithoutATVOffersHelp() {
        show()
        compose.onNodeWithTag("discovery.list.manualIP").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("discovery.manual.field").performTextInput("192.168.1.99")
        compose.onNodeWithTag("discovery.manual.connect").performClick()
        compose.waitForIdle()

        compose.onNodeWithText(string(R.string.discovery_manual_not_found, "192.168.1.99"), useUnmergedTree = true)
            .assertExists()
        compose.onNodeWithTag("toast.action", useUnmergedTree = true).performClick()
        compose.waitForIdle()

        assertEquals(
            listOf(DiscoveryHelpRequest(DiscoveryHelpRequest.Reason.AddressNotAnswering)),
            helpRequests,
        )
        compose.onNodeWithTag("discovery.manual.field").assertDoesNotExist()
    }

    @Test
    fun cancelClosesTheSheetWithoutAHandOff() {
        val model = show()
        compose.onNodeWithTag("discovery.list.manualIP").performClick()
        compose.waitForIdle()
        assertTrue(model.isManualEntryPresented.value)

        compose.onNodeWithTag("discovery.manual.cancel").performClick()
        compose.waitForIdle()

        assertFalse(model.isManualEntryPresented.value)
        compose.onNodeWithTag("discovery.manual.field").assertDoesNotExist()
        assertTrue(selected.isEmpty())
        assertTrue(helpRequests.isEmpty())
    }
}
