package app.telemote.features.paywall

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.RecordingHaptics
import app.telemote.designsystem.TelemoteTheme
import app.telemote.entitlements.FreeTimeLeft
import app.telemote.entitlements.LockReason
import app.telemote.entitlements.PurchaseError
import app.telemote.l10n.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class PlanSectionTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val haptics = RecordingHaptics()
    private val calls = mutableListOf<String>()
    private var state by mutableStateOf(PlanSectionState())
    private var enabled by mutableStateOf(true)

    private fun show(initial: PlanSectionState) {
        state = initial
        compose.setContent {
            TelemoteTheme(haptics = haptics) {
                PlanSectionContent(
                    state = state,
                    onSubscribe = { calls += "subscribe" },
                    onManage = { calls += "manage" },
                    onRestore = { calls += "restore" },
                    onDismissMessage = { calls += "dismiss" },
                    enabled = enabled,
                )
            }
        }
    }

    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun withStore(plan: PlanStatus) = PlanSectionState(plan = plan, hasStoreActions = true)

    private fun longDate(instant: Instant, locale: Locale): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale)
            .format(instant.atZone(ZoneId.systemDefault()))

    @Test
    fun withoutAPlanNothingShows() {
        show(PlanSectionState())
        compose.onNodeWithTag(PlanTags.SECTION).assertDoesNotExist()
    }

    @Test
    fun eachPlanShowsItsStatus() {
        show(withStore(PlanStatus.Checking))
        compose.onNodeWithTag(PlanTags.STATUS).assertTextEquals(text(R.string.settings_plan_checking))
        state = withStore(PlanStatus.FreeWindow(FreeTimeLeft.Hours(5)))
        compose.onNodeWithTag(PlanTags.STATUS)
            .assertTextEquals(context.resources.getQuantityString(R.plurals.paywall_banner_hours_left, 5, 5))
        state = withStore(PlanStatus.FreeWindow(null))
        compose.onNodeWithTag(PlanTags.STATUS).assertTextEquals(text(R.string.settings_plan_free_access))
        state = withStore(PlanStatus.Locked(LockReason.FreeWindowEnded))
        compose.onNodeWithTag(PlanTags.STATUS)
            .assertTextEquals(text(R.string.settings_plan_locked_free_window_ended))
        state = withStore(PlanStatus.Locked(LockReason.SubscriptionEnded))
        compose.onNodeWithTag(PlanTags.STATUS)
            .assertTextEquals(text(R.string.settings_plan_locked_subscription_ended))
    }

    @Test
    fun aSubscriptionShowsWhenItRenewsOrEnds() {
        val date = longDate(PERIOD_END, Locale.US)
        show(withStore(PlanStatus.Subscribed(SubscriptionDetails(periodEndsAt = PERIOD_END, willRenew = true))))
        compose.onNodeWithTag(PlanTags.STATUS)
            .assertTextEquals(text(R.string.settings_plan_annual), text(R.string.settings_plan_renews_on, date))
        state = withStore(PlanStatus.Subscribed(SubscriptionDetails(periodEndsAt = PERIOD_END, willRenew = false)))
        compose.onNodeWithTag(PlanTags.STATUS)
            .assertTextEquals(text(R.string.settings_plan_annual), text(R.string.settings_plan_ends_on, date))
        state = withStore(PlanStatus.Subscribed(SubscriptionDetails()))
        compose.onNodeWithTag(PlanTags.STATUS).assertTextEquals(text(R.string.settings_plan_annual))
    }

    @Test
    fun aBillingProblemIsShown() {
        show(
            withStore(
                PlanStatus.Subscribed(
                    SubscriptionDetails(periodEndsAt = PERIOD_END, willRenew = true, hasBillingIssue = true),
                ),
            ),
        )
        compose.onNode(hasText(text(R.string.settings_plan_billing_issue))).assertExists()
    }

    @Test
    fun theStoreActionsShowWhereTheyApply() {
        show(withStore(PlanStatus.FreeWindow(FreeTimeLeft.Hours(5))))
        compose.onNodeWithTag(PlanTags.MANAGE).assertDoesNotExist()
        compose.onNodeWithTag(PlanTags.SUBSCRIBE).performClick()
        compose.onNodeWithTag(PlanTags.RESTORE).assertTextEquals(text(R.string.settings_plan_restore)).performClick()
        state = withStore(PlanStatus.Subscribed(SubscriptionDetails()))
        compose.onNodeWithTag(PlanTags.SUBSCRIBE).assertDoesNotExist()
        compose.onNodeWithTag(PlanTags.RESTORE).assertDoesNotExist()
        compose.onNodeWithTag(PlanTags.MANAGE).performClick()
        assertEquals(listOf("subscribe", "restore", "manage"), calls)
        state = PlanSectionState(plan = PlanStatus.Locked(LockReason.FreeWindowEnded))
        compose.onNodeWithTag(PlanTags.STATUS).assertExists()
        compose.onNodeWithTag(PlanTags.SUBSCRIBE).assertDoesNotExist()
        compose.onNodeWithTag(PlanTags.RESTORE).assertDoesNotExist()
    }

    @Test
    fun restoreWaitsWhileItRunsAndWhileAnAccountActionRuns() {
        show(withStore(PlanStatus.Locked(LockReason.FreeWindowEnded)).copy(isRestoring = true))
        compose.onNodeWithTag(PlanTags.RESTORE).assertTextEquals(text(R.string.settings_plan_restoring))
        compose.onNodeWithTag(PlanTags.RESTORE).assertIsNotEnabled()
        state = withStore(PlanStatus.Locked(LockReason.FreeWindowEnded))
        compose.onNodeWithTag(PlanTags.RESTORE).assertIsEnabled()
        enabled = false
        compose.onNodeWithTag(PlanTags.RESTORE).assertIsNotEnabled()
    }

    @Test
    fun messagesUseGooglePlaysWordsAndCanBeDismissed() {
        show(withStore(PlanStatus.Locked(LockReason.FreeWindowEnded)).copy(message = PlanMessage.NothingToRestore))
        compose.onNode(hasText(text(R.string.paywall_android_restore_nothing_found))).assertExists()
        compose.onNodeWithTag("toast.dismiss", useUnmergedTree = true).performClick()
        assertEquals(listOf("dismiss"), calls)
        state = state.copy(message = PlanMessage.Failed(PurchaseError.Network))
        compose.onNode(hasText(text(R.string.paywall_android_failure_network))).assertExists()
        state = state.copy(message = PlanMessage.Restored)
        compose.onNode(hasText(text(R.string.settings_plan_restored))).assertExists()
        assertTrue(text(R.string.paywall_android_restore_nothing_found).contains("Google"))
    }

    @Test
    fun eachNewMessagePlaysItsHapticOnce() {
        show(withStore(PlanStatus.Locked(LockReason.FreeWindowEnded)))
        compose.waitForIdle()
        state = state.copy(message = PlanMessage.Failed(PurchaseError.Network))
        compose.waitForIdle()
        state = state.copy(message = null)
        compose.waitForIdle()
        state = state.copy(message = PlanMessage.NothingToRestore)
        compose.waitForIdle()
        state = state.copy(message = PlanMessage.Restored)
        compose.waitForIdle()
        assertEquals(listOf(HapticPattern.Error, HapticPattern.Warning, HapticPattern.Success), haptics.played)
    }

    @Test
    @Config(qualifiers = "tr")
    fun datesAreInTheAppLanguage() {
        val date = longDate(PERIOD_END, Locale.forLanguageTag("tr"))
        assertTrue(date, date.contains("Aral"))
        show(withStore(PlanStatus.Subscribed(SubscriptionDetails(periodEndsAt = PERIOD_END, willRenew = true))))
        compose.onNodeWithTag(PlanTags.STATUS)
            .assertTextEquals(text(R.string.settings_plan_annual), text(R.string.settings_plan_renews_on, date))
    }

    @Test
    @Config(qualifiers = "ar")
    fun arabicShowsTheArabicPlan() {
        show(withStore(PlanStatus.FreeWindow(FreeTimeLeft.Minutes(3))))
        val expected = context.resources.getQuantityString(R.plurals.paywall_banner_minutes_left, 3, 3)
        compose.onNodeWithTag(PlanTags.STATUS).assertTextEquals(expected)
        compose.onNodeWithTag(PlanTags.SUBSCRIBE).assertTextEquals(text(R.string.settings_plan_subscribe))
    }

    private companion object {
        val PERIOD_END: Instant = Instant.ofEpochSecond(1_830_000_000)
    }
}
