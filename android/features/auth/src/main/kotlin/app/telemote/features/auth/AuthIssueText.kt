package app.telemote.features.auth

import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.LocalHaptics
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.l10n.R
import java.util.Locale

/** The text the sign-in and account screens show for this issue, in the app's language. */
@Composable
fun AuthIssue.message(): String =
    when (this) {
        AuthIssue.InvalidEmail -> stringResource(R.string.auth_issue_invalid_email)
        is AuthIssue.InvalidCode -> {
            val attempts = attemptsRemaining
            if (attempts != null && attempts > 0) {
                pluralStringResource(R.plurals.auth_issue_invalid_code_attempts, attempts, attempts)
            } else {
                stringResource(R.string.auth_issue_invalid_code)
            }
        }
        AuthIssue.CodeExpired -> stringResource(R.string.auth_issue_code_expired)
        AuthIssue.TooManyAttempts -> stringResource(R.string.auth_issue_too_many_attempts)
        is AuthIssue.RateLimited ->
            stringResource(R.string.auth_issue_rate_limited, AuthTime.waitText(retryAfterSeconds, appLocale()))
        AuthIssue.EmailUnavailable -> stringResource(R.string.auth_issue_email_unavailable)
        AuthIssue.Offline -> stringResource(R.string.auth_issue_offline)
        AuthIssue.SessionExpired -> stringResource(R.string.auth_issue_session_expired)
        AuthIssue.Server -> stringResource(R.string.auth_issue_server)
    }

/** The locale the app's text is in (it follows the app language). */
@Composable
internal fun appLocale(): Locale = LocalLocale.current.platformLocale

/** Durations in the sign-in screens' words, as the iOS app formats them. */
internal object AuthTime {
    /**
     * A wait in words, such as "1 minute, 30 seconds": at most two units, the smaller one rounded,
     * and never less than one second.
     */
    fun waitText(seconds: Int, locale: Locale): String {
        val total = seconds.coerceAtLeast(1)
        val measures = if (total >= SECONDS_PER_HOUR) {
            // Hours and minutes, the seconds rounded into the minutes (half to even, as iOS rounds).
            val minutes = Math.rint(total / SECONDS_PER_MINUTE.toDouble()).toInt()
            listOf(minutes / MINUTES_PER_HOUR to MeasureUnit.HOUR, minutes % MINUTES_PER_HOUR to MeasureUnit.MINUTE)
        } else {
            listOf(total / SECONDS_PER_MINUTE to MeasureUnit.MINUTE, total % SECONDS_PER_MINUTE to MeasureUnit.SECOND)
        }.filter { it.first > 0 }.map { Measure(it.first, it.second) }
        return MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.WIDE).formatMeasures(*measures.toTypedArray())
    }

    /** Minutes and seconds, such as "0:42", in the locale's digits. */
    fun countdown(seconds: Int, locale: Locale): String {
        val total = seconds.coerceAtLeast(0)
        return MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.NUMERIC).formatMeasures(
            Measure(total / SECONDS_PER_MINUTE, MeasureUnit.MINUTE),
            Measure(total % SECONDS_PER_MINUTE, MeasureUnit.SECOND),
        )
    }

    private const val SECONDS_PER_MINUTE = 60
    private const val MINUTES_PER_HOUR = 60
    private const val SECONDS_PER_HOUR = 3_600
}

/**
 * An issue shown inline under the field it is about. TalkBack reads it as soon as it appears; the
 * screen plays the error haptic ([IssueHaptic]).
 */
@Composable
internal fun AuthIssueText(issue: AuthIssue, modifier: Modifier = Modifier) {
    StatusLine(
        text = issue.message(),
        icon = Icons.Rounded.Error,
        tint = TelemoteTheme.colors.danger,
        liveRegion = LiveRegionMode.Assertive,
        modifier = modifier,
    )
}

/** A confirmation under a field, such as "We sent you a new code." */
@Composable
internal fun AuthSuccessText(text: String, modifier: Modifier = Modifier) {
    StatusLine(
        text = text,
        icon = Icons.Rounded.CheckCircle,
        tint = TelemoteTheme.colors.success,
        liveRegion = LiveRegionMode.Polite,
        modifier = modifier,
    )
}

@Composable
private fun StatusLine(text: String, icon: ImageVector, tint: Color, liveRegion: LiveRegionMode, modifier: Modifier) {
    Row(
        modifier = modifier.semantics(mergeDescendants = true) { this.liveRegion = liveRegion },
        horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.xs.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.padding(top = 1.dp).size(Tokens.Size.iconSmall.dp),
        )
        Text(text = text, style = Tokens.Typography.footnote.textStyle, color = tint)
    }
}

/**
 * Plays the error haptic when [issue] appears: once per issue, so it does not play again when the
 * screen is recreated (a rotation) with the same issue still showing.
 */
@Composable
internal fun IssueHaptic(issue: AuthIssue?) {
    val haptics = LocalHaptics.current
    var played by rememberSaveable { mutableStateOf(issue != null) }
    LaunchedEffect(issue) {
        if (issue == null) {
            played = false
        } else if (!played) {
            played = true
            haptics.play(HapticPattern.Error)
        }
    }
}
