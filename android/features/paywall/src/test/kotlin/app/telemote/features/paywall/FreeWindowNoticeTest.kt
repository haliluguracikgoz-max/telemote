package app.telemote.features.paywall

import android.content.Context
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import app.telemote.designsystem.TelemoteTheme
import app.telemote.entitlements.StubPurchaseProvider
import app.telemote.entitlements.UnavailablePurchases
import app.telemote.l10n.R
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class FreeWindowNoticeTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun withPrice(hours: Int, price: String) =
        context.resources.getQuantityString(R.plurals.paywall_notice_free_window, hours, hours, price)

    private fun withoutPrice(hours: Int) =
        context.resources.getQuantityString(R.plurals.paywall_notice_free_window_without_price, hours, hours)

    @Test
    fun theNoticeNamesTheLengthAndTheYearlyPrice() {
        compose.setContent { TelemoteTheme { FreeWindowNotice(hours = 24, price = "$3.99") } }
        compose.onNodeWithTag(FREE_WINDOW_NOTICE_TAG).assertTextEquals(withPrice(24, "$3.99"))
    }

    @Test
    fun withoutAPriceTheNoticeStillStatesTheLength() {
        compose.setContent { TelemoteTheme { FreeWindowNotice(hours = 1, price = null) } }
        compose.onNodeWithTag(FREE_WINDOW_NOTICE_TAG).assertTextEquals(withoutPrice(1))
    }

    @Test
    fun withoutAFreeWindowNothingShows() {
        compose.setContent { TelemoteTheme { FreeWindowNotice(hours = 0, price = "$3.99") } }
        compose.onNodeWithTag(FREE_WINDOW_NOTICE_TAG).assertDoesNotExist()
    }

    @Test
    fun thePriceComesFromTheStore() {
        val store = StubPurchaseProvider(Locale.US)
        compose.setContent { TelemoteTheme { FreeWindowNotice(hours = 24, purchases = store) } }
        compose.waitUntil { compose.onAllNodes(hasText(withPrice(24, "$3.99"))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(FREE_WINDOW_NOTICE_TAG).assertTextEquals(withPrice(24, "$3.99"))
    }

    @Test
    fun whenTheStoreCannotTellThePriceTheNoticeLeavesItOut() {
        compose.setContent { TelemoteTheme { FreeWindowNotice(hours = 24, purchases = UnavailablePurchases()) } }
        compose.waitForIdle()
        compose.onNodeWithTag(FREE_WINDOW_NOTICE_TAG).assertTextEquals(withoutPrice(24))
    }

    @Test
    @Config(qualifiers = "ar")
    fun arabicUsesItsPluralForms() {
        compose.setContent { TelemoteTheme { FreeWindowNotice(hours = 24, price = null) } }
        compose.onNodeWithTag(FREE_WINDOW_NOTICE_TAG).assertTextEquals(withoutPrice(24))
    }

    @Test
    @Config(qualifiers = "tr")
    fun turkishStatesTheLength() {
        compose.setContent { TelemoteTheme { FreeWindowNotice(hours = 24, price = "3,99 US$") } }
        compose.onNodeWithTag(FREE_WINDOW_NOTICE_TAG).assertTextEquals(withPrice(24, "3,99 US$"))
    }
}
