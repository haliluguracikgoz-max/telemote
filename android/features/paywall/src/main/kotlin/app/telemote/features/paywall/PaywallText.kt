package app.telemote.features.paywall

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.pluralStringResource
import app.telemote.entitlements.FreeTimeLeft
import app.telemote.entitlements.PaywallModel
import app.telemote.entitlements.PurchaseError
import app.telemote.l10n.R

/** The message the paywall shows for this error, in Google Play's words where the store matters. */
@get:StringRes
val PurchaseError.messageRes: Int
    get() = when (this) {
        PurchaseError.Unavailable -> R.string.paywall_failure_unavailable
        PurchaseError.NotAllowed -> R.string.paywall_android_failure_not_allowed
        PurchaseError.OfferUnavailable -> R.string.paywall_failure_offer_unavailable
        PurchaseError.Network -> R.string.paywall_android_failure_network
        PurchaseError.StoreProblem -> R.string.paywall_android_failure_store_problem
        PurchaseError.PaymentFailed -> R.string.paywall_android_failure_payment_failed
        PurchaseError.OwnedByAnotherAccount -> R.string.paywall_android_failure_owned_by_another_account
        PurchaseError.ActivationFailed -> R.string.paywall_failure_activation_failed
        PurchaseError.Busy -> R.string.paywall_failure_busy
        PurchaseError.Unknown -> R.string.paywall_failure_unknown
    }

/** The message the paywall shows for this failure. */
@get:StringRes
val PaywallModel.Failure.messageRes: Int
    get() = when (this) {
        is PaywallModel.Failure.OfferUnavailable -> error.messageRes
        is PaywallModel.Failure.Purchase -> error.messageRes
        is PaywallModel.Failure.Restore -> error.messageRes
        PaywallModel.Failure.NothingToRestore -> R.string.paywall_android_restore_nothing_found
    }

/** The failure is about the offer, so the paywall offers to load it again. */
val PaywallModel.Failure.canRetryLoading: Boolean get() = this is PaywallModel.Failure.OfferUnavailable

/** The banner text: "5 hours of free access left", "12 minutes of free access left". */
@Composable
@ReadOnlyComposable
fun FreeTimeLeft.bannerText(): String = when (this) {
    is FreeTimeLeft.Hours -> pluralStringResource(R.plurals.paywall_banner_hours_left, hours, hours)
    is FreeTimeLeft.Minutes -> pluralStringResource(R.plurals.paywall_banner_minutes_left, minutes, minutes)
}
