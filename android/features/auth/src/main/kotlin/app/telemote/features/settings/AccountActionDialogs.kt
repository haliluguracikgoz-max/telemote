package app.telemote.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.telemote.designsystem.LoadingState
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.TertiaryButton
import app.telemote.features.auth.IssueHaptic
import app.telemote.features.auth.message
import app.telemote.l10n.R

/**
 * The dialogs of Sign out and Delete account: the sign-out confirmation, the deletion confirmation,
 * the progress while the account is deleted (it blocks the screen and Back until the server answers)
 * and the deletion failure.
 *
 * Show it on the screen whose buttons call [SettingsViewModel.requestSignOut] and
 * [SettingsViewModel.requestAccountDeletion]: [SettingsScreen] does, and the locked paywall can. Show
 * it on one visible screen at a time, because the requests are shared state of the session.
 */
@Composable
fun AccountActionDialogs(viewModel: SettingsViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    if (state.isConfirmingSignOut) {
        ConfirmationDialog(
            title = stringResource(R.string.settings_account_sign_out_title),
            message = stringResource(R.string.settings_account_sign_out_message),
            confirmTitle = stringResource(R.string.settings_account_sign_out),
            onConfirm = viewModel::confirmSignOut,
            onDismiss = viewModel::cancelSignOut,
            tag = "settings.signOut",
        )
    }
    if (state.isConfirmingDeletion) {
        ConfirmationDialog(
            title = stringResource(R.string.settings_delete_confirm_title),
            message = stringResource(R.string.settings_android_delete_confirm_message),
            confirmTitle = stringResource(R.string.settings_account_delete),
            onConfirm = viewModel::confirmAccountDeletion,
            onDismiss = viewModel::cancelAccountDeletion,
            tag = "settings.delete",
        )
    }
    IssueHaptic(state.deletionIssue)
    state.deletionIssue?.let { issue ->
        val colors = TelemoteTheme.colors
        AlertDialog(
            onDismissRequest = viewModel::dismissDeletionError,
            confirmButton = {
                TertiaryButton(
                    text = stringResource(R.string.settings_ok),
                    onClick = viewModel::dismissDeletionError,
                    modifier = Modifier.testTag("settings.deleteFailed.ok"),
                )
            },
            title = { Text(stringResource(R.string.settings_delete_failed_title)) },
            text = { Text(issue.message()) },
            modifier = Modifier.testTag("settings.deleteFailed"),
            containerColor = colors.surfaceElevated,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
        )
    }
    if (state.isDeleting) {
        Dialog(
            onDismissRequest = {},
            properties = DialogProperties(
                dismissOnBackPress = false,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
            ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(TelemoteTheme.colors.background)
                    .testTag("settings.delete.progress"),
            ) {
                LoadingState(message = stringResource(R.string.settings_delete_deleting))
            }
        }
    }
}

/** A question before an action that cannot be undone: the action (in the danger color), or Cancel. */
@Composable
private fun ConfirmationDialog(
    title: String,
    message: String,
    confirmTitle: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    tag: String,
) {
    val colors = TelemoteTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TertiaryButton(
                text = confirmTitle,
                onClick = onConfirm,
                isDestructive = true,
                modifier = Modifier.testTag("$tag.confirm"),
            )
        },
        dismissButton = {
            TertiaryButton(
                text = stringResource(R.string.settings_cancel),
                onClick = onDismiss,
                modifier = Modifier.testTag("$tag.cancel"),
            )
        },
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(message)
            }
        },
        modifier = Modifier.testTag("$tag.dialog"),
        containerColor = colors.surfaceElevated,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
    )
}
