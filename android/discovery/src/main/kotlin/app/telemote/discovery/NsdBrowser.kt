// Android counterpart of ios/Packages/Discovery/Sources/Discovery/Platform/NetworkBonjourBrowser.swift.
package app.telemote.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** The [NsdManager] calls [NsdBrowser] makes; tests replace them. */
internal interface NsdPlatform {
    fun discoverServices(serviceType: String, listener: NsdManager.DiscoveryListener)

    fun stopServiceDiscovery(listener: NsdManager.DiscoveryListener)

    /** Before Android 14: one resolution at a time for the whole app. */
    fun resolveService(service: NsdServiceInfo, listener: NsdManager.ResolveListener)

    /** Android 14 and later. */
    fun registerServiceInfoCallback(service: NsdServiceInfo, callback: NsdManager.ServiceInfoCallback)

    fun unregisterServiceInfoCallback(callback: NsdManager.ServiceInfoCallback)
}

/**
 * DNS-SD through [NsdManager] (spec §5): one discovery per service type, started again after a
 * failed start. A service resolves through `registerServiceInfoCallback` on Android 14 and later,
 * and through `resolveService` before, one at a time (older versions refuse a second concurrent
 * resolution). Android gives a service's TXT record with its resolution, not when it finds it.
 *
 * Services are reported with the type browsed for: Android writes the found type in several ways.
 */
class NsdBrowser internal constructor(
    private val nsd: NsdPlatform?,
    /** Whether `registerServiceInfoCallback` resolves services; tests force the older path. */
    private val usesServiceInfoCallback: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
) : MdnsBrowsing {
    /** No NSD on devices without the service. */
    constructor(context: Context) : this(context.applicationContext.getSystemService(NsdManager::class.java)?.let(::SystemNsd))

    /** The platform's own record of each found service, to resolve it on the network it was found on. */
    private val found = ConcurrentHashMap<String, NsdServiceInfo>()
    private val resolving = Mutex()

    override fun browse(serviceTypes: List<String>): Flow<MdnsService> {
        val nsd = nsd ?: return emptyFlow()
        return callbackFlow {
            val lock = Any()
            val running = HashMap<String, NsdManager.DiscoveryListener>()
            var isClosed = false

            fun start(type: String, attempt: Int) {
                val discovery = Discovery(
                    onFound = { info -> remember(type, info)?.let { trySend(it) } },
                    onStartFailed = { failed ->
                        val retries = synchronized(lock) { running.remove(type, failed) && !isClosed }
                        if (retries) {
                            launch {
                                delay(retryDelay(attempt))
                                start(type, attempt + 1)
                            }
                        }
                    },
                )
                val started = synchronized(lock) {
                    if (isClosed) return
                    running[type] = discovery
                    try {
                        nsd.discoverServices(type, discovery)
                        true
                    } catch (_: RuntimeException) {
                        // Refused at once (no permission, or too many discoveries): try again later.
                        running.remove(type)
                        false
                    }
                }
                if (!started) {
                    launch {
                        delay(retryDelay(attempt))
                        start(type, attempt + 1)
                    }
                }
            }

            serviceTypes.distinct().forEach { start(it, 0) }
            awaitClose {
                val discoveries = synchronized(lock) {
                    isClosed = true
                    running.values.toList().also { running.clear() }
                }
                for (discovery in discoveries) {
                    try {
                        nsd.stopServiceDiscovery(discovery)
                    } catch (_: RuntimeException) {
                        // Stopped already: nothing to undo.
                    }
                }
            }
        }.buffer(SERVICE_BUFFER, BufferOverflow.DROP_OLDEST)
    }

    override suspend fun resolve(service: MdnsService, timeout: Duration): MdnsResolution? {
        val nsd = nsd ?: return null
        val info = found[key(service.type, service.name)] ?: NsdServiceInfo().apply {
            serviceName = service.name
            serviceType = service.type
        }
        return if (usesServiceInfoCallback) {
            resolveWithCallback(nsd, info, timeout)
        } else {
            resolving.withLock { resolveOnce(nsd, info, timeout) }
        }
    }

    private fun remember(type: String, info: NsdServiceInfo): MdnsService? {
        val name = info.serviceName?.takeIf { it.isNotEmpty() && it.length <= MAXIMUM_NAME_LENGTH } ?: return null
        if (found.size >= MAXIMUM_REMEMBERED) found.clear()
        found[key(type, name)] = info
        return MdnsService(name = name, type = type, txt = txt(info))
    }

    /**
     * Waits for an IPv4 address; at [timeout], settles for the latest update (its TXT record can
     * still lead to the TV, as a Samsung's info URL does). Null when nothing came.
     */
    private suspend fun resolveWithCallback(nsd: NsdPlatform, info: NsdServiceInfo, timeout: Duration): MdnsResolution? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        val updates = Channel<MdnsResolution>(Channel.CONFLATED)
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                updates.close()
            }

            override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                updates.trySend(resolution(serviceInfo.hostAddresses, serviceInfo))
            }

            override fun onServiceLost() = Unit

            override fun onServiceInfoCallbackUnregistered() {
                updates.close()
            }
        }
        try {
            nsd.registerServiceInfoCallback(info, callback)
        } catch (_: RuntimeException) {
            return null
        }
        try {
            var latest: MdnsResolution? = null
            withTimeoutOrNull(timeout) {
                for (update in updates) {
                    latest = update
                    if (update.addresses.any { IPv4Host.parse(it) != null }) break
                }
            }
            return latest
        } finally {
            try {
                nsd.unregisterServiceInfoCallback(callback)
            } catch (_: RuntimeException) {
                // Unregistered already.
            }
        }
    }

    /** One `resolveService` call, while no other runs. A call that never answers is given up at [timeout]. */
    private suspend fun resolveOnce(nsd: NsdPlatform, info: NsdServiceInfo, timeout: Duration): MdnsResolution? =
        withTimeoutOrNull(timeout) {
            suspendCancellableCoroutine<MdnsResolution?> { continuation ->
                val listener = object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                        if (continuation.isActive) continuation.resume(null)
                    }

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo?) {
                        val resolution = serviceInfo?.let { resolution(listOfNotNull(legacyHost(it)), it) }
                        if (continuation.isActive) continuation.resume(resolution)
                    }
                }
                try {
                    nsd.resolveService(info, listener)
                } catch (_: RuntimeException) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        }

    /** Answers that come through `NsdManager` itself. */
    private class SystemNsd(private val manager: NsdManager) : NsdPlatform {
        override fun discoverServices(serviceType: String, listener: NsdManager.DiscoveryListener) =
            manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)

        override fun stopServiceDiscovery(listener: NsdManager.DiscoveryListener) = manager.stopServiceDiscovery(listener)

        @Suppress("DEPRECATION")
        override fun resolveService(service: NsdServiceInfo, listener: NsdManager.ResolveListener) =
            manager.resolveService(service, listener)

        override fun registerServiceInfoCallback(service: NsdServiceInfo, callback: NsdManager.ServiceInfoCallback) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) throw UnsupportedOperationException()
            manager.registerServiceInfoCallback(service, DIRECT, callback)
        }

        override fun unregisterServiceInfoCallback(callback: NsdManager.ServiceInfoCallback) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
            manager.unregisterServiceInfoCallback(callback)
        }
    }

    /** One discovery; NSD calls it on its own thread. */
    private class Discovery(
        private val onFound: (NsdServiceInfo) -> Unit,
        private val onStartFailed: (Discovery) -> Unit,
    ) : NsdManager.DiscoveryListener {
        override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) = onStartFailed(this)

        override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit

        override fun onDiscoveryStarted(serviceType: String?) = Unit

        override fun onDiscoveryStopped(serviceType: String?) = Unit

        override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
            serviceInfo?.let(onFound)
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo?) = Unit
    }

    private companion object {
        const val SERVICE_BUFFER = 256

        /** DNS-SD instance names have at most 63 bytes; anything far longer is not a TV. */
        const val MAXIMUM_NAME_LENGTH = 255
        const val MAXIMUM_REMEMBERED = 512
        val MAXIMUM_RETRY_DELAY = 30.seconds
        val DIRECT = Executor { it.run() }

        fun key(type: String, name: String) = "$type|$name"

        /** 2, 4, 8, 16, then 30 seconds between attempts to start a failed discovery. */
        fun retryDelay(attempt: Int): Duration = (2.seconds * (1 shl attempt.coerceIn(0, 4))).coerceAtMost(MAXIMUM_RETRY_DELAY)

        /** IPv4 addresses first; IPv6 ones stay for a TXT record that still leads somewhere. */
        fun resolution(addresses: List<InetAddress>, info: NsdServiceInfo): MdnsResolution {
            val ordered = addresses.sortedBy { if (it is Inet4Address) 0 else 1 }.mapNotNull { it.hostAddress }
            return MdnsResolution(addresses = ordered, txt = txt(info))
        }

        fun txt(info: NsdServiceInfo): TxtRecord = try {
            TxtRecord.fromAttributes(info.attributes.orEmpty())
        } catch (_: RuntimeException) {
            TxtRecord.EMPTY
        }

        @Suppress("DEPRECATION")
        fun legacyHost(info: NsdServiceInfo): InetAddress? = info.host
    }
}
