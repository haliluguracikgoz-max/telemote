// The Android pieces of discovery: the Wi-Fi multicast lock, the local network permission, and the service
// and the presence that the app builds.
package app.telemote.discovery

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import app.telemote.transport.HttpClient
import app.telemote.transport.SocketBinding
import app.telemote.transport.SocketStreamConnector
import app.telemote.transport.StreamConnecting
import app.telemote.transport.WebSocketConnecting
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * The Wi-Fi multicast lock (`WifiManager.MulticastLock`, not reference counted): while a scan holds
 * it, the Wi-Fi chip passes multicast to the app even in power save. Taking it needs
 * `CHANGE_WIFI_MULTICAST_STATE`, which the app declares.
 */
class WifiMulticastLock internal constructor(wifi: WifiManager?) : MulticastLockHolding {
    constructor(context: Context) : this(context.applicationContext.getSystemService(WifiManager::class.java))

    private val lock: WifiManager.MulticastLock? = try {
        wifi?.createMulticastLock(TAG)?.apply { setReferenceCounted(false) }
    } catch (_: RuntimeException) {
        null
    }

    /** Whether the lock is held now. */
    internal val isHeld: Boolean get() = lock?.isHeld == true

    override fun acquire(): Boolean {
        val lock = lock ?: return false
        return try {
            lock.acquire()
            lock.isHeld
        } catch (_: RuntimeException) {
            // SecurityException without the permission, or the Wi-Fi service is gone.
            false
        }
    }

    override fun release() {
        val lock = lock ?: return
        try {
            if (lock.isHeld) lock.release()
        } catch (_: RuntimeException) {
            // Released already, or the Wi-Fi service is gone: nothing is held either way.
        }
    }

    private companion object {
        const val TAG = "Telemote discovery"
    }
}

/**
 * Android 17's `ACCESS_LOCAL_NETWORK` runtime permission (with targetSdk 37); earlier versions need
 * none. The permission request belongs to onboarding; discovery only reads the state.
 */
class AndroidLocalNetworkPermission internal constructor(
    private val context: Context,
    private val sdkInt: Int,
) : LocalNetworkPermission {
    constructor(context: Context) : this(context.applicationContext, Build.VERSION.SDK_INT)

    @SuppressLint("InlinedApi")
    override fun isGranted(): Boolean =
        sdkInt < Build.VERSION_CODES.CINNAMON_BUN ||
            context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
}

/** Receives what Samsung TVs announce on the network of [networkInterface]. */
private fun announcementChannel(
    networkInterface: NetworkInterface,
    socketBinding: SocketBinding,
    dispatcher: CoroutineDispatcher,
): DatagramChannel = UdpDatagramChannel(
    group = SamsungAnnouncement.MULTICAST_ADDRESS,
    port = SamsungAnnouncement.PORT,
    interfaceAddress = networkInterface.address,
    binding = socketBinding,
    ioDispatcher = dispatcher,
)

/**
 * Discovery on this device: NSD for mDNS, sockets routed by [socketBinding] (the Wi-Fi binding of
 * `:transport-android`, like the app's other LAN sockets), the Wi-Fi multicast lock while a scan runs,
 * and the Android 17 local network permission. [dispatcher] runs the scans and the blocking socket
 * calls; [http], [webSockets] and [streams] are the app's transports. The sweep's connections block a
 * thread each, so they get threads of their own and never wait for the rest of the app, or it for them.
 */
fun LocalNetworkDiscovery.Companion.live(
    context: Context,
    http: HttpClient,
    webSockets: WebSocketConnecting,
    streams: StreamConnecting,
    socketBinding: SocketBinding = SocketBinding.SYSTEM,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    configuration: LocalNetworkDiscovery.Configuration = LocalNetworkDiscovery.Configuration(),
): LocalNetworkDiscovery {
    val dependencies = LocalNetworkDiscovery.Dependencies(
        http = http,
        webSockets = webSockets,
        streams = streams,
        sweepStreams = SocketStreamConnector(
            sockets = socketBinding,
            dispatcher = Dispatchers.IO.limitedParallelism(configuration.sweepConcurrency * ProbeBrand.EVERY_BRAND.size),
        ),
        mdns = NsdBrowser(context),
        interfaces = SystemNetworkInterfaces(),
        makeDatagramChannel = { UdpDatagramChannel(socketBinding, dispatcher) },
        makeAnnouncementChannel = { announcementChannel(it, socketBinding, dispatcher) },
        makeMulticastLock = { WifiMulticastLock(context) },
        permission = AndroidLocalNetworkPermission(context),
        dispatcher = dispatcher,
    )
    return LocalNetworkDiscovery(dependencies, configuration)
}

/**
 * Hears the saved TVs on this device's network. [socketBinding] is the one of the app's other LAN sockets,
 * and [dispatcher] runs the blocking socket calls.
 */
fun AnnouncementPresence.Companion.live(
    context: Context,
    socketBinding: SocketBinding = SocketBinding.SYSTEM,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): AnnouncementPresence = AnnouncementPresence(
    interfaces = SystemNetworkInterfaces(),
    permission = AndroidLocalNetworkPermission(context),
    makeMulticastLock = { WifiMulticastLock(context) },
    makeChannel = { announcementChannel(it, socketBinding, dispatcher) },
    dispatcher = dispatcher,
)
