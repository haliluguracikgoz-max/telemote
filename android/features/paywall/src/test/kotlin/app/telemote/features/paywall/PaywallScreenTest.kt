package app.telemote.features.paywall

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.RecordingHaptics
import app.telemote.designsystem.TelemoteTheme
import app.telemote.entitlements.LockReason
import app.telemote.entitlements.PaywallModel
import app.telemote.entitlements.PlaySubscriptions
import app.telemote.entitlements.PurchaseError
import app.telemote.entitlements.SubscriptionOffer
import app.telemote.l10n.R
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class PaywallScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val haptics = RecordingHaptics()
    private val calls = mutableListOf<String>()

    private val links = PaywallLinks(
        terms = "https://www.telemote.help/terms",
        privacy = "https://www.telemote.help/privacy",
        support = "mailto:support@example.com",
    )
    private val locked = PaywallPresentation.Locked(
        reason = LockReason.FreeWindowEnded,
        signOut = { calls += "signOut" },
        deleteAccount = { calls += "deleteAccount" },
    )
    private val dismissible = PaywallPresentation.Dismissible(close = { calls += "close" })

    private fun offer(title: String? = "Telemote Premium", price: String = "$3.99") = SubscriptionOffer(
        id = PlaySubscriptions.PACKAGE_ID,
        productId = PlaySubscriptions.PRODUCT_ID,
        title = title,
        localizedPrice = price,
        price = BigDecimal("3.99"),
        currencyCode = "USD",
    )

    private fun show(
        state: PaywallModel.State,
        presentation: PaywallPresentation = locked,
        links: PaywallLinks = this.links,
        fontScale: Float? = null,
    ) {
        compose.setContent {
            TelemoteTheme(haptics = haptics) {
                val content = @Composable {
                    PaywallContent(
                        state = state,
                        presentation = presentation,
                        links = links,
                        onSubscribe = { calls += "subscribe" },
                        onRestore = { calls += "restore" },
                        onRetry = { calls += "retry" },
                    )
                }
                if (fontScale == null) {
                    content()
                } else {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) { content() }
                }
            }
        }
    }

    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun offerState(phase: PaywallModel.Phase = PaywallModel.Phase.Offer) =
        PaywallModel.State(phase = phase, offer = offer())

    @Test
    fun theHardPaywallKeepsSignOutDeletionAndTheLegalLinksReachable() {
        show(offerState())
        compose.onNodeWithTag(PaywallTags.CLOSE).assertDoesNotExist()
        compose.onNodeWithTag(PaywallTags.TITLE).assertTextEquals(text(R.string.paywall_header_free_window_ended_title))
        compose.onNodeWithTag(PaywallTags.TERMS).assertExists()
        compose.onNodeWithTag(PaywallTags.PRIVACY).assertExists()
        compose.onNodeWithTag(PaywallTags.SUPPORT).performScrollTo().assertIsEnabled()
        compose.onNodeWithTag(PaywallTags.SIGN_OUT).performScrollTo().performClick()
        compose.onNodeWithTag(PaywallTags.DELETE_ACCOUNT).performScrollTo().performClick()
        assertEquals(listOf("signOut", "deleteAccount"), calls)
    }

    @Test
    fun anEndedSubscriptionSaysSo() {
        show(offerState(), presentation = locked.copy(reason = LockReason.SubscriptionEnded))
        compose.onNodeWithTag(PaywallTags.TITLE)
            .assertTextEquals(text(R.string.paywall_header_subscription_ended_title))
    }

    @Test
    fun thePriceComesFromGooglePlayWithGooglePlaysTerms() {
        show(offerState())
        compose.onNodeWithTag(PaywallTags.OFFER_NAME).assertTextEquals("Telemote Premium")
        compose.onNodeWithTag(PaywallTags.PRICE).assertTextEquals(text(R.string.paywall_offer_price_per_year, "$3.99"))
        compose.onNodeWithTag(PaywallTags.RENEWAL_TERMS)
            .assertTextEquals(text(R.string.paywall_android_offer_renewal_terms))
        assertTrue(text(R.string.paywall_android_offer_renewal_terms).contains("Google Play"))
        compose.onAllNodes(hasText("App Store", substring = true)).fetchSemanticsNodes().let {
            assertEquals("App Store wording on Android", 0, it.size)
        }
    }

    @Test
    fun withoutAStoreTitleTheOfferHasThePaywallsName() {
        show(PaywallModel.State(phase = PaywallModel.Phase.Offer, offer = offer(title = null)))
        compose.onNodeWithTag(PaywallTags.OFFER_NAME).assertTextEquals(text(R.string.paywall_offer_default_name))
    }

    @Test
    fun whileThePriceLoadsSubscribeWaits() {
        show(PaywallModel.State())
        compose.onNodeWithTag(PaywallTags.PRICE_LOADING).assertExists()
        compose.onNodeWithTag(PaywallTags.PRICE).assertDoesNotExist()
        compose.onNodeWithTag(PaywallTags.SUBSCRIBE).assertIsNotEnabled()
        compose.onNodeWithTag(PaywallTags.RESTORE).assertIsEnabled()
    }

    @Test
    fun aFailedLoadExplainsAndOffersToTryAgain() {
        val failure = PaywallModel.Failure.OfferUnavailable(PurchaseError.Unavailable)
        show(PaywallModel.State(phase = PaywallModel.Phase.Failed(failure)))
        compose.onNodeWithTag(PaywallTags.MESSAGE, useUnmergedTree = true).assertExists()
        compose.onNode(hasText(text(R.string.paywall_failure_unavailable))).assertExists()
        compose.onNodeWithTag(PaywallTags.SUBSCRIBE).assertIsNotEnabled()
        compose.onNodeWithTag("toast.action", useUnmergedTree = true).performClick()
        assertEquals(listOf("retry"), calls)
    }

    @Test
    fun storeFailuresUseGooglePlaysWords() {
        var state by mutableStateOf(offerState())
        compose.setContent {
            TelemoteTheme(haptics = haptics) {
                PaywallContent(state, locked, links, onSubscribe = {}, onRestore = {}, onRetry = {})
            }
        }
        val cases = mapOf(
            PaywallModel.Failure.Purchase(PurchaseError.Network) to R.string.paywall_android_failure_network,
            PaywallModel.Failure.Purchase(PurchaseError.PaymentFailed) to
                R.string.paywall_android_failure_payment_failed,
            PaywallModel.Failure.Restore(PurchaseError.OwnedByAnotherAccount) to
                R.string.paywall_android_failure_owned_by_another_account,
            PaywallModel.Failure.Restore(PurchaseError.StoreProblem) to R.string.paywall_android_failure_store_problem,
            PaywallModel.Failure.Purchase(PurchaseError.NotAllowed) to R.string.paywall_android_failure_not_allowed,
            PaywallModel.Failure.NothingToRestore to R.string.paywall_android_restore_nothing_found,
        )
        for ((failure, message) in cases) {
            state = offerState(PaywallModel.Phase.Failed(failure))
            compose.waitForIdle()
            compose.onNode(hasText(text(message))).assertExists()
            compose.onNodeWithTag("toast.action", useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun aPendingPurchaseExplainsTheWait() {
        show(offerState(PaywallModel.Phase.Pending))
        compose.onNodeWithTag(PaywallTags.PENDING).assertExists()
        compose.onNode(hasText(text(R.string.paywall_android_pending_title))).assertExists()
        compose.onNode(hasText(text(R.string.paywall_android_pending_body))).assertExists()
    }

    @Test
    fun subscribeAndRestoreReachTheModel() {
        show(offerState())
        compose.onNodeWithTag(PaywallTags.SUBSCRIBE).performClick()
        compose.onNodeWithTag(PaywallTags.RESTORE).performClick()
        assertEquals(listOf("subscribe", "restore"), calls)
        assertEquals(listOf(HapticPattern.FirmPress, HapticPattern.KeyPress), haptics.played)
    }

    @Test
    fun whilePurchasingNothingElseCanBeTapped() {
        show(offerState(PaywallModel.Phase.Purchasing), presentation = dismissible)
        compose.onNodeWithTag(PaywallTags.SUBSCRIBE).assertIsNotEnabled()
        compose.onNode(hasText(text(R.string.paywall_progress_purchasing))).assertExists()
        compose.onNodeWithTag(PaywallTags.RESTORE).assertIsNotEnabled()
        compose.onNodeWithTag(PaywallTags.TERMS).assertIsNotEnabled()
        compose.onNodeWithTag(PaywallTags.CLOSE).assertIsNotEnabled()
    }

    @Test
    fun whileRestoringTheHardPaywallKeepsAccountActionsWaiting() {
        show(offerState(PaywallModel.Phase.Restoring))
        compose.onNodeWithTag(PaywallTags.RESTORE).assertTextEquals(text(R.string.paywall_progress_restoring))
        compose.onNodeWithTag(PaywallTags.RESTORE).assertIsNotEnabled()
        compose.onNodeWithTag(PaywallTags.SIGN_OUT).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag(PaywallTags.DELETE_ACCOUNT).performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun theOpenedPaywallClosesWithALabelledButton() {
        show(offerState(), presentation = dismissible)
        compose.onNodeWithTag(PaywallTags.TITLE).assertTextEquals(text(R.string.paywall_header_free_window_title))
        compose.onNodeWithTag(PaywallTags.SIGN_OUT).assertDoesNotExist()
        compose.onNodeWithTag(PaywallTags.CLOSE)
            .assertContentDescriptionEquals(text(R.string.paywall_action_close))
            .performClick()
        assertEquals(listOf("close"), calls)
        assertEquals(listOf(HapticPattern.KeyPress), haptics.played)
    }

    @Test
    fun afterAPurchaseTheOpenedPaywallContinues() {
        show(offerState(PaywallModel.Phase.Succeeded(PaywallModel.Success.Purchased)), presentation = dismissible)
        compose.onNodeWithTag(PaywallTags.TITLE).assertTextEquals(text(R.string.paywall_success_purchased_title))
        compose.onNodeWithTag(PaywallTags.VALUES).assertDoesNotExist()
        compose.onNodeWithTag(PaywallTags.SUBSCRIBE).assertDoesNotExist()
        compose.onNodeWithTag(PaywallTags.TERMS).performScrollTo().assertExists()
        compose.onNodeWithTag(PaywallTags.PROCEED).performClick()
        assertEquals(listOf("close"), calls)
    }

    @Test
    fun afterARestoreTheHardPaywallWaitsForTheAppToUnlock() {
        show(offerState(PaywallModel.Phase.Succeeded(PaywallModel.Success.Restored)))
        compose.onNodeWithTag(PaywallTags.TITLE).assertTextEquals(text(R.string.paywall_success_restored_title))
        compose.onNodeWithTag(PaywallTags.SUBSCRIBE).assertDoesNotExist()
        compose.onNodeWithTag(PaywallTags.PROCEED).assertDoesNotExist()
        compose.onNodeWithTag(PaywallTags.RESTORE).assertDoesNotExist()
        compose.onNodeWithTag(PaywallTags.SIGN_OUT).performScrollTo().assertIsEnabled()
    }

    @Test
    fun missingLinksAreHidden() {
        show(offerState(), links = PaywallLinks())
        compose.onNodeWithTag(PaywallTags.TERMS).assertDoesNotExist()
        compose.onNodeWithTag(PaywallTags.PRIVACY).assertDoesNotExist()
        compose.onNodeWithTag(PaywallTags.SUPPORT).assertDoesNotExist()
        compose.onNodeWithTag(PaywallTags.SUBSCRIBE).assertIsEnabled()
    }

    @Test
    fun eachOutcomePlaysItsHapticOnce() {
        var state by mutableStateOf(offerState())
        compose.setContent {
            TelemoteTheme(haptics = haptics) {
                PaywallContent(state, dismissible, links, onSubscribe = {}, onRestore = {}, onRetry = {})
            }
        }
        compose.waitForIdle()
        assertEquals(emptyList<HapticPattern>(), haptics.played)
        state = offerState(PaywallModel.Phase.Purchasing)
        compose.waitForIdle()
        state = offerState(PaywallModel.Phase.Failed(PaywallModel.Failure.Purchase(PurchaseError.Network)))
        compose.waitForIdle()
        state = offerState(PaywallModel.Phase.Failed(PaywallModel.Failure.NothingToRestore))
        compose.waitForIdle()
        state = offerState(PaywallModel.Phase.Pending)
        compose.waitForIdle()
        state = offerState(PaywallModel.Phase.Succeeded(PaywallModel.Success.Purchased))
        compose.waitForIdle()
        assertEquals(
            listOf(HapticPattern.Error, HapticPattern.Warning, HapticPattern.Warning, HapticPattern.Success),
            haptics.played,
        )
    }

    @Test
    fun onAPhoneThePurchaseSectionStaysPinnedBelowTheRest() {
        show(offerState())
        compose.onNodeWithTag(PaywallTags.SUBSCRIBE).assertExists()
        compose.onNode(hasTestTag(PaywallTags.SUBSCRIBE) and hasAnyAncestor(hasScrollAction())).assertDoesNotExist()
        compose.onNode(hasTestTag(PaywallTags.SIGN_OUT) and hasAnyAncestor(hasScrollAction())).assertExists()
    }

    @Test
    fun atTheLargestFontSizesThePurchaseSectionScrollsWithTheRest() {
        show(offerState(), fontScale = 2f)
        compose.onNode(hasTestTag(PaywallTags.SUBSCRIBE) and hasAnyAncestor(hasScrollAction())).assertExists()
        val subscribe = compose.onNodeWithTag(PaywallTags.SUBSCRIBE).getUnclippedBoundsInRoot()
        val signOut = compose.onNodeWithTag(PaywallTags.SIGN_OUT).getUnclippedBoundsInRoot()
        assertTrue("sign out follows the purchase section", signOut.top > subscribe.top)
    }

    @Test
    fun theLegalLinksStackWhenTheyNoLongerFitSideBySide() {
        var boxWidth by mutableStateOf(400.dp)
        compose.setContent {
            TelemoteTheme(haptics = haptics) {
                Box(Modifier.width(boxWidth)) { LegalLinks(links, enabled = true) }
            }
        }
        var terms = compose.onNodeWithTag(PaywallTags.TERMS).getUnclippedBoundsInRoot()
        var privacy = compose.onNodeWithTag(PaywallTags.PRIVACY).getUnclippedBoundsInRoot()
        assertEquals("side by side", terms.top, privacy.top)
        assertTrue("Terms first", privacy.left > terms.right)
        boxWidth = 40.dp
        compose.waitForIdle()
        terms = compose.onNodeWithTag(PaywallTags.TERMS).getUnclippedBoundsInRoot()
        privacy = compose.onNodeWithTag(PaywallTags.PRIVACY).getUnclippedBoundsInRoot()
        assertTrue("one above the other", privacy.top >= terms.bottom)
    }

    @Test
    @Config(qualifiers = "+ar")
    fun arabicMirrorsTheLinksAndKeepsTheDollarSignWithItsCurrency() {
        val arabicDollars = "\u0663\u066B\u0669\u0669 US$"
        show(PaywallModel.State(phase = PaywallModel.Phase.Offer, offer = offer(price = arabicDollars)))
        compose.onNodeWithTag(PaywallTags.TITLE).assertTextEquals(text(R.string.paywall_header_free_window_ended_title))
        assertTrue(text(R.string.paywall_header_free_window_ended_title).any { it in '\u0600'..'\u06FF' })
        compose.onNodeWithTag(PaywallTags.PRICE)
            .assertTextEquals(text(R.string.paywall_offer_price_per_year, "$arabicDollars\u200E"))
        val terms = compose.onNodeWithTag(PaywallTags.TERMS).getUnclippedBoundsInRoot()
        val privacy = compose.onNodeWithTag(PaywallTags.PRIVACY).getUnclippedBoundsInRoot()
        assertTrue("Terms come first, on the right", terms.left > privacy.left)
    }

    @Test
    @Config(qualifiers = "+tr")
    fun turkishShowsGooglePlaysTermsInTurkish() {
        show(offerState())
        val terms = text(R.string.paywall_android_offer_renewal_terms)
        compose.onNodeWithTag(PaywallTags.RENEWAL_TERMS).assertTextEquals(terms)
        assertTrue(terms.contains("Google Play"))
        assertTrue(terms.contains('ı') || terms.contains('ğ') || terms.contains('ş'))
        compose.onNodeWithTag(PaywallTags.SUBSCRIBE).assertHasClickAction().assertIsEnabled()
    }
}
