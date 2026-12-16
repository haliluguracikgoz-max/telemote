package app.telemote.approot

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.PrimaryButton
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.l10n.R as Strings

/**
 * Covers the whole app while the server's minimum version (`minimumAppVersion` in `GET /v1/config`)
 * is newer than this build. The app has let the TV go. Update opens the app's Google Play listing;
 * without one there is no button (one that cannot work), and the text alone says where to update.
 * A port of the iOS `UpdateRequiredView`.
 */
@Composable
fun UpdateRequiredScreen(onUpdate: (() -> Unit)?, modifier: Modifier = Modifier) {
    val colors = TelemoteTheme.colors
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = READABLE_WIDTH.dp)
                    .padding(horizontal = Tokens.Spacing.xl.dp)
                    .padding(top = Tokens.Spacing.xxxl.dp, bottom = Tokens.Spacing.xxl.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xl.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(SYMBOL_SIZE.dp)
                        .background(colors.accent.copy(alpha = 0.14f), RoundedCornerShape(Tokens.Radius.xl.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size((SYMBOL_SIZE * 0.42).dp),
                    )
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
                ) {
                    Text(
                        text = stringResource(Strings.string.app_update_title),
                        style = Tokens.Typography.title.textStyle,
                        color = colors.textPrimary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .semantics { heading() }
                            .testTag("update.title"),
                    )
                    Text(
                        text = stringResource(Strings.string.app_android_update_body),
                        style = Tokens.Typography.body.textStyle,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("update.body"),
                    )
                }
            }
        }
        if (onUpdate != null) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                PrimaryButton(
                    text = stringResource(Strings.string.app_update_action),
                    onClick = onUpdate,
                    haptic = HapticPattern.Selection,
                    modifier = Modifier
                        .widthIn(max = READABLE_WIDTH.dp)
                        .padding(horizontal = Tokens.Spacing.xl.dp, vertical = Tokens.Spacing.lg.dp)
                        .testTag("update.open"),
                )
            }
        }
    }
}

/** The widest the text runs on tablets, as on the first-run screens. */
private const val READABLE_WIDTH = 560.0

private const val SYMBOL_SIZE = 88.0
