package app.telemote.approot

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.telemote.analytics.PaywallShowReason
import app.telemote.analytics.PurchaseRecorder
import app.telemote.analytics.ReconnectionTracker
import app.telemote.analytics.UsageEvent
import app.telemote.backend.SignOutReason
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.entitlements.AccessState
import app.telemote.entitlements.AccessStatus
import app.telemote.entitlements.LockReason
import app.telemote.entitlements.PurchaseProviding
import app.telemote.features.auth.SessionModel
import app.telemote.features.auth.SignInViewModel
import app.telemote.features.onboarding.OnboardingViewModel
import app.telemote.features.onboarding.discovery.DiscoveryHelpRequest
import app.telemote.features.onboarding.discovery.DiscoveryListViewModel
import app.telemote.features.pairing.PairingViewModel
import app.telemote.features.pairing.troubleshooting.TroubleshootingContext
import app.telemote.features.pairing.troubleshooting.TroubleshootingTestResult
import app.telemote.features.pairing.troubleshooting.TroubleshootingTopic
import app.telemote.features.pairing.troubleshooting.TroubleshootingViewModel
import app.telemote.features.paywall.PaywallViewModel
import app.telemote.features.paywall.PlanViewModel
import app.telemote.features.paywall.SubscriptionActions
import app.telemote.features.remote.RemoteRoute
import app.telemote.features.remote.RemoteViewModel
import app.telemote.features.remote.SessionCommandSink
import app.telemote.features.settings.AppCompatLanguages
import app.telemote.features.settings.AppLanguages
import app.telemote.features.settings.AppVersionInfo
import app.telemote.features.settings.SettingsViewModel
import app.telemote.features.settings.UsageSharingSetting
import app.telemote.platform.NetworkPathSummary
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What the app root shows. */
data class AppState(
    /** The state kept on this device is loaded and the first screen decided: the splash screen may go. */
    val isReady: Boolean = false,
    /** The server's minimum version is newer than this build: only the update screen shows. */
    val requiresUpdate: Boolean = false,
    /** The screen: the flow's route, or the paywall or the access check when the route needs access. */
    val screen: AppRoute = AppRoute.Onboarding,
    /** The flow's route behind [screen]: its screen state lives as long as the route does. */
    val route: AppRoute = AppRoute.Onboarding,
    /** True once a TV can be returned to: the add-a-TV list may be cancelled. */
    val hasLastDevice: Boolean = false,
    /** The saved TVs, for the remote's TV menu. */
    val savedTVs: List<TVDevice> = emptyList(),
    /** Time left in the free window, for the banner; null outside it. */
    val freeTimeRemaining: Duration? = null,
    /** Why the hard paywall shows. */
    val lockReason: LockReason = LockReason.FreeWindowEnded,
    /** The store and the account's access are made: the paywall, the plan and the sign-in price can show. */
    val isAccountReady: Boolean = false,
    /** The free window the sign-in screen states, in hours (the server's); 0 hides the notice. */
    val freeWindowHours: Int = 0,
    val isSettingsPresented: Boolean = false,
    /** The licenses, opened from Settings. */
    val isLicensesPresented: Boolean = false,
    /** The closable paywall, over the screen or over Settings. */
    val isPaywallPresented: Boolean = false,
    /** The troubleshooting center, over everything else. */
    val troubleshooting: TroubleshootingRequest? = null,
)

/**
 * The troubleshooting center a screen asked for (spec §8.3): where it was opened from, what went wrong,
 * and the TV it is about when one is known. [id] keys its screen state.
 */
data class TroubleshootingRequest(val id: Int, val context: TroubleshootingContext, val device: TVDevice?) {
    /** The key of its screen state in [RouteStores]. */
    val stateKey: String get() = "troubleshooting:$id"
}

/** What a troubleshooting button asked for; it runs once the center closed. */
sealed interface TroubleshootingHandOff {
    /** Pair the TV again (from the remote). */
    data class PairAgain(val device: TVDevice) : TroubleshootingHandOff

    /** Type the TV's address in the TV list. */
    data object EnterIpAddress : TroubleshootingHandOff
}

/**
 * The app across its screens (a port of the iOS `AppModel`): the launch, the navigation ([AppFlow]),
 * the session (sign-in, sign-out, account deletion), the account's access gate (ADR 0002), the TV
 * session's pairing, remote and troubleshooting, the minimum version and the foreground work. One per
 * activity, surviving rotations; the services live in [AppEnvironment], one per process. The screens'
 * ViewModels live in [RouteStores]: each route keeps its own until the flow leaves it. Call it from
 * the main thread.
 */
class AppModel(
    private val environment: AppEnvironment,
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) : ViewModel() {
    private val tv = environment.tv
    private val session = environment.session
    private val analytics = environment.analytics
    private val mutableState = MutableStateFlow(AppState())

    /** What the root shows now. */
    val state: StateFlow<AppState> = mutableState.asStateFlow()

    /** The screens' ViewModels, by route ([AppRoute.stateKey]), troubleshooting request and [APP_KEY]. */
    val stores = RouteStores()

    /** The store, for the sign-in screen's price; null until [AppState.isAccountReady]. */
    val purchases: PurchaseProviding? get() = account?.purchases

    private val reconnections = ReconnectionTracker()
    private var flow: AppFlow? = null
    private var account: AccountServices? = null
    private var access = AccessStatus()
    private var requiresUpdate = false
    private var isSettingsPresented = false
    private var isLicensesPresented = false
    private var isPaywallPresented = false
    private var showedLockedPaywall = false
    private var showedUpdate = false
    private var troubleshooting: TroubleshootingRequest? = null
    private var nextTroubleshootingId = 1
    private var pairing: PairingAttempt? = null
    private var configRefresh: Job? = null

    init {
        environment.start()
        viewModelScope.launch { run() }
    }

    // Launch

    /**
     * The launch: what this device keeps behind the splash screen, the first screen, then the work that
     * follows the session, the access, the saved TVs, the configuration, the network and the foreground
     * until the model is cleared. Nothing waits for the network.
     */
    private suspend fun run() {
        val launchAccount = coroutineScope {
            // The configuration's cache waits at most LOCAL_STATE_LIMIT; the saved TVs and the stored
            // session are read in full (local files), so the first screen is the right one.
            launch { withTimeoutOrNull(LOCAL_STATE_LIMIT) { environment.remoteConfig.load() } }
            launch { orNullOnFailure { tv.devices.load() } }
            launch { session.state.first { it != SessionModel.State.Restoring } }
            // Without the account's access in time, the access check shows until it comes.
            withTimeoutOrNull(LOCAL_STATE_LIMIT) { environment.account() }
        }
        flow = AppFlow(
            isSignedIn = session.state.value is SessionModel.State.SignedIn,
            lastDevice = environment.launchDevice(),
            isOnboardingComplete = environment.onboardingProgress.load().isCompleted,
        )
        requiresUpdate = environment.remoteConfig.requiresUpdate(environment.configuration.appVersion)
        if (launchAccount != null) useAccount(launchAccount)
        updateScreenModels()
        publish(isReady = true)
        coroutineScope {
            launch { followAccount(launchAccount ?: environment.account()) }
            launch { session.state.collectLatest { sessionDidChange(it) } }
            launch { tv.devices.saved.collect { publish() } }
            launch {
                environment.remoteConfig.current.collect {
                    followMinimumVersion()
                    publish()
                }
            }
            launch { followNetworkChanges() }
            launch { followReconnections() }
            launch { environment.platform.foreground().collect { if (it) didBecomeActive() else didEnterBackground() } }
        }
    }

    private suspend fun followAccount(account: AccountServices) {
        useAccount(account)
        publish()
        account.access.status.collect { status ->
            access = status
            publish()
        }
    }

    private fun useAccount(account: AccountServices) {
        this.account = account
        access = account.access.status.value
    }

    /**
     * Asks the server for the remote configuration again (the minimum version, the kill switches, the
     * free window). Returns whether it answered; without an answer the last one stays. The session then
     * checks the active TV's kill switch.
     */
    suspend fun refreshRemoteConfig(): Boolean {
        val refreshed = environment.remoteConfig.refresh { previous -> environment.backend.remoteConfig(previous) }
        if (refreshed) {
            followMinimumVersion()
            tv.sessions.killSwitchesDidChange()
        }
        return refreshed
    }

    /**
     * The app came to the foreground (at launch too): waiting usage events go out, the configuration is
     * revalidated, and the account's purchases are read again. The TV session reconnects through core's
     * process lifecycle hook. A build below the minimum version only revalidates the configuration.
     */
    private fun didBecomeActive() {
        reconnections.enterForeground(tv.sessions.state.value, timeSource.markNow())
        viewModelScope.launch { analytics.send() }
        // One refresh at a time; a slow network never holds up the rest of the foreground work.
        if (configRefresh?.isActive != true) {
            configRefresh = viewModelScope.launch { refreshRemoteConfig() }
        }
        if (!requiresUpdate) {
            val access = account?.access ?: return
            viewModelScope.launch { access.refresh() }
        }
    }

    private fun didEnterBackground() {
        reconnections.enterBackground()
    }

    /**
     * Applies the configuration's minimum version. A build that has just become too old closes what was
     * open over its screen and lets the TV go; the update screen then covers everything.
     */
    private fun followMinimumVersion() {
        val required = environment.remoteConfig.requiresUpdate(environment.configuration.appVersion)
        if (required == requiresUpdate) return
        requiresUpdate = required
        if (required) {
            closeLayers()
            viewModelScope.launch { tv.sessions.disconnect() }
        }
        publish()
    }

    /**
     * Tells the session about each network change that matters to a TV connection (#21): the network
     * came back, or moved to another interface or network. A TV that did not answer is then tried at
     * once instead of after its backoff.
     */
    private suspend fun followNetworkChanges() {
        var previous: NetworkPathSummary? = null
        environment.platform.networkPaths().collect { path ->
            val matters = NetworkPathSummary.isWorthRetrying(previous, path)
            previous = path
            if (matters) tv.sessions.networkDidChange()
        }
    }

    /** Records how long the TV took to come back after the foreground or a drop (`reconnected`). */
    private suspend fun followReconnections() {
        tv.sessions.state.collect { state ->
            val reconnection = reconnections.update(state, timeSource.markNow()) ?: return@collect
            analytics.record(UsageEvent.Reconnected(reconnection.tvProtocol, reconnection.duration))
        }
    }

    // Session

    /**
     * Follows the session after it changed: signed in, signed out, account deleted, or ended by the
     * server. The screen changes at once; the access service then links the account's purchases (or
     * unlinks them), which nothing on screen waits for. A newer state cancels this one's work.
     */
    private suspend fun sessionDidChange(state: SessionModel.State) {
        val current = flow ?: return
        when (state) {
            SessionModel.State.Restoring -> return
            is SessionModel.State.SignedIn -> {
                if (!current.isSignedIn) {
                    handle(AppEvent.SignedIn)
                    // The first run goes on after sign-in: the usage question, then local network access.
                    if (AppRoute.Onboarding.stateKey in stores.keys) onboardingModel().signInCompleted()
                }
                // Also at launch: the access service follows the session it finds.
                val access = environment.account().access
                if (access.status.value.userId != state.user.id) {
                    access.signIn(state.user, environment.backend.storedServerTime())
                }
            }
            is SessionModel.State.SignedOut -> {
                if (current.isSignedIn) {
                    // The first run starts again from its saved progress, and this account's usage events
                    // that wait to be sent are deleted: never sent with another account.
                    stores.keepOnly(stores.keys - AppRoute.Onboarding.stateKey)
                    analytics.discardQueued()
                    closeLayers()
                    handle(if (state.reason == SignOutReason.AccountDeleted) AppEvent.AccountDeleted else AppEvent.SignedOut)
                    // The saved TVs stay for the next sign-in; the connection to the TV ends now.
                    tv.sessions.disconnect()
                }
                val access = environment.account().access
                if (access.status.value.userId != null) {
                    access.signOut(keepsStoreLinked = keepsStoreLinked(state.reason))
                }
            }
        }
    }

    // Navigation

    /** A feature finished a step. */
    fun handle(event: AppEvent) {
        val current = flow ?: return
        val next = current.handle(event)
        if (!current.isOnboardingComplete && next.isOnboardingComplete) finishOnboarding()
        flow = next
        updateScreenModels()
        publish()
    }

    /** The first TV is paired: the first run is saved as complete, by its model when it is open. */
    private fun finishOnboarding() {
        analytics.record(UsageEvent.OnboardingCompleted)
        if (AppRoute.Onboarding.stateKey in stores.keys) {
            onboardingModel().complete()
        } else {
            environment.onboardingProgress.save(environment.onboardingProgress.load().copy(isCompleted = true))
        }
    }

    /** Keeps the ViewModels of the route on screen, the troubleshooting center and the app's own; clears the rest. */
    private fun updateScreenModels() {
        val route = flow?.route
        if (route !is AppRoute.Pairing || pairing?.device?.id != route.device.id) pairing = null
        val keys = mutableSetOf(APP_KEY)
        route?.let { keys += it.stateKey }
        troubleshooting?.let { keys += it.stateKey }
        stores.keepOnly(keys)
    }

    private fun publish(isReady: Boolean = mutableState.value.isReady) {
        val current = flow ?: return
        val gated = current.withAccess(accessGate())
        val screen = gated.screen
        if (screen == AppRoute.Paywall) {
            // Nothing covers the hard paywall: it shows the account dialogs itself.
            closeLayers()
        }
        val lockReason = (access.state as? AccessState.Locked)?.reason ?: LockReason.FreeWindowEnded
        val next = AppState(
            isReady = isReady,
            requiresUpdate = requiresUpdate,
            screen = screen,
            route = current.route,
            hasLastDevice = current.lastDevice != null,
            savedTVs = tv.devices.saved.value.devices.map { if (it.tvProtocol == TVProtocol.Demo) environment.demoDevice() else it },
            freeTimeRemaining = access.freeTimeRemaining.takeIf { current.isSignedIn },
            lockReason = lockReason,
            isAccountReady = account != null,
            freeWindowHours = environment.remoteConfig.freeWindowHours,
            isSettingsPresented = isSettingsPresented,
            isLicensesPresented = isLicensesPresented,
            isPaywallPresented = isPaywallPresented,
            troubleshooting = troubleshooting,
        )
        mutableState.value = next
        recordScreens(next)
    }

    /**
     * Records `update_required_shown` and the hard paywall's `paywall_shown` when they begin to show (as
     * iOS does when they appear); a rotation that draws them again records nothing.
     */
    private fun recordScreens(state: AppState) {
        val showsUpdate = state.isReady && state.requiresUpdate
        if (showsUpdate && !showedUpdate) analytics.record(UsageEvent.UpdateRequiredShown)
        showedUpdate = showsUpdate
        val showsLockedPaywall = state.isReady && !state.requiresUpdate && state.screen == AppRoute.Paywall
        if (showsLockedPaywall && !showedLockedPaywall) {
            val reason = when (state.lockReason) {
                LockReason.FreeWindowEnded -> PaywallShowReason.FreeWindowEnded
                LockReason.SubscriptionEnded -> PaywallShowReason.SubscriptionEnded
            }
            analytics.record(UsageEvent.PaywallShown(reason))
        }
        showedLockedPaywall = showsLockedPaywall
    }

    /** The account's access as the flow gates it: checked until the access service knows this account. */
    private fun accessGate(): AccessGate {
        if (account == null) return AccessGate.Checking
        return when (access.state) {
            is AccessState.InFreeWindow, AccessState.Subscribed -> AccessGate.Allowed
            AccessState.Unknown -> AccessGate.Checking
            is AccessState.Locked -> AccessGate.Locked
        }
    }

    private fun closeLayers() {
        isSettingsPresented = false
        isLicensesPresented = false
        isPaywallPresented = false
        if (troubleshooting != null) {
            troubleshooting = null
            updateScreenModels()
        }
    }

    // Settings and the paywall

    /** The gear on the remote. */
    fun openSettings() {
        if (mutableState.value.screen !is AppRoute.Remote) return
        isSettingsPresented = true
        publish()
    }

    fun closeSettings() {
        isSettingsPresented = false
        isLicensesPresented = false
        isPaywallPresented = false
        publish()
    }

    /** "Licenses" in Settings. */
    fun openLicenses() {
        if (!isSettingsPresented) return
        isLicensesPresented = true
        publish()
    }

    fun closeLicenses() {
        isLicensesPresented = false
        publish()
    }

    /** Opens the closable paywall during the free window (the banner, Settings). */
    fun openPaywall(reason: PaywallShowReason) {
        if (account == null || isPaywallPresented) return
        isPaywallPresented = true
        analytics.record(UsageEvent.PaywallShown(reason))
        publish()
    }

    fun closePaywall() {
        isPaywallPresented = false
        publish()
    }

    // Screen models

    /** The first run's model (the onboarding route). */
    fun onboardingModel(): OnboardingViewModel = routeModel(AppRoute.Onboarding.stateKey) {
        OnboardingViewModel(
            store = environment.onboardingProgress,
            discovery = environment.discoveryDependencies(),
            isSignedIn = { session.isSignedIn },
            // Asked in every storefront after sign-in (ADR 0004); nothing is recorded before the answer.
            analyticsConsent = analytics.consentPrompt,
            needsLocalNetworkRequest = environment.platform.needsLocalNetworkRequest,
        )
    }

    /** The TV list of [route] (onboarding's, or the add-a-TV list). */
    fun discoveryListModel(route: AppRoute): DiscoveryListViewModel = routeModel(route.stateKey) {
        DiscoveryListViewModel(environment.discoveryDependencies())
    }

    /** Sign-in on [route] (its own route, or onboarding's step). */
    fun signInModel(route: AppRoute): SignInViewModel = routeModel(route.stateKey) {
        SignInViewModel(session, locale = { AppLanguages.shown(AppCompatLanguages()) })
    }

    /** The pairing of [device], through a controller the session manager makes on the first attempt. */
    fun pairingModel(device: TVDevice): PairingViewModel = routeModel(AppRoute.Pairing(device).stateKey) {
        PairingViewModel(device, pairingAttempt(device).connection)
    }

    /** "Test again" in the pairing screen's troubleshooting: the TV settings check connects the pairing's controller. */
    fun pairingTroubleshootingTest(device: TVDevice): suspend (TroubleshootingTopic) -> TroubleshootingTestResult {
        val attempt = pairingAttempt(device)
        val checks = environment.troubleshootingChecks(connectWithoutPairing = { attempt.connectWithoutPairing() })
        return { topic -> checks.run(topic, device) }
    }

    private fun pairingAttempt(device: TVDevice): PairingAttempt =
        pairing?.takeIf { it.device.id == device.id }
            ?: PairingAttempt(device, tv.sessions, tv.credentials, record = analytics::record, timeSource = timeSource)
                .also { pairing = it }

    /**
     * The remote of [device]. Commands go through the session manager; troubleshooting and pairing again
     * leave the remote through `onRoute`.
     */
    fun remoteModel(device: TVDevice): RemoteViewModel = routeModel(AppRoute.Remote(device).stateKey) {
        RemoteViewModel(device, sink = SessionCommandSink(tv.sessions)).also { remote ->
            remote.onRoute = { route -> open(route, remote.state.value.device) }
        }
    }

    /** The settings screen's model, which the locked paywall shares for its account dialogs. */
    fun settingsModel(): SettingsViewModel = routeModel(APP_KEY) {
        SettingsViewModel(
            session = session,
            appVersion = AppVersionInfo(
                name = environment.configuration.appName,
                version = environment.configuration.appVersion,
                build = environment.configuration.buildNumber,
            ),
            links = environment.settingsLinks,
            languages = AppCompatLanguages(),
            usageSharing = UsageSharingSetting(isOn = { analytics.consent.isSharing }, record = analytics::setSharing),
            rateApp = environment.openPlayListing,
        )
    }

    /** The plan section in Settings; null until the account's store is made. */
    fun planModel(): PlanViewModel? {
        val account = account ?: return null
        return routeModel(APP_KEY) {
            PlanViewModel(
                access = account.access.status,
                actions = SubscriptionActions(
                    openPaywall = { openPaywall(PaywallShowReason.Settings) },
                    restorePurchases = {
                        account.access.linkPurchases()
                        account.purchases.restore().also { account.access.apply(it) }
                    },
                    manageSubscription = environment.platform.manageSubscription,
                ),
            )
        }
    }

    /** The paywall's model, the closable and the hard paywall's; null until the account's store is made. */
    fun paywallModel(): PaywallViewModel? {
        val account = account ?: return null
        val factory = PaywallViewModel.factory(
            purchases = PurchaseRecorder(account.purchases, analytics::record),
            onEntitlementChange = { account.access.apply(it) },
            linkPurchases = { account.access.linkPurchases() },
        )
        return ViewModelProvider.create(stores.owner(APP_KEY), factory)[PaywallViewModel::class]
    }

    /** The troubleshooting center's model for [request]. */
    fun troubleshootingModel(request: TroubleshootingRequest): TroubleshootingViewModel {
        val checks = environment.troubleshootingChecks()
        val device = request.device
        val factory = TroubleshootingViewModel.factory(request.context, test = { topic -> checks.run(topic, device) })
        return ViewModelProvider.create(stores.owner(request.stateKey), factory)[TroubleshootingViewModel::class]
    }

    private inline fun <reified T : ViewModel> routeModel(key: String, noinline make: () -> T): T =
        ViewModelProvider.create(stores.owner(key), viewModelFactory { initializer { make() } })[T::class]

    // TVs

    /** A TV picked from the TV list or typed in: pairs it, under the id it had before when it was saved. */
    fun chooseTV(device: TVDevice) {
        viewModelScope.launch {
            val id = orNullOnFailure { tv.devices.rememberedId(device) }
            handle(AppEvent.DeviceChosen(if (id != null) device.copy(id = id) else device))
        }
    }

    /** Switches the remote to another saved TV (the TV menu), which becomes the last used one. */
    fun selectTV(device: TVDevice) {
        val route = flow?.route as? AppRoute.Remote ?: return
        if (route.device.id == device.id) return
        handle(AppEvent.TvSelected(device))
        viewModelScope.launch { orNullOnFailure { tv.devices.markUsed(device.id) } }
    }

    /** "Add a TV" in the TV menu. */
    fun addTV() = handle(AppEvent.AddTv)

    /** Closes the add-a-TV list, back to the last TV's remote. */
    fun cancelSetup() = handle(AppEvent.SetupCancelled)

    /** The pairing screen closed without a paired TV. */
    fun cancelPairing() = handle(AppEvent.PairingCancelled)

    /**
     * The pairing on screen succeeded: the TV is saved and used last, then the session manager takes over
     * its connection (the TV shows no second prompt) from the saved copy, and the remote opens. Saving
     * comes first: the session saves what the TV reports only for a saved TV.
     */
    fun pairingSucceeded() {
        val route = flow?.route as? AppRoute.Pairing ?: return
        val controller = pairing?.takeIf { it.device.id == route.device.id }?.controller() ?: return
        viewModelScope.launch {
            var paired = controller.device
            orNullOnFailure { tv.devices.save(paired) }?.let { saved ->
                paired = saved
                orNullOnFailure { tv.devices.markUsed(saved.id) }
            }
            // A failure shows in the session state, which the remote follows.
            orNullOnFailure { tv.sessions.adopt(controller) }
            val current = flow?.route as? AppRoute.Pairing ?: return@launch
            if (current.device.id != route.device.id) return@launch
            // The session took what the TV reported about itself (its name, MAC address, hardware ids).
            tv.sessions.state.value.device?.takeIf { it.id == paired.id }?.let { paired = it }
            handle(AppEvent.Paired(paired))
        }
    }

    /** Discovery's "Try the Demo TV": its remote opens, and the Demo TV is saved and used last. */
    fun startDemo() {
        val demo = environment.demoDevice()
        handle(AppEvent.DemoChosen(demo))
        val route = flow?.route as? AppRoute.Remote ?: return
        if (route.device.id != demo.id) return
        analytics.record(UsageEvent.DemoStarted)
        viewModelScope.launch {
            orNullOnFailure { tv.devices.save(demo) }
            orNullOnFailure { tv.devices.markUsed(demo.id) }
        }
    }

    /**
     * Connects to the remote's TV and keeps the remote current while it shows (the remote screen's
     * effect): a returning user's TV, a TV picked from the menu, or the TV that was just paired, which the
     * session manager already holds, so it is not connected twice. Records `command_failed` for each
     * failed command on a real TV.
     */
    suspend fun runRemote(remote: RemoteViewModel) {
        coroutineScope {
            launch { remote.followSession(tv.sessions.state) }
            launch { followCommandFailures(remote) }
            // A failure shows in the session state, which the remote follows.
            orNullOnFailure { tv.sessions.connect(remote.state.value.device) }
        }
    }

    private suspend fun followCommandFailures(remote: RemoteViewModel) {
        var failures = remote.state.value.failureCount
        remote.state.collect { state ->
            if (state.failureCount > failures) {
                val issue = state.toast?.issue
                if (issue != null && state.device.tvProtocol != TVProtocol.Demo) {
                    analytics.record(UsageEvent.CommandFailed(state.device.tvProtocol, issue))
                }
            }
            failures = state.failureCount
        }
    }

    /** The remote asked for troubleshooting or pairing again, about its TV as the session sees it now. */
    private fun open(route: RemoteRoute, device: TVDevice) {
        when (route) {
            is RemoteRoute.Troubleshooting -> openTroubleshooting(
                TroubleshootingContext(TroubleshootingContext.EntryPoint.Remote, route.tvProtocol, route.error),
                device,
            )
            is RemoteRoute.PairAgain -> viewModelScope.launch { pairAgain(device) }
        }
    }

    /**
     * Pairs the remote's TV again (spec §8.3 "Pair again"): the session lets it go and the pairing screen
     * connects with the TV's stored secrets. A TV that still accepts them connects without a prompt; one
     * that does not asks again, and its adapter replaces them only once the new pairing succeeds.
     */
    private suspend fun pairAgain(device: TVDevice) {
        if (flow?.route !is AppRoute.Remote) return
        tv.sessions.disconnect()
        handle(AppEvent.PairAgain(device))
    }

    // Troubleshooting

    /**
     * Discovery asked for help: the troubleshooting center with the steps for its reason. About a TV that
     * does not respond, "Test again" asks that TV (#48).
     */
    fun requestHelp(request: DiscoveryHelpRequest) {
        val context = TroubleshootingContext(TroubleshootingContext.EntryPoint.Discovery, request.tvProtocol, request.issue)
        openTroubleshooting(context, request.device)
    }

    private fun openTroubleshooting(context: TroubleshootingContext, device: TVDevice?) {
        troubleshooting = TroubleshootingRequest(nextTroubleshootingId++, context, device)
        updateScreenModels()
        publish()
    }

    /** The troubleshooting center closed; [handOff] is what its button asked for, if anything. */
    fun closeTroubleshooting(handOff: TroubleshootingHandOff? = null) {
        if (troubleshooting == null) return
        troubleshooting = null
        updateScreenModels()
        publish()
        when (handOff) {
            is TroubleshootingHandOff.PairAgain -> viewModelScope.launch { pairAgain(handOff.device) }
            TroubleshootingHandOff.EnterIpAddress -> enterIpAddress()
            null -> Unit
        }
    }

    /**
     * Opens manual address entry in the TV list on screen; from the remote, in the add-a-TV list (a TV
     * whose address changed is found again with its saved id).
     */
    private fun enterIpAddress() {
        if (flow?.route is AppRoute.Remote) handle(AppEvent.AddTv)
        val route = flow?.route ?: return
        if (route == AppRoute.Onboarding || route == AppRoute.Setup) discoveryListModel(route).showManualEntry()
    }

    override fun onCleared() {
        stores.clear()
    }

    companion object {
        /** The longest the splash screen waits for the configuration cache and the account's access. */
        val LOCAL_STATE_LIMIT = 600.milliseconds

        /** The key of the app's own screen state in [RouteStores]: Settings, the plan and the paywall. */
        const val APP_KEY: String = "app"

        /**
         * Whether the store stays on the account that signed out: only after the user's own sign-out, so
         * that RevenueCat makes no anonymous customer before the next sign-in (#15).
         */
        fun keepsStoreLinked(reason: SignOutReason?): Boolean = reason == SignOutReason.UserInitiated

        /** Creates the activity's model over the process's [environment]. */
        fun factory(environment: AppEnvironment) = viewModelFactory {
            initializer { AppModel(environment) }
        }
    }
}
