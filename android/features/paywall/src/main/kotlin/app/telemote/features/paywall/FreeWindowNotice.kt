package app.telemote.features.paywall

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CardGiftcard
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.entitlements.PurchaseProviding
import app.telemote.entitlements.inlinePrice
import app.telemote.l10n.R
import kotlin.coroutines.cancellation.CancellationException

/** The test tag of the free-window notice, as the iOS accessibility identifier. */
const val FREE_WINDOW_NOTICE_TAG = "paywall.notice"

/**
 * The notice shown before sign-in (ADR 0002): how long the free access lasts from the first sign-in with an
 * email address, once per address, and the yearly price needed after it. ADR 0003: a re-created account keeps
 * the old window's end, so the text never promises free time to every sign-in. The price comes from Google
 * Play when [purchases] can tell it; without it (offline, purchases unavailable, or before sign-in, when the
 * store is not set up yet) the notice still states the length and that a yearly subscription follows. Nothing
 * is shown when there is no free window ([hours] is 0).
 *
 * @param hours the free window's length (`RemoteConfig.freeWindowHours`, 24 by default).
 */
@Composable
fun FreeWindowNotice(hours: Int, purchases: PurchaseProviding, modifier: Modifier = Modifier) {
    if (hours <= 0) return
    val price by produceState<String?>(initialValue = null, purchases) {
        value = try {
            purchases.currentOffer().inlinePrice
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (unavailable: Exception) {
            null
        }
    }
    FreeWindowNotice(hours = hours, price = price, modifier = modifier)
}

/** The notice with [price] (`SubscriptionOffer.inlinePrice`), or without a price when it is null. */
@Composable
fun FreeWindowNotice(hours: Int, price: String?, modifier: Modifier = Modifier) {
    if (hours <= 0) return
    val colors = TelemoteTheme.colors
    Row(
        modifier = modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag(FREE_WINDOW_NOTICE_TAG),
        horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.CardGiftcard,
            contentDescription = null,
            tint = colors.accent,
            modifier = Modifier.padding(top = Tokens.Spacing.xxs.dp).size(ICON_SIZE),
        )
        Text(
            text = if (price != null) {
                pluralStringResource(R.plurals.paywall_notice_free_window, hours, hours, price)
            } else {
                pluralStringResource(R.plurals.paywall_notice_free_window_without_price, hours, hours)
            },
            style = Tokens.Typography.footnote.textStyle,
            color = colors.textSecondary,
            modifier = Modifier.weight(1f),
        )
    }
}

private val ICON_SIZE = 16.dp
