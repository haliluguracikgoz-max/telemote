package app.telemote.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.LocalHaptics
import app.telemote.designsystem.TelemoteSizes
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.TertiaryButton
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.l10n.R
import java.net.URI

/**
 * The settings screen: the subscription (when the app passes [planSection]), the account (email, sign
 * out, delete account), the app language, the usage and diagnostics switch (when the app passes its
 * consent store), help and legal links (rows without a configured link are hidden), "Rate <app>", the
 * app version and the open-source licenses.
 *
 * @param onBack leaves the screen (hidden while the account is being deleted).
 * @param onOpenLicenses shows [LicensesScreen].
 * @param openLink opens a help or legal link (a web page or a `mailto:` link) outside the app.
 * @param planSection the subscription section at the top: the app passes the paywall's plan section.
 *   Its argument is false while the account is being deleted (store actions wait). Null shows none.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
    onOpenLicenses: () -> Unit,
    openLink: (URI) -> Unit,
    modifier: Modifier = Modifier,
    planSection: (@Composable (enabled: Boolean) -> Unit)? = null,
) {
    val colors = TelemoteTheme.colors
    val state by viewModel.state.collectAsStateWithLifecycle()
    // The language or the consent may have changed on another screen or in the system's settings.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    if (!state.isDeleting) BackArrow(onBack, Modifier.testTag("settings.back"))
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = colors.background,
                    titleContentColor = colors.textPrimary,
                ),
            )
        },
        containerColor = colors.background,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = MAX_CONTENT_WIDTH)
                    .fillMaxWidth()
                    .padding(horizontal = Tokens.Spacing.lg.dp, vertical = Tokens.Spacing.md.dp),
                verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xl.dp),
            ) {
                planSection?.invoke(!state.isDeleting)
                AccountSection(viewModel, state)
                LanguageSection(viewModel, state)
                if (state.showsUsageSharing) PrivacySection(viewModel, state)
                if (viewModel.links.hasAny) HelpSection(viewModel.links, openLink)
                AboutSection(viewModel, onOpenLicenses)
            }
        }
    }
    AccountActionDialogs(viewModel)
    if (state.isChoosingLanguage) {
        LanguageDialog(
            selected = state.language,
            choices = viewModel.languageChoices,
            onChoose = viewModel::chooseLanguage,
            onDismiss = viewModel::dismissLanguages,
        )
    }
}

@Composable
private fun AccountSection(viewModel: SettingsViewModel, state: SettingsViewModel.UiState) {
    val rows = buildList<SettingsRow> {
        state.email?.let { email ->
            add {
                ValueRow(
                    label = stringResource(R.string.settings_account_email),
                    value = email,
                    selectable = true,
                    modifier = Modifier.testTag("settings.account.email"),
                )
            }
        }
        add {
            ActionRow(
                title = stringResource(R.string.settings_account_sign_out),
                onClick = viewModel::requestSignOut,
                modifier = Modifier.testTag("settings.account.signOut"),
            )
        }
        add {
            ActionRow(
                title = stringResource(R.string.settings_account_delete),
                onClick = viewModel::requestAccountDeletion,
                isDestructive = true,
                modifier = Modifier.testTag("settings.account.delete"),
            )
        }
    }
    SettingsSection(
        header = stringResource(R.string.settings_account_header),
        footer = stringResource(R.string.settings_account_delete_footer),
        rows = rows,
    )
}

@Composable
private fun LanguageSection(viewModel: SettingsViewModel, state: SettingsViewModel.UiState) {
    val current = state.language?.let(AppLanguages::endonym) ?: stringResource(R.string.settings_android_language_system)
    SettingsSection(
        header = stringResource(R.string.settings_language_header),
        footer = stringResource(R.string.settings_android_language_footer),
        rows = listOf<SettingsRow>({
            ActionRow(
                title = stringResource(R.string.settings_language_row),
                onClick = viewModel::showLanguages,
                value = current,
                opensScreen = true,
                modifier = Modifier.testTag("settings.language.row"),
            )
        }),
    )
}

/**
 * The usage data switch (ADR 0004, #25): turning it off stops sharing at once. The Android app sends usage
 * events only (no crash or performance reports, as its Play Data safety answers say), so it uses Android
 * wording that names usage data only.
 */
@Composable
private fun PrivacySection(viewModel: SettingsViewModel, state: SettingsViewModel.UiState) {
    SettingsSection(
        header = stringResource(R.string.settings_privacy_header),
        footer = stringResource(R.string.settings_android_usage_sharing_footer),
        rows = listOf<SettingsRow>({
            SwitchRow(
                title = stringResource(R.string.settings_android_usage_sharing),
                isOn = state.isUsageSharingOn,
                onChange = viewModel::setUsageSharing,
                modifier = Modifier.testTag("settings.privacy.usageSharing"),
            )
        }),
    )
}

@Composable
private fun HelpSection(links: SettingsLinks, openLink: (URI) -> Unit) {
    val rows = buildList<SettingsRow> {
        links.support?.let { link ->
            add { LinkRow(stringResource(R.string.settings_help_support), link, openLink, "settings.help.support") }
        }
        links.privacyPolicy?.let { link ->
            add { LinkRow(stringResource(R.string.settings_help_privacy), link, openLink, "settings.help.privacy") }
        }
        links.termsOfUse?.let { link ->
            add { LinkRow(stringResource(R.string.settings_help_terms), link, openLink, "settings.help.terms") }
        }
    }
    SettingsSection(header = stringResource(R.string.settings_help_header), footer = null, rows = rows)
}

@Composable
private fun LinkRow(title: String, link: URI, openLink: (URI) -> Unit, tag: String) {
    ActionRow(title = title, onClick = { openLink(link) }, modifier = Modifier.testTag(tag))
}

@Composable
private fun AboutSection(viewModel: SettingsViewModel, onOpenLicenses: () -> Unit) {
    val version = viewModel.appVersion
    val rows = buildList<SettingsRow> {
        if (viewModel.showsRateApp) {
            add {
                ActionRow(
                    title = stringResource(R.string.settings_about_rate, version.name),
                    onClick = viewModel::rate,
                    modifier = Modifier.testTag("settings.about.rate"),
                )
            }
        }
        add {
            ValueRow(
                label = stringResource(R.string.settings_about_version),
                value = version.version,
                modifier = Modifier.testTag("settings.about.version"),
            )
        }
        add {
            ValueRow(
                label = stringResource(R.string.settings_about_build),
                value = version.build,
                modifier = Modifier.testTag("settings.about.build"),
            )
        }
        add {
            ActionRow(
                title = stringResource(R.string.settings_licenses_title),
                onClick = onOpenLicenses,
                opensScreen = true,
                modifier = Modifier.testTag("settings.about.licenses"),
            )
        }
    }
    SettingsSection(header = stringResource(R.string.settings_about_header), footer = null, rows = rows)
}

/**
 * The app's languages: "System default" (the app follows the phone), then each translation by its
 * own name. A choice applies at once: the activity restarts in that language.
 */
@Composable
private fun LanguageDialog(
    selected: String?,
    choices: List<String>,
    onChoose: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = TelemoteTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TertiaryButton(
                text = stringResource(R.string.settings_cancel),
                onClick = onDismiss,
                modifier = Modifier.testTag("settings.language.cancel"),
            )
        },
        title = { Text(stringResource(R.string.settings_language_row)) },
        text = {
            Column(
                modifier = Modifier
                    .selectableGroup()
                    .verticalScroll(rememberScrollState()),
            ) {
                LanguageOption(
                    name = stringResource(R.string.settings_android_language_system),
                    isSelected = selected == null,
                    onClick = { onChoose(null) },
                    tag = "settings.language.option.system",
                )
                choices.forEach { code ->
                    LanguageOption(
                        name = AppLanguages.endonym(code),
                        isSelected = selected == code,
                        onClick = { onChoose(code) },
                        tag = "settings.language.option.$code",
                    )
                }
            }
        },
        modifier = Modifier.testTag("settings.language.dialog"),
        containerColor = colors.surfaceElevated,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textPrimary,
    )
}

@Composable
private fun LanguageOption(name: String, isSelected: Boolean, onClick: () -> Unit, tag: String) {
    val colors = TelemoteTheme.colors
    val haptics = LocalHaptics.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = TelemoteSizes.minTouchTarget)
            .selectable(selected = isSelected, role = Role.RadioButton) {
                haptics.play(HapticPattern.Selection)
                onClick()
            }
            .testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = isSelected,
            onClick = null,
            colors = RadioButtonDefaults.colors(selectedColor = colors.accent, unselectedColor = colors.textSecondary),
        )
        Text(text = name, style = Tokens.Typography.body.textStyle, color = colors.textPrimary)
    }
}

private val MAX_CONTENT_WIDTH = 680.dp
