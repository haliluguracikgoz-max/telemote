package app.telemote.approot

import android.content.Context
import app.telemote.analytics.InMemoryUsageSharingChoiceStore
import app.telemote.analytics.UsageAnalytics
import app.telemote.analytics.UsageSharingConsent
import app.telemote.analytics.asTelemetrySender
import app.telemote.backend.BackendClient
import app.telemote.backend.BackendConfiguration
import app.telemote.backend.BackendUser
import app.telemote.backend.InMemoryTokenStore
import app.telemote.backend.StoredSession
import app.telemote.core.DeviceRepository
import app.telemote.core.InMemoryCredentialStore
import app.telemote.core.InMemoryDeviceStore
import app.telemote.core.KillSwitchProvider
import app.telemote.core.SavedDevices
import app.telemote.core.SessionManager
import app.telemote.core.TVController
import app.telemote.core.TVControllerFactory
import app.telemote.core.TVDevice
import app.telemote.core.TVPresence
import app.telemote.core.TVProtocol
import app.telemote.core.testing.FakeFactory
import app.telemote.core.testing.FakeWaker
import app.telemote.entitlements.AccessCacheStoring
import app.telemote.entitlements.AccessClock
import app.telemote.entitlements.AccessService
import app.telemote.entitlements.InMemoryAccessCache
import app.telemote.entitlements.PurchaseProviding
import app.telemote.entitlements.SystemAccessClock
import app.telemote.entitlements.UnavailablePurchases
import app.telemote.features.onboarding.InMemoryOnboardingProgressStore
import app.telemote.features.onboarding.OnboardingProgressStore
import app.telemote.features.onboarding.discovery.StaticTVDiscovery
import app.telemote.features.onboarding.discovery.TVDiscovering
import app.telemote.platform.SystemPages
import app.telemote.protocols.demotv.DemoTvStation
import java.time.Duration
import java.time.Instant
import kotlin.time.TimeSource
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
    tvs: TestTVs = TestTVs(),
    platform: PlatformServices = testPlatform(context),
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
        tv = tvs.services(scope, killSwitches = remoteConfig),
        platform = platform,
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

/** What a test reads from the phone: in the foreground, no VPN, local network allowed, English Demo TV. */
internal fun testPlatform(context: Context): PlatformServices = PlatformServices(
    demoName = { context.getString(app.telemote.l10n.R.string.demo_device_name) },
)

/**
 * The TV side of a test: the saved TVs in memory, fake brand TVs ([fakes] connects each at once
 * unless a test registers a scripted one), the Demo TV of the shared station (the one its screen
 * draws), and the TV list's [discovery].
 *
 * @param presence hears the TVs that do not answer; without it they all look off.
 * @param timeSource the session's clock. A test that moves the main looper's time on passes the
 *   phone's clock, which moves with it.
 */
internal class TestTVs(
    saved: SavedDevices = SavedDevices(),
    val credentials: InMemoryCredentialStore = InMemoryCredentialStore(),
    val fakes: FakeFactory = FakeFactory(),
    val waker: FakeWaker = FakeWaker(),
    val discovery: TVDiscovering = StaticTVDiscovery(emptyList()),
    private val presence: TVPresence? = null,
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) {
    val store = InMemoryDeviceStore(saved)

    /** How many times the services removed every TV secret (account deletion). */
    @Volatile
    var secretRemovals: Int = 0
        private set

    fun services(scope: CoroutineScope, killSwitches: KillSwitchProvider): TVServices {
        val devices = DeviceRepository(store, credentials)
        return TVServices(
            credentials = credentials,
            devices = devices,
            sessions = SessionManager(TestControllerFactory(fakes), killSwitches, scope, waker, devices, presence, timeSource),
            discovery = discovery,
            protocols = PROTOCOLS,
            removeSecrets = { secretRemovals += 1 },
        )
    }

    companion object {
        /** The protocols of the shipping app, in its order. */
        val PROTOCOLS: Set<TVProtocol> = linkedSetOf(
            TVProtocol.RokuEcp,
            TVProtocol.AndroidTvRemote,
            TVProtocol.SamsungTizen,
            TVProtocol.LgWebOs,
            TVProtocol.Demo,
        )
    }
}

/** Brand TVs from [fakes]; the Demo TV from the shared station, as the app's factory makes it. */
internal class TestControllerFactory(private val fakes: FakeFactory) : TVControllerFactory {
    override suspend fun makeController(device: TVDevice): TVController =
        if (device.tvProtocol == TVProtocol.Demo) DemoTvStation.shared.controller(device) else fakes.makeController(device)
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
internal fun offlineBackend(session: StoredSession? = null): BackendClient =
    BackendClient(BackendConfiguration(baseUrl = "", appVersion = "0.1.0", build = "1"), InMemoryTokenStore(session))

/**
 * A session kept on this device for [user], valid for a year: the app opens signed in, and its
 * refresh fails offline (which keeps the session).
 */
internal fun storedSession(user: BackendUser = testUser()): StoredSession {
    val later = Instant.now().plus(Duration.ofDays(365))
    return StoredSession(
        accessToken = "test-access",
        refreshToken = "test-refresh",
        accessTokenExpiresAt = later,
        refreshTokenExpiresAt = later,
        user = user,
    )
}

/** An account whose free window started an hour ago and ends after [freeWindowLeft] (ADR 0002). */
internal fun testUser(id: String = "user-1", freeWindowLeft: Duration = Duration.ofHours(23)): BackendUser {
    val now = Instant.now()
    return BackendUser(
        id = id,
        email = "person@example.com",
        firstLoginAt = now.minus(Duration.ofHours(1)),
        trialEndsAt = now.plus(freeWindowLeft),
    )
}
