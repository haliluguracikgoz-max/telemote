package app.telemote.features.paywall

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import app.telemote.entitlements.PlaySubscriptions
import app.telemote.entitlements.PurchaseError
import app.telemote.entitlements.PurchaseException

/**
 * Google Play's page for Telemote's annual subscription ([PlaySubscriptions.MANAGE_URL]), where the user
 * changes the payment method or cancels (Play Store > Payments & subscriptions). The plan section's Manage
 * Subscription opens it; the app passes [open] as `SubscriptionActions.manageSubscription`.
 */
object ManageSubscriptionPage {
    /**
     * Opens the page from [context] in Google Play (or the browser).
     *
     * @throws PurchaseException with [PurchaseError.Unavailable] when no app on the device opens it.
     */
    fun open(context: Context) {
        val intent = Intent(Intent.ACTION_VIEW, PlaySubscriptions.MANAGE_URL.toUri())
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (missing: ActivityNotFoundException) {
            throw PurchaseException(PurchaseError.Unavailable)
        }
    }
}
