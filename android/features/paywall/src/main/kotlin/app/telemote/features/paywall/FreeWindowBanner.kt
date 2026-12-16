package app.telemote.features.paywall

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.CappedFontScale
import app.telemote.designsystem.TelemoteSizes
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.TertiaryButton
import app.telemote.designsystem.alignedWithText
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.isAccessibilityFontScale
import app.telemote.designsystem.textStyle
import app.telemote.entitlements.FreeTimeLeft
import app.telemote.l10n.R
import kotlin.time.Duration

/** Test tags of the free-window banner, as the iOS accessibility identifiers. */
object FreeWindowBannerTags {
    const val BANNER = "paywall.banner"
    const val TIME_LEFT = "paywall.banner.timeLeft"
    const val SUBSCRIBE = "paywall.banner.subscribe"
}

/**
 * The non-blocking banner shown during the free window (ADR 0002): the time left, in whole hours and in
 * minutes during the last hour, and a Subscribe action that opens the paywall early. It shows nothing once no
 * time is left. Feed it `AccessStatus.freeTimeRemaining`, which changes exactly when the displayed value does.
 * Neutral wording, no countdown in seconds, no urgency.
 *
 * At the default font sizes the time left and Subscribe share one line. At the largest sizes Subscribe moves
 * under the text: sharing the width there squeezes both into narrow columns that break words in the middle.
 * Like the system bars, the banner's text stops growing at the capped font scale: the banner stays on every
 * signed-in screen. TalkBack reads the whole text, Subscribe keeps its 48 dp target, and the paywall itself
 * keeps the full font scale.
 */
@Composable
fun FreeWindowBanner(remaining: Duration?, onSubscribe: () -> Unit, modifier: Modifier = Modifier) {
    val timeLeft = remaining?.let(FreeTimeLeft::of) ?: return
    val colors = TelemoteTheme.colors
    val stacked = isAccessibilityFontScale
    val shape = RoundedCornerShape(Tokens.Radius.lg.dp)
    CappedFontScale {
        val surface = modifier
            .fillMaxWidth()
            .background(colors.surfaceElevated, shape)
            .border(0.5.dp, colors.separator, shape)
            .testTag(FreeWindowBannerTags.BANNER)
        if (stacked) {
            Row(
                modifier = surface.padding(horizontal = Tokens.Spacing.lg.dp, vertical = Tokens.Spacing.sm.dp),
                horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
            ) {
                Clock(Modifier.padding(top = Tokens.Spacing.xxs.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xxs.dp),
                ) {
                    TimeLeftText(timeLeft, Modifier.fillMaxWidth())
                    // The tertiary style pads its label on each side: line the label up with the text.
                    SubscribeButton(onSubscribe, Modifier.alignedWithText())
                }
            }
        } else {
            Row(
                modifier = surface.padding(
                    start = Tokens.Spacing.lg.dp,
                    end = Tokens.Spacing.sm.dp,
                    top = Tokens.Spacing.xs.dp,
                    bottom = Tokens.Spacing.xs.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Clock()
                TimeLeftText(timeLeft, Modifier.weight(1f))
                SubscribeButton(onSubscribe)
            }
        }
    }
}

@Composable
private fun Clock(modifier: Modifier = Modifier) {
    Icon(
        imageVector = Icons.Rounded.Schedule,
        contentDescription = null,
        tint = TelemoteTheme.colors.accent,
        modifier = modifier.size(Tokens.Size.iconSmall.dp),
    )
}

@Composable
private fun TimeLeftText(timeLeft: FreeTimeLeft, modifier: Modifier) {
    Text(
        text = timeLeft.bannerText(),
        style = Tokens.Typography.subheadline.textStyle,
        color = TelemoteTheme.colors.textPrimary,
        modifier = modifier.testTag(FreeWindowBannerTags.TIME_LEFT),
    )
}

@Composable
private fun SubscribeButton(onSubscribe: () -> Unit, modifier: Modifier = Modifier) {
    TertiaryButton(
        text = stringResource(R.string.paywall_action_subscribe),
        onClick = onSubscribe,
        textAlign = TextAlign.Start,
        modifier = modifier.widthIn(min = TelemoteSizes.minTouchTarget).testTag(FreeWindowBannerTags.SUBSCRIBE),
    )
}
