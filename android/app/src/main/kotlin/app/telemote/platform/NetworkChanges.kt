package app.telemote.platform

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * The device's network as far as a TV connection cares (#21): whether it is usable, the interface it
 * goes through, and the network's gateways (another Wi-Fi network has other ones). Kept in memory to
 * compare; never stored, logged or sent. A port of the iOS `NetworkPathSummary`.
 */
data class NetworkPathSummary(
    val isSatisfied: Boolean,
    /** The default network's interface as "<type>:<name>", for example "wifi:wlan0"; null without one. */
    val networkInterface: String?,
    /** The network's gateways, sorted. */
    val gateways: List<String>,
) {
    override fun toString(): String = "NetworkPathSummary(satisfied: $isSatisfied)"

    companion object {
        /** No usable network. */
        val NONE: NetworkPathSummary = NetworkPathSummary(isSatisfied = false, networkInterface = null, gateways = emptyList())

        /**
         * True when a TV that did not answer deserves another try at once: the network became usable
         * again, or a usable network moved to another interface or another network. The first update
         * only describes the network at start, and a lost network leaves nothing to try.
         */
        fun isWorthRetrying(previous: NetworkPathSummary?, current: NetworkPathSummary): Boolean {
            if (previous == null || !current.isSatisfied) return false
            if (!previous.isSatisfied) return true
            return previous.networkInterface != current.networkInterface || previous.gateways != current.gateways
        }

        /** The summary of a default network from its capabilities and link properties. */
        fun of(capabilities: NetworkCapabilities?, link: LinkProperties?): NetworkPathSummary {
            if (capabilities == null || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                return NONE
            }
            val type = when {
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
                else -> "other"
            }
            val gateways = link?.routes.orEmpty()
                .mapNotNull { route -> route.gateway?.takeUnless { it.isAnyLocalAddress }?.hostAddress }
                .distinct()
                .sorted()
            return NetworkPathSummary(
                isSatisfied = true,
                networkInterface = "$type:${link?.interfaceName.orEmpty()}",
                gateways = gateways,
            )
        }
    }
}

/** The device's default network, from `ConnectivityManager`. */
object NetworkChanges {
    /**
     * The default network now, then after each change that alters its summary, for as long as the
     * flow is collected.
     */
    fun updates(context: Context): Flow<NetworkPathSummary> = callbackFlow {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        if (connectivity == null) {
            trySend(NetworkPathSummary.NONE)
            close()
            return@callbackFlow
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var capabilities: NetworkCapabilities? = null
            private var link: LinkProperties? = null

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                capabilities = networkCapabilities
                trySend(NetworkPathSummary.of(capabilities, link))
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                link = linkProperties
                trySend(NetworkPathSummary.of(capabilities, link))
            }

            override fun onLost(network: Network) {
                capabilities = null
                link = null
                trySend(NetworkPathSummary.NONE)
            }
        }
        val active = connectivity.activeNetwork
        trySend(NetworkPathSummary.of(connectivity.getNetworkCapabilities(active), connectivity.getLinkProperties(active)))
        connectivity.registerDefaultNetworkCallback(callback)
        awaitClose { connectivity.unregisterNetworkCallback(callback) }
    }
        .distinctUntilChanged()
        .conflate()
}
