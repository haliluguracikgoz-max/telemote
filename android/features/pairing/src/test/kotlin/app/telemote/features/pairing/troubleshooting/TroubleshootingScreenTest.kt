package app.telemote.features.pairing.troubleshooting

import android.content.Context
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.core.testing.Suspension
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.RecordingHaptics
import app.telemote.designsystem.TelemoteTheme
import app.telemote.features.pairing.TVBrandFamily
import app.telemote.features.pairing.troubleshooting.TroubleshootingContext.EntryPoint
import app.telemote.l10n.R
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class TroubleshootingScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val haptics = RecordingHaptics()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun string(id: Int): String = context.getString(id)

    private fun show(
        troubleshootingContext: TroubleshootingContext,
        hasLocalNetworkPermission: Boolean = true,
        test: suspend (TroubleshootingTopic) -> TroubleshootingTestResult = { TroubleshootingTestResult.Passed },
        openSettings: () -> Unit = {},
        onDone: () -> Unit = {},
        onPairAgain: (() -> Unit)? = null,
    ): TroubleshootingModel {
        val model = TroubleshootingModel(troubleshootingContext, test, scope, hasLocalNetworkPermission)
        compose.setContent {
            TelemoteTheme(haptics = haptics) {
                TroubleshootingScreen(
                    model = model,
                    openSettings = openSettings,
                    onDone = onDone,
                    onPairAgain = onPairAgain,
                )
            }
        }
        compose.waitForIdle()
        return model
    }

    @Test
    fun discoveryStartsWithTheNearbyDevicesPermissionAndItsAndroidSteps() {
        var settings = 0
        show(TroubleshootingContext(EntryPoint.Discovery), openSettings = { settings++ })

        compose.onNodeWithText(string(R.string.troubleshooting_intro_discovery)).assertExists()
        compose.onNodeWithTag("troubleshooting.item.localNetwork").assertExists()
        compose.onNodeWithText(string(R.string.troubleshooting_android_local_network_step)).assertExists()
        // The iOS wording never appears on Android.
        compose.onNodeWithText(string(R.string.troubleshooting_local_network_step)).assertDoesNotExist()
        // The other items start closed.
        compose.onNodeWithText(string(R.string.troubleshooting_same_network_body)).assertDoesNotExist()

        compose.onNodeWithTag("troubleshooting.action.localNetwork")
            .assertTextEquals(string(R.string.troubleshooting_android_action_open_settings))
            .performScrollTo()
            .performClick()
        assertEquals(1, settings)
        assertEquals(listOf(HapticPattern.FirmPress), haptics.played)
    }

    @Test
    fun withoutTheLocalNetworkPermissionThatItemIsNotListed() {
        show(TroubleshootingContext(EntryPoint.Discovery), hasLocalNetworkPermission = false)
        compose.onNodeWithTag("troubleshooting.item.localNetwork").assertDoesNotExist()
        // The same network check comes first and is open, with the Android phone step.
        compose.onNodeWithText(string(R.string.troubleshooting_android_same_network_step_phone)).assertExists()
        compose.onNodeWithText(string(R.string.troubleshooting_same_network_step_phone)).assertDoesNotExist()
    }

    @Test
    fun testAgainShowsItsProgressThenTheResultAndDoneCloses() {
        val release = Suspension()
        var done = 0
        show(
            TroubleshootingContext(EntryPoint.Remote, TVProtocol.LgWebOs, TVError.Unreachable),
            test = {
                release.await()
                TroubleshootingTestResult.Passed
            },
            onDone = { done++ },
        )
        compose.onNodeWithTag("troubleshooting.testAgain.restartTV").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("troubleshooting.status").assertTextEquals(string(R.string.troubleshooting_status_testing))

        release.resume()
        compose.waitForIdle()
        compose.onNodeWithTag("troubleshooting.status").assertTextEquals(string(R.string.troubleshooting_status_passed))
        compose.onNodeWithTag("troubleshooting.resolved").assertExists()
        assertEquals(listOf(HapticPattern.KeyPress, HapticPattern.Success), haptics.played)

        compose.onNodeWithTag("toast.action").performScrollTo().performClick()
        assertEquals(1, done)
        compose.onNodeWithTag("troubleshooting.done").performClick()
        assertEquals(2, done)
    }

    @Test
    fun rokuLimitedModeLeadsWithTheRokuStepsAndAFailedCheckIsRead() {
        show(
            TroubleshootingContext(EntryPoint.Remote, TVProtocol.RokuEcp, TVError.LimitedMode),
            test = { TroubleshootingTestResult.Failed(TVError.LimitedMode) },
        )
        compose.onNodeWithText(string(R.string.troubleshooting_suggested)).assertExists()
        compose.onNodeWithTag("troubleshooting.rokuGuide").assertExists()
        compose.onNodeWithText(string(R.string.troubleshooting_roku_permissive)).assertExists()

        compose.onNodeWithTag("troubleshooting.testAgain.tvSettings").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("troubleshooting.status")
            .assertTextEquals(string(R.string.troubleshooting_status_failed))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        compose.onNodeWithTag("troubleshooting.resolved").assertDoesNotExist()
        assertEquals(listOf(HapticPattern.KeyPress, HapticPattern.Warning), haptics.played)
    }

    @Test
    fun openingAnItemMakesItTheOneTestedOnReturn() {
        val model = show(TroubleshootingContext(EntryPoint.Remote, TVProtocol.LgWebOs, TVError.Unreachable))
        compose.onNodeWithText(string(R.string.troubleshooting_android_vpn_step)).assertDoesNotExist()

        compose.onNodeWithTag("troubleshooting.item.vpn").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(TroubleshootingTopic.Vpn, model.focusedTopic)
        compose.onNodeWithText(string(R.string.troubleshooting_android_vpn_step)).assertExists()
        compose.onNodeWithText(string(R.string.troubleshooting_vpn_step)).assertDoesNotExist()

        compose.onNodeWithTag("troubleshooting.item.vpn").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(string(R.string.troubleshooting_android_vpn_step)).assertDoesNotExist()
        assertEquals(listOf(HapticPattern.Selection, HapticPattern.Selection), haptics.played)
    }

    @Test
    fun pairAgainAppearsWithItsHandler() {
        var pairAgain = 0
        show(
            TroubleshootingContext(EntryPoint.Remote, TVProtocol.LgWebOs, TVError.Unauthorized),
            onPairAgain = { pairAgain++ },
        )
        compose.onNodeWithTag("troubleshooting.action.pairAgain")
            .assertTextEquals(string(R.string.troubleshooting_action_pair_again))
            .performScrollTo()
            .performClick()
        assertEquals(1, pairAgain)
    }

    @Test
    fun withoutItsHandlerPairAgainHasNoButton() {
        show(TroubleshootingContext(EntryPoint.Remote, TVProtocol.LgWebOs, TVError.Unauthorized))
        compose.onNodeWithTag("troubleshooting.item.pairAgain").assertExists()
        compose.onNodeWithTag("troubleshooting.action.pairAgain").assertDoesNotExist()
    }

    @Test
    fun anUnknownBrandListsEveryBrandUnderItsName() {
        show(TroubleshootingContext(EntryPoint.Discovery))
        compose.onNodeWithTag("troubleshooting.item.tvSettings").performScrollTo().performClick()
        compose.waitForIdle()
        for (brand in TVBrandFamily.entries) {
            compose.onNodeWithText(string(brand.heading)).assertExists()
        }
        compose.onNodeWithText(string(R.string.troubleshooting_tv_settings_samsung_access_notification)).assertExists()
    }

    @Test
    @Config(qualifiers = "ar")
    fun arabicNumbersTheStepsInItsOwnDigits() {
        assertEquals("ar", context.resources.configuration.locales[0].language)
        show(TroubleshootingContext(EntryPoint.Remote, TVProtocol.RokuEcp, TVError.LimitedMode))
        val one = NumberFormat.getIntegerInstance(Locale.forLanguageTag("ar")).format(1)
        compose.onNode(hasText(one) and hasText(string(R.string.troubleshooting_roku_step_home))).assertExists()
        compose.onNodeWithText(string(R.string.troubleshooting_intro_remote)).assertExists()
    }

    @Test
    @Config(qualifiers = "tr")
    fun turkishShowsTheAndroidPermissionSteps() {
        assertEquals("tr", context.resources.configuration.locales[0].language)
        show(TroubleshootingContext(EntryPoint.Discovery))
        compose.onNodeWithText(string(R.string.troubleshooting_android_local_network_step)).assertExists()
        compose.onNodeWithTag("troubleshooting.action.localNetwork")
            .assertTextEquals(string(R.string.troubleshooting_android_action_open_settings))
        assertTrue(string(R.string.troubleshooting_android_local_network_step).contains("Yakındaki cihazlar"))
    }
}
