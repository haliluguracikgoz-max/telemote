package app.telemote.approot

import android.content.Context
import app.telemote.core.CredentialStore
import app.telemote.core.DeviceRepository
import app.telemote.core.KillSwitchProvider
import app.telemote.core.SessionManager
import app.telemote.core.TVProtocol
import app.telemote.core.android.BootTimeSource
import app.telemote.core.android.DataStoreDeviceStore
import app.telemote.core.android.KeystoreCredentialStore
import app.telemote.discovery.AnnouncementPresence
import app.telemote.discovery.LocalNetworkDiscovery
import app.telemote.discovery.live
import app.telemote.features.onboarding.discovery.LiveTVDiscovery
import app.telemote.features.onboarding.discovery.TVDiscovering
import app.telemote.platform.WakeOnLanWaker
import app.telemote.protocols.androidtv.AndroidTvAdapter
import app.telemote.protocols.demotv.DemoTvAdapter
import app.telemote.protocols.lg.LgAdapter
import app.telemote.protocols.roku.RokuAdapter
import app.telemote.protocols.samsung.SamsungAdapter
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.protocols.support.TVAdapter
import app.telemote.transport.DatagramSocketSender
import app.telemote.transport.OkHttpHttpClient
import app.telemote.transport.OkHttpWebSocketConnector
import app.telemote.transport.SocketStreamConnector
import app.telemote.transport.android.KeystoreClientIdentityProvider
import app.telemote.transport.android.WifiNetworkBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/**
 * The TV side of the composition root (spec §4): the saved TVs and their secrets, the session with the
 * active TV, discovery and the brand adapters. One per process, built by [live]; tests build theirs
 * from fakes.
 *
 * @param protocols the protocols of the registered adapters, the Demo TV included.
 * @param removeSecrets deletes every TV secret, also those no saved TV owns (a pairing that was never
 *   saved), and the client identities that brands share between their TVs. Account deletion calls
 *   it through [removeAll].
 */
class TVServices(
    /** The TVs' secrets (tokens, client keys, certificate pins). */
    val credentials: CredentialStore,
    /** The saved TVs and the last used one. */
    val devices: DeviceRepository,
    /** The connection to the active TV: connect, pair, wake, reconnect, send. */
    val sessions: SessionManager,
    /** Finds TVs for onboarding, the add-a-TV list and troubleshooting. */
    val discovery: TVDiscovering,
    val protocols: Set<TVProtocol>,
    private val removeSecrets: suspend () -> Unit = {},
) {
    /** True when the Demo TV can be opened: its adapter is registered. */
    val isDemoAvailable: Boolean get() = TVProtocol.Demo in protocols

    /**
     * The brands discovery offers: the registered protocols that [isDisabled] (the kill switches)
     * leaves on. The Demo TV is offered on its own.
     */
    fun supportedProtocols(isDisabled: (TVProtocol) -> Boolean): Set<TVProtocol> =
        protocols.filterTo(LinkedHashSet()) { it != TVProtocol.Demo && !isDisabled(it) }

    /**
     * Removes what the app keeps about TVs after the account was deleted: the connection ends, then the
     * saved TVs and every TV secret go. A step that fails does not stop the next.
     */
    suspend fun removeAll() {
        sessions.disconnect()
        orNullOnFailure { devices.removeAll() }
        orNullOnFailure { removeSecrets() }
    }

    companion object {
        /**
         * Frames up to 8 MiB: an LG TV's answers (a long channel list) can pass the 4 MiB default, and a
         * frame over the limit drops the connection (as on iOS).
         */
        const val MAXIMUM_WEB_SOCKET_MESSAGE: Int = 8 shl 20

        /**
         * The adapters of the shipping app, one per protocol (the iOS order), and the Demo TV (the
         * session and the Demo TV screen share it through `DemoTvStation.shared`).
         */
        val ADAPTERS: List<TVAdapter> = listOf(RokuAdapter, AndroidTvAdapter, SamsungAdapter, LgAdapter, DemoTvAdapter)

        /**
         * The services on this device. [scope] lives as long as the process, on `Dispatchers.Default`
         * (the session manager's work); the stores do their file work on `Dispatchers.IO`.
         */
        fun live(context: Context, scope: CoroutineScope, killSwitches: KillSwitchProvider, clientName: String): TVServices {
            // One store per file and process (DataStore), on a scope as long-lived as the process.
            val files = CoroutineScope(scope.coroutineContext + Dispatchers.IO)
            val credentials = KeystoreCredentialStore.create(context, files)
            val devices = DeviceRepository(store = DataStoreDeviceStore.create(context, files), credentials = credentials)
            // Every socket to a TV goes over the Wi-Fi (or Ethernet) network, also when mobile data is
            // the default network (a Wi-Fi without internet access).
            val wifi = WifiNetworkBinding(context)
            val http = OkHttpHttpClient(sockets = wifi)
            val webSockets = OkHttpWebSocketConnector(
                OkHttpWebSocketConnector.Options(maximumMessageSize = MAXIMUM_WEB_SOCKET_MESSAGE),
                sockets = wifi,
            )
            val streams = SocketStreamConnector(sockets = wifi)
            // Wake-on-LAN also reaches a TV whose address changed while it slept: Android sends directed
            // broadcasts without an entitlement (iOS sends to the last address only).
            val datagrams = DatagramSocketSender(directedBroadcastAllowed = true, sockets = wifi, interfaces = wifi)
            // The Android TV client certificate, in the Android Keystore, kept until the account is deleted.
            val clientIdentities = KeystoreClientIdentityProvider()
            val dependencies = AdapterDependencies(
                webSockets = webSockets,
                http = http,
                streams = streams,
                datagrams = datagrams,
                clientIdentities = clientIdentities,
                credentials = credentials,
                clientName = clientName,
            )
            val sessions = SessionManager(
                factory = AppTVControllerFactory(ADAPTERS, dependencies, killSwitches),
                killSwitches = killSwitches,
                scope = scope,
                waker = WakeOnLanWaker(datagrams),
                devices = devices,
                // A TV that does not answer but announces itself is on: out of reach, not off (#48).
                presence = AnnouncementPresence.live(context, socketBinding = wifi),
                // Counts the phone's deep sleep too: after a long time in a pocket the session starts
                // over instead of showing a dead connection as connected.
                timeSource = BootTimeSource,
            )
            // Found again, saved TVs keep their id, name and room.
            val discovery = LiveTVDiscovery(LocalNetworkDiscovery.live(context, http, webSockets, streams, socketBinding = wifi)) {
                devices.saved.value.devices
            }
            return TVServices(
                credentials = credentials,
                devices = devices,
                sessions = sessions,
                discovery = discovery,
                protocols = ADAPTERS.mapTo(LinkedHashSet()) { it.tvProtocol },
                removeSecrets = {
                    orNullOnFailure { credentials.removeAll() }
                    orNullOnFailure { clientIdentities.deleteIdentity(AndroidTvAdapter.CLIENT_IDENTITY_LABEL) }
                },
            )
        }
    }
}
