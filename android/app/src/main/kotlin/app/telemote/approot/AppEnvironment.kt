package app.telemote.approot

import android.app.Application
import android.content.Context
import android.os.Build
import app.telemote.BuildConfig
import app.telemote.R
import app.telemote.analytics.SharedPreferencesUsageSharingChoiceStore
import app.telemote.analytics.UsageAnalytics
import app.telemote.analytics.UsageSharingConsent
import app.telemote.analytics.asTelemetrySender
import app.telemote.backend.BackendClient
import app.telemote.backend.BackendConfiguration
import app.telemote.backend.EncryptedTokenStore
import app.telemote.backend.SessionChange
import app.telemote.backend.TelemetryClient
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.core.android.ProcessLifecycleHook
import app.telemote.entitlements.AccessService
import app.telemote.entitlements.PurchaseProviding
import app.telemote.entitlements.ResumedActivityTracker
import app.telemote.features.auth.SessionModel
import app.telemote.features.auth.asAuthService
import app.telemote.features.onboarding.LocalNetworkPermissionCheck
import app.telemote.features.onboarding.OnboardingProgress
import app.telemote.features.onboarding.OnboardingProgressStore
import app.telemote.features.onboarding.SharedPreferencesOnboardingProgressStore
import app.telemote.features.onboarding.discovery.DiscoveryDependencies
import app.telemote.features.paywall.ManageSubscriptionPage
import app.telemote.features.paywall.PaywallLinks
import app.telemote.features.settings.AppCompatLanguages
import app.telemote.features.settings.AppLanguages
import app.telemote.features.settings.SettingsLinks
import app.telemote.platform.AppResources
import app.telemote.platform.ClientName
import app.telemote.platform.NetworkChanges
import app.telemote.platform.ProcessForeground
import app.telemote.platform.SystemPages
import app.telemote.platform.VpnStatus
import app.telemote.protocols.demotv.DemoTvController
import java.io.File
import java.time.Clock
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/**
 * The composition root (manual dependency injection, ADR 0005): one per process, held by
 * `TelemoteApplication`. Every service is created once here and handed to the screens that need it;
 * features never build their own. A port of the iOS `AppEnvironment`. Creating it reads small
 * preference files only; the store and the access service wait for the stored session ([account]),
 * and [start] begins the process's background work.
 *
 * @param makeAccount makes the store and the access service for the account signed in at launch (null
 *   when signed out). Called once, off the main thread.
 * @param scope the process's scope, on `Dispatchers.Default`: work that outlives every screen (the
 *   TV session, sending usage events, the access service, sign-out and account deletion).
 * @param io where file and network work runs.
 */
class AppEnvironment(
    val configuration: AppConfiguration,
    val systemPages: SystemPages,
    /** The Railway backend (`docs/API.md`): sign-in, the account, the remote configuration. */
    val backend: BackendClient,
    /** The remote configuration, cached for offline launches; also the brands' kill switches. */
    val remoteConfig: RemoteConfigStore,
    /** Consented usage events (ADR 0004): onboarding's question, the Settings switch and every event go through it. */
    val analytics: UsageAnalytics,
    /** What the first run has shown, so each step appears once. */
    val onboardingProgress: OnboardingProgressStore,
    /** The saved TVs, their secrets, the session with the active TV and discovery. */
    val tv: TVServices,
    val platform: PlatformServices,
    private val makeAccount: (signedInUserId: String?) -> AccountServices,
    /** The server clock's time for usage events; it follows the access service once [account] made it. */
    val serverTime: ServerTime,
    val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) {
    /** The scope of the session model, which is used on the main thread; it lives as long as [scope]. */
    private val mainScope = CoroutineScope(scope.coroutineContext + Dispatchers.Main.immediate)

    /**
     * Who is signed in: one per process, used on the main thread. Sign-out and account deletion run in
     * the process's scope, so leaving the screen that started them does not stop them.
     */
    val session: SessionModel = SessionModel(backend.asAuthService(), mainScope, wipeLocalData = { wipeLocalData() })

    private val started = AtomicBoolean(false)

    /**
     * Opens the app's Google Play listing (the update screen, "Rate Telemote"); null when this build
     * has no listing to open.
     */
    val openPlayListing: (() -> Unit)? =
        if (configuration.playStoreAppUri == null && configuration.playListingUrl == null) {
            null
        } else {
            { systemPages.openPlayListing(configuration.playStoreAppUri, configuration.playListingUrl) }
        }

    /** The paywall's Terms of Use, Privacy Policy and support links. */
    val paywallLinks: PaywallLinks = PaywallLinks(
        terms = configuration.termsUrl?.toString(),
        privacy = configuration.privacyUrl?.toString(),
        support = configuration.supportMailUri?.toString(),
    )

    /** The settings screen's Privacy Policy, Terms of Use and support links. */
    val settingsLinks: SettingsLinks = SettingsLinks(
        privacyPolicy = configuration.privacyUrl,
        termsOfUse = configuration.termsUrl,
        support = configuration.supportMailUri,
    )

    private val accountServices: Deferred<AccountServices> = scope.async(io, start = CoroutineStart.LAZY) {
        // Read without the network; a session that cannot be read counts as none, as for the session model.
        val stored = backend.storedUser()
        val services = makeAccount(stored?.id)
        if (stored != null) {
            // The stored session's free window and server clock: known offline, even without a cache.
            services.access.sync(stored, backend.storedServerTime())
        }
        services.access.start()
        serverTime.follow(services.access)
        services
    }

    /**
     * The store and the signed-in account's access, made on first use from the stored session and kept
     * for the process. The launch waits for it behind the splash screen.
     */
    suspend fun account(): AccountServices = accountServices.await()

    /**
     * Starts the process's background work, once (later calls do nothing): the account's updates from
     * the backend reach the access service, and the session model restores the stored session,
     * refreshes it and follows its changes. Call it from the main thread.
     */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        // Subscribed before the session refresh starts, so its answer is not missed: every response
        // brings the account's free window and the server clock.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            backend.sessionChanges.collect { change ->
                if (change is SessionChange.Synced) account().access.sync(change.user, change.serverTime)
            }
        }
        mainScope.launch { session.run() }
    }

    /**
     * Removes everything the app keeps on this phone after the account was deleted (the session model
     * calls it once the server deleted the account): the usage events waiting to be sent, the
     * connection to the TV, the saved TVs with their secrets and the client identities, and the
     * first-run progress. The usage-sharing answer and the cached remote configuration stay: device
     * settings without personal data. The access service forgets the account when the app follows the
     * sign-out.
     */
    suspend fun wipeLocalData() {
        analytics.discardQueued()
        tv.removeAll()
        onboardingProgress.save(OnboardingProgress())
    }

    /** The Demo TV's record, named in the language the user sees now. */
    fun demoDevice(): TVDevice = DemoTvController.makeDevice(platform.demoName())

    /**
     * The TV the remote opens with at launch: the last used saved TV, the Demo TV named in the current
     * language. Read once the saved TVs are loaded.
     */
    fun launchDevice(): TVDevice? {
        val device = tv.devices.saved.value.lastUsed ?: return null
        return if (device.tvProtocol == TVProtocol.Demo) demoDevice() else device
    }

    /** What the TV lists need: the TVs discovery finds, the brands it offers and the Demo TV. */
    fun discoveryDependencies(): DiscoveryDependencies = DiscoveryDependencies(
        discovery = tv.discovery,
        supportedProtocols = tv.supportedProtocols(remoteConfig::isDisabledNow),
        isDemoAvailable = tv.isDemoAvailable,
        isInForeground = platform.foreground(),
    )

    /** "Test again" in the troubleshooting center; [connectWithoutPairing] for a TV being paired. */
    fun troubleshootingChecks(connectWithoutPairing: (suspend () -> Unit)? = null): TroubleshootingChecks =
        TroubleshootingChecks(
            sessions = tv.sessions,
            discovery = tv.discovery,
            isVpnActive = platform.isVpnActive,
            hasLocalNetworkAccess = platform.hasLocalNetworkAccess,
            connectWithoutPairing = connectWithoutPairing,
        )

    companion object {
        /**
         * The services of the running app. Call it on the main thread (it hooks the process lifecycle).
         * [overrides] swaps in a debug build's local account (`DebugTelemoteApplication`); release builds
         * pass none.
         */
        fun live(application: Application, overrides: LiveOverrides = LiveOverrides()): AppEnvironment {
            val configuration = AppConfiguration.fromBuildValues(
                apiBaseUrl = BuildConfig.API_BASE_URL,
                supportEmail = BuildConfig.SUPPORT_EMAIL,
                privacyUrl = BuildConfig.PRIVACY_URL,
                termsUrl = BuildConfig.TERMS_URL,
                revenueCatApiKey = BuildConfig.REVENUECAT_API_KEY,
                applicationId = BuildConfig.APPLICATION_ID,
                appName = application.getString(R.string.app_name),
                appVersion = BuildConfig.VERSION_NAME,
                buildNumber = BuildConfig.VERSION_CODE.toString(),
            )
            // A base URL the client cannot use fails each call with InvalidConfiguration; the app
            // still starts and says it cannot reach the server.
            val backend = overrides.backend ?: BackendClient(
                configuration = BackendConfiguration(
                    baseUrl = BuildConfig.API_BASE_URL,
                    appVersion = configuration.appVersion,
                    build = configuration.buildNumber,
                ),
                tokenStore = EncryptedTokenStore.create(application),
            )
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val activities = ResumedActivityTracker()
            application.registerActivityLifecycleCallbacks(activities)
            val serverTime = ServerTime()
            val remoteConfig = RemoteConfigStore(File(application.noBackupFilesDir, REMOTE_CONFIG_FILE))
            val tv = TVServices.live(
                context = application,
                scope = scope,
                killSwitches = remoteConfig,
                clientName = ClientName.current(configuration.appName),
            )
            // The session lets the TV go a while after the app leaves the foreground and reconnects at
            // once when it comes back (spec §1: within 2 seconds).
            ProcessLifecycleHook.attach(tv.sessions, scope)
            val analytics = UsageAnalytics(
                consent = UsageSharingConsent(
                    SharedPreferencesUsageSharingChoiceStore(
                        application.getSharedPreferences(SharedPreferencesUsageSharingChoiceStore.PREFERENCES_NAME, Context.MODE_PRIVATE),
                    ),
                ),
                sender = backend.asTelemetrySender(),
                client = backend.telemetryClient(
                    osVersion = Build.VERSION.RELEASE,
                    environment = if (BuildConfig.DEBUG) TelemetryClient.Environment.Development else null,
                    locale = AppLanguages.shown(AppCompatLanguages()),
                ),
                queueFile = File(application.noBackupFilesDir, EVENT_QUEUE_FILE),
                serverNow = serverTime::now,
                scope = scope,
                dispatcher = Dispatchers.IO,
            )
            return AppEnvironment(
                configuration = configuration,
                systemPages = SystemPages(application),
                backend = backend,
                remoteConfig = remoteConfig,
                analytics = analytics,
                onboardingProgress = SharedPreferencesOnboardingProgressStore(
                    application.getSharedPreferences(SharedPreferencesOnboardingProgressStore.PREFERENCES_NAME, Context.MODE_PRIVATE),
                ),
                tv = tv,
                platform = PlatformServices(
                    demoName = { AppResources.localized(application).getString(app.telemote.l10n.R.string.demo_device_name) },
                    foreground = ProcessForeground::isInForeground,
                    networkPaths = { NetworkChanges.updates(application) },
                    isVpnActive = { VpnStatus.isActive(application) },
                    hasLocalNetworkAccess = { LocalNetworkPermissionCheck.isGranted(application) },
                    needsLocalNetworkRequest = { LocalNetworkPermissionCheck.needsRequest(application) },
                    manageSubscription = { ManageSubscriptionPage.open(application) },
                ),
                makeAccount = { userId ->
                    val purchases = overrides.purchases ?: PurchaseServices.make(
                        context = application,
                        apiKey = configuration.revenueCatApiKey,
                        allowsTestStore = BuildConfig.DEBUG,
                        appUserId = userId,
                        activity = activities::current,
                    )
                    AccountServices(
                        purchases = purchases,
                        access = PurchaseServices.makeAccessService(
                            purchases = purchases,
                            cacheFile = File(application.noBackupFilesDir, PurchaseServices.ACCESS_CACHE_FILE),
                            signedInUserId = userId,
                            scope = scope,
                            dispatcher = Dispatchers.IO,
                        ),
                    )
                },
                serverTime = serverTime,
                scope = scope,
                io = Dispatchers.IO,
            )
        }

        /** The cached remote configuration, under `noBackupFilesDir`. */
        const val REMOTE_CONFIG_FILE = "telemote/remote-config.json"

        /** The usage events waiting to be sent, under `noBackupFilesDir`. */
        const val EVENT_QUEUE_FILE = "telemote/analytics/events.json"
    }
}

/**
 * What a debug build swaps into the live composition root for manual checks without an emailed code
 * (`src/debug`, `DebugTelemoteApplication`); null keeps the live service.
 *
 * @property backend the backend client, with its stored session.
 * @property purchases the store, in place of RevenueCat.
 */
class LiveOverrides(val backend: BackendClient? = null, val purchases: PurchaseProviding? = null)

/**
 * The server clock's time (ADR 0002): the access service's estimate once it is known, the device
 * clock before (usage events recorded during the launch). Safe to read from any thread.
 */
class ServerTime(private val clock: Clock = Clock.systemUTC()) {
    @Volatile private var access: AccessService? = null

    fun now(): Instant = access?.serverNow() ?: Instant.now(clock)

    /** From now on the time is [access]'s estimate. */
    fun follow(access: AccessService) {
        this.access = access
    }
}
