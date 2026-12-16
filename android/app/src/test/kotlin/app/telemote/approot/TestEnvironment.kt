package app.telemote.approot

import android.content.Context
import app.telemote.backend.BackendClient
import app.telemote.backend.BackendConfiguration
import app.telemote.backend.InMemoryTokenStore
import app.telemote.platform.SystemPages

/** The composition root of a test: the live configuration's values, and whatever services it swaps in. */
internal fun testEnvironment(
    context: Context,
    backend: BackendClient = offlineBackend(),
    remoteConfig: RemoteConfigStore = RemoteConfigStore(file = null),
): AppEnvironment = AppEnvironment(
    configuration = testConfiguration(),
    systemPages = SystemPages(context),
    backend = backend,
    remoteConfig = remoteConfig,
)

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
