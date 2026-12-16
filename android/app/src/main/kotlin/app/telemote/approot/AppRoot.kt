package app.telemote.approot

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.telemote.analytics.PaywallShowReason
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.LocalHaptics
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.generated.Tokens
import app.telemote.features.auth.SignInScreen
import app.telemote.features.onboarding.OnboardingFlow
import app.telemote.features.onboarding.discovery.DiscoveryListScreen
import app.telemote.features.pairing.PairingScreen
import app.telemote.features.pairing.troubleshooting.TroubleshootingScreen
import app.telemote.features.paywall.FreeWindowBanner
import app.telemote.features.paywall.FreeWindowNotice
import app.telemote.features.paywall.PaywallPresentation
import app.telemote.features.paywall.PaywallScreen
import app.telemote.features.paywall.PlanSection
import app.telemote.features.remote.RemoteScreen
import app.telemote.features.remote.demo.DemoRemoteScreen
import app.telemote.features.settings.AccountActionDialogs
import app.telemote.features.settings.LicensesScreen
import app.telemote.features.settings.SettingsScreen
import app.telemote.l10n.R

/** Test tags of the app's own controls. */
object AppTags {
    const val SETTINGS = "remote.settings"
    const val TV_MENU = "remote.tvMenu"
    const val TV_MENU_ADD = "remote.tvMenu.add"
    const val SETUP_CANCEL = "setup.cancel"
    const val CHECKING_ACCESS = "app.checkingAccess"
}

/**
 * The app's root, edge to edge in the Telemote theme (a port of the iOS `RootView`): nothing while
 * the splash screen holds, the update screen while this build is below the server's minimum version,
 * otherwise one screen at a time. The troubleshooting center covers everything; the closable paywall,
 * the licenses and Settings cover the route's screen, whose remembered state waits for their return.
 */
@Composable
fun AppRoot(model: AppModel, environment: AppEnvironment, modifier: Modifier = Modifier) {
    val state by model.state.collectAsStateWithLifecycle()
    TelemoteTheme {
        Box(modifier.fillMaxSize().background(TelemoteTheme.colors.background)) {
            when {
                !state.isReady -> Unit
                state.requiresUpdate -> UpdateRequiredScreen(onUpdate = environment.openPlayListing)
                else -> AppScreens(model, environment, state)
            }
        }
    }
}

@Composable
private fun AppScreens(model: AppModel, environment: AppEnvironment, state: AppState) {
    val openSettings: () -> Unit = remember(environment) { { environment.systemPages.openAppSettings() } }
    val routes = rememberSaveableStateHolder()
    ForgetLeftRoutes(routes, state.route.stateKey)
    val troubleshooting = state.troubleshooting
    when {
        troubleshooting != null -> RouteScope(troubleshooting.stateKey, model.stores) {
            val center = model.troubleshootingModel(troubleshooting)
            val device = troubleshooting.device
            val pairAgain: (() -> Unit)? =
                device?.let { tv -> { model.closeTroubleshooting(TroubleshootingHandOff.PairAgain(tv)) } }
            TroubleshootingScreen(
                model = center.model,
                openSettings = openSettings,
                onDone = { model.closeTroubleshooting() },
                onPairAgain = pairAgain,
                onEnterIpAddress = { model.closeTroubleshooting(TroubleshootingHandOff.EnterIpAddress) },
            )
        }
        state.isPaywallPresented -> DismissiblePaywall(model, environment)
        state.isLicensesPresented -> {
            BackHandler(onBack = model::closeLicenses)
            LicensesScreen(onBack = model::closeLicenses)
        }
        state.isSettingsPresented -> SettingsLayer(model, environment)
        else -> routes.SaveableStateProvider(state.screen.stateKey) {
            RouteScope(state.screen.stateKey, model.stores) { RouteScreen(model, environment, state, openSettings) }
        }
    }
}

/** Drops the remembered state of a route once the flow left it: coming back starts afresh. */
@Composable
private fun ForgetLeftRoutes(routes: SaveableStateHolder, routeKey: String) {
    var shown by remember { mutableStateOf(routeKey) }
    LaunchedEffect(routeKey) {
        if (shown != routeKey) {
            routes.removeState(shown)
            shown = routeKey
        }
    }
}

@Composable
private fun RouteScreen(model: AppModel, environment: AppEnvironment, state: AppState, openSettings: () -> Unit) {
    when (val screen = state.screen) {
        AppRoute.Onboarding -> {
            val onboarding = model.onboardingModel()
            val list = model.discoveryListModel(AppRoute.Onboarding)
            WithFreeWindowBanner(model, state) { modifier ->
                OnboardingFlow(
                    viewModel = onboarding,
                    discovery = list,
                    onSelectTV = model::chooseTV,
                    onNeedHelp = model::requestHelp,
                    onTryDemo = model::startDemo,
                    modifier = modifier,
                    openSettings = openSettings,
                ) {
                    SignInStep(model, state, AppRoute.Onboarding)
                }
            }
        }
        AppRoute.SignIn -> SignInStep(model, state, AppRoute.SignIn)
        AppRoute.Setup -> SetupScreen(model, state, openSettings)
        is AppRoute.Pairing -> {
            val device = screen.device
            val pairing = model.pairingModel(device)
            val test = remember(device.id) { model.pairingTroubleshootingTest(device) }
            WithFreeWindowBanner(model, state) { modifier ->
                PairingScreen(
                    model = pairing,
                    troubleshootingTest = test,
                    openSettings = openSettings,
                    onPaired = model::pairingSucceeded,
                    onClose = model::cancelPairing,
                    modifier = modifier,
                )
            }
        }
        is AppRoute.Remote -> RemoteRouteScreen(model, state, screen.device)
        AppRoute.Paywall -> LockedPaywall(model, environment, state)
        AppRoute.CheckingAccess -> CheckingAccess()
    }
}

/** Sign-in, on its own route or as onboarding's step, with the free-window notice under the form. */
@Composable
private fun SignInStep(model: AppModel, state: AppState, route: AppRoute) {
    val signIn = model.signInModel(route)
    SignInScreen(signIn, freeWindowNotice = {
        val purchases = model.purchases
        if (state.isAccountReady && purchases != null) {
            FreeWindowNotice(hours = state.freeWindowHours, purchases = purchases)
        } else {
            FreeWindowNotice(hours = state.freeWindowHours, price = null)
        }
    })
}

/** Adding a TV from the remote. Cancel returns to the remote; without a TV there is nothing to return to. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SetupScreen(model: AppModel, state: AppState, openSettings: () -> Unit) {
    val list = model.discoveryListModel(AppRoute.Setup)
    val haptics = LocalHaptics.current
    BackHandler(enabled = state.hasLastDevice, onBack = model::cancelSetup)
    WithFreeWindowBanner(model, state) { modifier ->
        Scaffold(
            modifier = modifier,
            topBar = {
                if (state.hasLastDevice) {
                    TopAppBar(
                        title = {},
                        navigationIcon = {
                            IconButton(
                                onClick = {
                                    haptics.play(HapticPattern.KeyPress)
                                    model.cancelSetup()
                                },
                                modifier = Modifier.testTag(AppTags.SETUP_CANCEL),
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.app_action_cancel))
                            }
                        },
                        colors = appBarColors(),
                        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                    )
                }
            },
            contentWindowInsets = WindowInsets.safeDrawing,
        ) { padding ->
            DiscoveryListScreen(
                viewModel = list,
                onSelectTV = model::chooseTV,
                onNeedHelp = model::requestHelp,
                onTryDemo = model::startDemo,
                modifier = Modifier.padding(padding).consumeWindowInsets(padding),
                openSettings = openSettings,
            )
        }
    }
}

/**
 * The remote of [device]: the TV menu as the title, the settings gear, and the brand's remote (or the
 * Demo TV's) in the space left. Showing it connects to the TV.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RemoteRouteScreen(model: AppModel, state: AppState, device: TVDevice) {
    val remote = model.remoteModel(device)
    LaunchedEffect(remote) { model.runRemote(remote) }
    val remoteState by remote.state.collectAsStateWithLifecycle()
    val haptics = LocalHaptics.current
    WithFreeWindowBanner(model, state) { modifier ->
        Scaffold(
            modifier = modifier,
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        TVMenu(
                            current = remoteState.device,
                            savedTVs = state.savedTVs,
                            select = model::selectTV,
                            addTV = model::addTV,
                            modifier = Modifier.testTag(AppTags.TV_MENU),
                        )
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                haptics.play(HapticPattern.KeyPress)
                                model.openSettings()
                            },
                            modifier = Modifier.testTag(AppTags.SETTINGS),
                        ) {
                            Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.settings_title))
                        }
                    },
                    colors = appBarColors(),
                    windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                )
            },
            contentWindowInsets = WindowInsets.safeDrawing,
        ) { padding ->
            val content = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
            if (device.tvProtocol == TVProtocol.Demo) DemoRemoteScreen(remote, content) else RemoteScreen(remote, content)
        }
    }
}

/** The hard paywall: no close button; sign-out and account deletion stay reachable. */
@Composable
private fun LockedPaywall(model: AppModel, environment: AppEnvironment, state: AppState) {
    val paywall = model.paywallModel()
    if (paywall == null) {
        CheckingAccess()
        return
    }
    val settings = model.settingsModel()
    PaywallScreen(
        viewModel = paywall,
        presentation = PaywallPresentation.Locked(
            reason = state.lockReason,
            signOut = settings::requestSignOut,
            deleteAccount = settings::requestAccountDeletion,
        ),
        links = environment.paywallLinks,
    )
    AccountActionDialogs(settings)
}

/** The paywall opened during the free window (the banner, Settings), with a close button. */
@Composable
private fun DismissiblePaywall(model: AppModel, environment: AppEnvironment) {
    val paywall = model.paywallModel() ?: return
    BackHandler(onBack = model::closePaywall)
    PaywallScreen(
        viewModel = paywall,
        presentation = PaywallPresentation.Dismissible(close = model::closePaywall),
        links = environment.paywallLinks,
    )
}

@Composable
private fun SettingsLayer(model: AppModel, environment: AppEnvironment) {
    val settings = model.settingsModel()
    val plan = model.planModel()
    val planSection: (@Composable (Boolean) -> Unit)? =
        plan?.let { planModel -> @Composable { enabled: Boolean -> PlanSection(planModel, enabled = enabled) } }
    BackHandler(onBack = model::closeSettings)
    SettingsScreen(
        viewModel = settings,
        onBack = model::closeSettings,
        onOpenLicenses = model::openLicenses,
        openLink = { environment.systemPages.open(it) },
        planSection = planSection,
    )
}

/** While the account's access is not known yet: a spinner, named for TalkBack. */
@Composable
private fun CheckingAccess() {
    val label = stringResource(R.string.app_checking_access)
    Box(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .testTag(AppTags.CHECKING_ACCESS),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.semantics { contentDescription = label },
            color = TelemoteTheme.colors.accent,
        )
    }
}

/**
 * [content] above the free-window banner while the account is in its free window. The content pads
 * for the system bars itself; while the banner shows, the banner takes the bottom edge. The banner
 * steps aside while the keyboard is up.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WithFreeWindowBanner(model: AppModel, state: AppState, content: @Composable (Modifier) -> Unit) {
    val remaining = state.freeTimeRemaining
    val showsBanner = remaining != null && !WindowInsets.isImeVisible
    Column(Modifier.fillMaxSize()) {
        val area = Modifier.weight(1f).fillMaxWidth()
        content(if (showsBanner) area.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) else area)
        if (showsBanner) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(start = Tokens.Spacing.lg.dp, end = Tokens.Spacing.lg.dp, bottom = Tokens.Spacing.sm.dp),
            ) {
                FreeWindowBanner(remaining, onSubscribe = { model.openPaywall(PaywallShowReason.Banner) })
            }
        }
    }
}

/** The app bars sit on the screen's background, as on iOS. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun appBarColors(): TopAppBarColors {
    val colors = TelemoteTheme.colors
    return TopAppBarDefaults.topAppBarColors(
        containerColor = Color.Transparent,
        scrolledContainerColor = Color.Transparent,
        navigationIconContentColor = colors.textPrimary,
        titleContentColor = colors.textPrimary,
        actionIconContentColor = colors.textPrimary,
    )
}
