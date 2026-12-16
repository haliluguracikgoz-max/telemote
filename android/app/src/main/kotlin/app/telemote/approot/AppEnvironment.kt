package app.telemote.approot

import android.content.Context
import app.telemote.BuildConfig
import app.telemote.R
import app.telemote.platform.SystemPages

/**
 * The composition root (manual dependency injection, ADR 0005): one per process, held by
 * `TelemoteApplication`. Every service is created once here and handed to the screens that need
 * it; features never build their own. A port of the iOS `AppEnvironment`: the services join as
 * their modules land.
 */
class AppEnvironment(
    val configuration: AppConfiguration,
    val systemPages: SystemPages,
) {
    companion object {
        /** The services of the running app. */
        fun live(context: Context): AppEnvironment {
            val application = context.applicationContext
            return AppEnvironment(
                configuration = AppConfiguration.fromBuildValues(
                    apiBaseUrl = BuildConfig.API_BASE_URL,
                    supportEmail = BuildConfig.SUPPORT_EMAIL,
                    privacyUrl = BuildConfig.PRIVACY_URL,
                    termsUrl = BuildConfig.TERMS_URL,
                    revenueCatApiKey = BuildConfig.REVENUECAT_API_KEY,
                    applicationId = BuildConfig.APPLICATION_ID,
                    appName = application.getString(R.string.app_name),
                    appVersion = BuildConfig.VERSION_NAME,
                    buildNumber = BuildConfig.VERSION_CODE.toString(),
                ),
                systemPages = SystemPages(application),
            )
        }
    }
}
