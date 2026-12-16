package app.telemote.approot

import android.content.Context
import app.telemote.BuildConfig
import app.telemote.R
import app.telemote.backend.BackendClient
import app.telemote.backend.BackendConfiguration
import app.telemote.backend.EncryptedTokenStore
import app.telemote.platform.SystemPages
import java.io.File

/**
 * The composition root (manual dependency injection, ADR 0005): one per process, held by
 * `TelemoteApplication`. Every service is created once here and handed to the screens that need
 * it; features never build their own. A port of the iOS `AppEnvironment`: the services join as
 * their modules land. Creating it touches neither the disk nor the network.
 */
class AppEnvironment(
    val configuration: AppConfiguration,
    val systemPages: SystemPages,
    /** The Railway backend (`docs/API.md`): sign-in, the account, the remote configuration. */
    val backend: BackendClient,
    /** The remote configuration, cached for offline launches; also the brands' kill switches. */
    val remoteConfig: RemoteConfigStore,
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

    companion object {
        /** The services of the running app. */
        fun live(context: Context): AppEnvironment {
            val application = context.applicationContext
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
            return AppEnvironment(
                configuration = configuration,
                systemPages = SystemPages(application),
                backend = backend,
                remoteConfig = RemoteConfigStore(File(application.noBackupFilesDir, REMOTE_CONFIG_FILE)),
            )
        }

        /** The cached remote configuration, under `noBackupFilesDir`. */
        const val REMOTE_CONFIG_FILE = "telemote/remote-config.json"
    }
}
