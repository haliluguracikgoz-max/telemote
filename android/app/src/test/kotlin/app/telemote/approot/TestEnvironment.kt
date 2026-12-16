package app.telemote.approot

import android.content.Context
import app.telemote.analytics.InMemoryUsageSharingChoiceStore
import app.telemote.analytics.UsageAnalytics
import app.telemote.analytics.UsageSharingConsent
import app.telemote.analytics.asTelemetrySender
import app.telemote.backend.BackendClient
import app.telemote.backend.BackendConfiguration
import app.telemote.backend.InMemoryTokenStore
import app.telemote.entitlements.AccessCacheStoring
import app.telemote.entitlements.AccessClock
import app.telemote.entitlements.AccessService
import app.telemote.entitlements.InMemoryAccessCache
import app.telemote.entitlements.PurchaseProviding
import app.telemote.entitlements.SystemAccessClock
import app.telemote.entitlements.UnavailablePurchases
import app.telemote.features.onboarding.InMemoryOnboardingProgressStore
import app.telemote.features.onboarding.OnboardingProgressStore
import app.telemote.platform.SystemPages
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * The composition root of a test: the live configuration's values, nothing on disk, and whatever
 * services it swaps in. Its work runs on the main thread (Robolectric's main looper, or the test's
 * main dispatcher) unless a test passes its own [scope] and [io].
 */
internal fun testEnvironment(
    context: Context,
    backend: BackendClient = offlineBackend(),
    remoteConfig: RemoteConfigStore = RemoteConfigStore(file = null),
    usageSharing: UsageSharingConsent.Answer? = null,
    onboardingProgress: OnboardingProgressStore = InMemoryOnboardingProgressStore(),
    purchases: PurchaseProviding = UnavailablePurchases(),
    accessCache: AccessCacheStoring = InMemoryAccessCache(),
    accessClock: AccessClock = SystemAccessClock(),
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
    io: CoroutineDispatcher = Dispatchers.Main,
): AppEnvironment {
    val configuration = testConfiguration()
    val serverTime = ServerTime()
    return AppEnvironment(
        configuration = configuration,
        systemPages = SystemPages(context),
        backend = backend,
        remoteConfig = remoteConfig,
        analytics = UsageAnalytics(
            consent = UsageSharingConsent(InMemoryUsageSharingChoiceStore(usageSharing)),
            sender = backend.asTelemetrySender(),
            client = backend.telemetryClient(osVersion = "17", environment = null, locale = "en"),
            queueFile = null,
            serverNow = serverTime::now,
            scope = scope,
            dispatcher = io,
        ),
        onboardingProgress = onboardingProgress,
        makeAccount = { userId ->
            AccountServices(
                purchases = purchases,
                access = AccessService(purchases, accessCache, accessClock, userId, scope, io),
            )
        },
        serverTime = serverTime,
        scope = scope,
        io = io,
    )
}

/** The configuration of a release build, version 0.1.0 (1). */
internal fun testConfiguration(): AppConfiguration = AppConfiguration.fromBuildValues(
    apiBaseUrl = "https://api.telemote.help",
    supportEmail = "support@telemote.help",
    privacyUrl = "https://www.telemote.help/privacy/",
    termsUrl = "https://www.telemote.help/terms/",
    revenueCatApiKey = "",
    applicationId = "app.telemote",
    appName = "Telemote",
    appVersion = "0.1.0",
    buildNumber = "1",
)

/** A backend whose every call fails at once with an invalid configuration, before any network. */
internal fun offlineBackend(): BackendClient =
    BackendClient(BackendConfiguration(baseUrl = "", appVersion = "0.1.0", build = "1"), InMemoryTokenStore())
