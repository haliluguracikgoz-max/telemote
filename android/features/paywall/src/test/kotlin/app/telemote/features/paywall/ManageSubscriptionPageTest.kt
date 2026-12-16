package app.telemote.features.paywall

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.telemote.entitlements.PlaySubscriptions
import app.telemote.entitlements.PurchaseError
import app.telemote.entitlements.PurchaseException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class ManageSubscriptionPageTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun manageSubscriptionOpensGooglePlaysPageForTheAnnualPlan() {
        assertEquals(
            "https://play.google.com/store/account/subscriptions?sku=app.telemote.premium.annual&package=app.telemote",
            PlaySubscriptions.MANAGE_URL,
        )
        ManageSubscriptionPage.open(app)
        val started = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals(PlaySubscriptions.MANAGE_URL, started.dataString)
        assertTrue("an application context needs a new task", started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun withoutAnAppToOpenItThePageIsUnavailable() {
        shadowOf(app).checkActivities(true)
        val thrown = assertThrows(PurchaseException::class.java) { ManageSubscriptionPage.open(app) }
        assertEquals(PurchaseError.Unavailable, thrown.error)
    }
}
