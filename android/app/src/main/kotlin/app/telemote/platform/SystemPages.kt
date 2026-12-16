package app.telemote.platform

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.net.toUri
import java.net.URI

/**
 * Pages outside the app that features open through injected callbacks: the app's own page in the
 * system settings (the local network permission), its language page, the Google Play listing and
 * web or mail links. Each returns false when nothing on the device can show the page.
 */
class SystemPages(private val context: Context) {
    /** Settings > Apps > Telemote, where the user grants a permission they declined before. */
    fun openAppSettings(): Boolean = start(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
    )

    /**
     * The app's language page (Android 13 and later keep the per-app language in the system).
     * Before Android 13 there is none: false, and the app offers its own language list instead.
     */
    fun openAppLanguageSettings(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return start(Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null)))
    }

    /**
     * The app's Google Play listing: in the Play Store app when there is one, else in the browser.
     */
    fun openPlayListing(storeApp: URI?, web: URI?): Boolean {
        if (storeApp != null && start(Intent(Intent.ACTION_VIEW, storeApp.toString().toUri()).setPackage(PLAY_STORE))) {
            return true
        }
        return web != null && open(web)
    }

    /** A web page or a `mailto:` link, in whatever app handles it. */
    fun open(uri: URI): Boolean = start(Intent(Intent.ACTION_VIEW, uri.toString().toUri()))

    private fun start(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private companion object {
        const val PLAY_STORE = "com.android.vending"
    }
}
