package app.telemote

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The merged manifest asks only for what the app uses: every permission matches the Data safety
 * answers in `store/play/README.md`, so a library that adds one fails here first.
 */
@RunWith(AndroidJUnit4::class)
class ManifestTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val requestedPermissions: Set<String>
        get() = context.packageManager
            .getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions
            .orEmpty()
            .toSet()

    @Test
    fun asksOnlyForThePermissionsTheAppUses() {
        // androidx.core's signature permission for the app's own receivers: nothing the user grants.
        val ownReceivers = "${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        assertEquals(
            setOf(
                "android.permission.INTERNET",
                "android.permission.ACCESS_NETWORK_STATE",
                "android.permission.ACCESS_WIFI_STATE",
                "android.permission.CHANGE_WIFI_MULTICAST_STATE",
                "android.permission.ACCESS_LOCAL_NETWORK",
                // RevenueCat's Play Billing (the annual subscription).
                "com.android.vending.BILLING",
            ),
            requestedPermissions - ownReceivers,
        )
    }

    @Test
    fun neverAsksForTheAdvertisingId() {
        assertFalse("com.google.android.gms.permission.AD_ID" in requestedPermissions)
    }

    @Test
    fun keepsTheAppsDataOutOfBackups() {
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
    }

    @Test
    fun theLauncherOpensTheMainActivity() {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        assertEquals(MainActivity::class.java.name, launch?.component?.className)
    }
}
