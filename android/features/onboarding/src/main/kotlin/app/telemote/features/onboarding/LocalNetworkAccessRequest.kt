package app.telemote.features.onboarding

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

/**
 * The local network permission of Android 17 and later, `ACCESS_LOCAL_NETWORK`, which Settings shows
 * as "Nearby devices". Earlier versions need no permission for the local network.
 *
 * The app builds the onboarding flow's `needsLocalNetworkRequest` from it:
 * `OnboardingViewModel(..., needsLocalNetworkRequest = { LocalNetworkPermissionCheck.needsRequest(context) })`.
 */
object LocalNetworkPermissionCheck {
    /** The runtime permission. Declared in the app's manifest. */
    @SuppressLint("InlinedApi")
    const val PERMISSION: String = Manifest.permission.ACCESS_LOCAL_NETWORK

    /** Android 17 (API 37) and later ask for local network access at run time. */
    @SuppressLint("InlinedApi")
    fun isRequired(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt >= Build.VERSION_CODES.CINNAMON_BUN

    /** True when the app may use the local network: an earlier Android, or the permission is granted. */
    fun isGranted(context: Context, sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        !isRequired(sdkInt) || context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** True while the app must still ask for local network access. */
    fun needsRequest(context: Context, sdkInt: Int = Build.VERSION.SDK_INT): Boolean = !isGranted(context, sdkInt)
}

/**
 * Asks for local network access where Android needs it, then calls [onFinished] whatever the answer
 * (discovery reports a refusal itself). Without a request to make, [onFinished] runs at once. The
 * system shows no dialog once the user refused twice; the request then ends right away.
 */
@Composable
internal fun rememberLocalNetworkPermissionRequest(onFinished: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val finish by rememberUpdatedState(onFinished)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { finish() }
    return remember(context, launcher) {
        {
            if (LocalNetworkPermissionCheck.needsRequest(context)) {
                launcher.launch(LocalNetworkPermissionCheck.PERMISSION)
            } else {
                finish()
            }
        }
    }
}

/** The app's page in the Settings app, where "Nearby devices" access is turned on. */
internal object AppSettings {
    fun open(context: Context) {
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        if (start(context, details)) return
        // A device without the App info page still has Settings.
        start(context, Intent(Settings.ACTION_SETTINGS))
    }

    private fun start(context: Context, intent: Intent): Boolean {
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (exception: ActivityNotFoundException) {
            false
        }
    }
}
