// CEO contract (ADR 0005), ported from ios/Packages/Protocols/Sources/ProtocolSupport/AdapterDependencies.swift.
// How the app creates brand adapters. Propose changes through the CEO session.
package app.telemote.protocols.support

import app.telemote.core.CredentialStore
import app.telemote.core.TVController
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.transport.ClientIdentityProviding
import app.telemote.transport.DatagramSending
import app.telemote.transport.HttpClient
import app.telemote.transport.StreamConnecting
import app.telemote.transport.WebSocketConnecting
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * Everything a brand adapter needs from outside, injected by the app's `TVControllerFactory`
 * (OkHttp and socket transports, Keystore credentials) or by tests (:transport-testing fakes,
 * `InMemoryCredentialStore`, a test dispatcher).
 */
class AdapterDependencies(
    val webSockets: WebSocketConnecting,
    val http: HttpClient,
    val streams: StreamConnecting,
    val datagrams: DatagramSending,
    /** Client certificates for mutual TLS (Android TV Remote v2). */
    val clientIdentities: ClientIdentityProviding,
    val credentials: CredentialStore,
    /** The name this remote shows on the TV while pairing, e.g. "Telemote (Pixel 9)". Not localized. */
    val clientName: String,
    /**
     * Where the adapter runs its own coroutines (keep-alive, timeouts, reconnect timers). Tests pass
     * a `StandardTestDispatcher`, so every `delay` runs on virtual time.
     */
    val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Measures elapsed time (latency, silence limits). Tests pass the test scheduler's time source. */
    val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
)

/**
 * One brand protocol. Each brand module exposes exactly one `object <Brand>Adapter : TVAdapter`,
 * which the app registers in its factory, keyed by [tvProtocol].
 */
interface TVAdapter {
    /** The protocol this adapter speaks; `TVDevice.tvProtocol` selects it. */
    val tvProtocol: TVProtocol

    /**
     * A new, disconnected controller for [device]. Connecting, pairing and reconnecting happen
     * through the returned controller.
     */
    fun makeController(device: TVDevice, dependencies: AdapterDependencies): TVController
}
