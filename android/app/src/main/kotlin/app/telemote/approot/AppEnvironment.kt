package app.telemote.approot

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import app.telemote.BuildConfig
import app.telemote.R
import app.telemote.analytics.SharedPreferencesUsageSharingChoiceStore
import app.telemote.analytics.UsageAnalytics
import app.telemote.analytics.UsageSharingConsent
import app.telemote.analytics.asTelemetrySender
import app.telemote.backend.BackendClient
import app.telemote.backend.BackendConfiguration
import app.telemote.backend.EncryptedTokenStore
import app.telemote.backend.TelemetryClient
import app.telemote.entitlements.AccessService
import app.telemote.entitlements.ResumedActivityTracker
import app.telemote.features.onboarding.OnboardingProgressStore
import app.telemote.features.onboarding.SharedPreferencesOnboardingProgressStore
import app.telemote.features.paywall.PaywallLinks
import app.telemote.platform.SystemPages
import java.io.File
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/**
 * The composition root (manual dependency injection, ADR 0005): one per process, held by
 * `TelemoteApplication`. Every service is created once here and handed to the screens that need it;
 * features never build their own. A port of the iOS `AppEnvironment`: the services join as their
 * modules land. Creating it reads small preference files only; the store and the access service wait
 * for the stored session ([account]).
 *
 * @param makeAccount makes the store and the access service for the account signed in at launch (null
 *   when signed out). Called once, off the main thread.
 * @param scope the process's scope: work that outlives every screen (sending usage events, the
 *   access service, sign-out and account deletion).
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
    private val makeAccount: (signedInUserId: String?) -> AccountServices,
    /** The server clock's time for usage events; it follows the access service once [account] made it. */
    val serverTime: ServerTime,
    val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) {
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

    companion object {
        /** The services of the running app. */
        fun live(application: Application): AppEnvironment {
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
            val backend = BackendClient(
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
                    locale = appLanguage(application),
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
                remoteConfig = RemoteConfigStore(File(application.noBackupFilesDir, REMOTE_CONFIG_FILE)),
                analytics = analytics,
                onboardingProgress = SharedPreferencesOnboardingProgressStore(
                    application.getSharedPreferences(SharedPreferencesOnboardingProgressStore.PREFERENCES_NAME, Context.MODE_PRIVATE),
                ),
                makeAccount = { userId ->
                    val purchases = PurchaseServices.make(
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

        /** The app's languages (`shared/i18n`): the `locale` of usage events. */
        private val APP_LANGUAGES = setOf("en", "fr", "es", "tr", "ar")

        /** The language the app shows: the one chosen in the app or the system's, `en` when the app does not have it. */
        private fun appLanguage(context: Context): String {
            val chosen = AppCompatDelegate.getApplicationLocales()[0]
            val language = (chosen ?: context.resources.configuration.locales[0])?.language
            return language?.takeIf { it in APP_LANGUAGES } ?: "en"
        }
    }
}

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
