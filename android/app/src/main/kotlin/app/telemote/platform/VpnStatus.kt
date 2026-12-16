package app.telemote.platform

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** Whether a VPN carries the phone's traffic (troubleshooting's VPN check, spec §8.3). */
object VpnStatus {
    /** True when the active network goes through a VPN; false when it does not or cannot be read. */
    fun isActive(context: Context): Boolean {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val capabilities = try {
            connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        } catch (_: SecurityException) {
            null
        } ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }
}
