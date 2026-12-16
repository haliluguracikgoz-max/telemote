// Ported from ios/Packages/Protocols/Sources/LGWebOS/LGWebOSController+Connection.swift.
package app.telemote.protocols.lg

import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.DeviceCredentials
import app.telemote.core.PairingInteraction
import app.telemote.core.TVError
import app.telemote.protocols.support.EndpointUrl
import app.telemote.protocols.support.JsonValue
import app.telemote.protocols.support.toTVError
import app.telemote.transport.HostAddress
import app.telemote.transport.ServerTrust
import app.telemote.transport.WebSocketConnection
import app.telemote.transport.WebSocketMessage
import app.telemote.transport.WebSocketRequest
import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Signals inside the handshake. */
internal sealed class LgHandshakeSignal : Exception() {
    override fun fillInStackTrace(): Throwable = this

    /** `400 prevent registering your device with TV`: the TV is still booting. */
    data object Booting : LgHandshakeSignal()

    /** The TV answered the stored key with `401` while the user pairs: pair again without it. */
    data object KeyRefusedWhilePairing : LgHandshakeSignal()
}

/** Opens the main socket and registers, again while the TV boots, then starts the services. */
internal suspend fun LgController.establish(pairing: PairingInteraction?, ticket: Int) {
    val credentials = dependencies.credentials.credentials(device.id) ?: DeviceCredentials()
    checkTicket(ticket)
    if (pairing == null && credentials.extras[LgCredentialKey.KEY_REFUSED] != null) {
        // The TV refused the stored key: only the user's pairing registers again (issue #21).
        throw TVError.PairingRequired
    }
    var retries = 0
    var skipStoredKey = false
    while (true) {
        openMainSocket(credentials, ticket)
        try {
            handshake(pairing, skipStoredKey, ticket)
            break
        } catch (_: LgHandshakeSignal.KeyRefusedWhilePairing) {
            // The refused key stays stored until the new pairing replaces it (issue #21).
            skipStoredKey = true
            tearDown()
        } catch (_: LgHandshakeSignal.Booting) {
            if (retries >= timing.bootRetries) {
                throw TVError.ConnectionRefused
            }
            retries += 1
            tearDown()
            delay(timing.bootRetryDelay)
            checkTicket(ticket)
        }
    }
    checkTicket(ticket)
    startServices(ticket)
    checkTicket(ticket)
    if (link == null) {
        throw TVError.Unreachable
    }
    currentState = snapshot(ConnectionState.Connected)
}

// region Main socket

/**
 * Opens the main socket: wss on 3001 first; ws on 3000 only for a TV never seen on wss, and only
 * when 3001 did not answer at all (never after a certificate problem).
 */
internal suspend fun LgController.openMainSocket(credentials: DeviceCredentials, ticket: Int) {
    // Only addresses on the local network: TOFU and the client key never go anywhere else.
    if (!HostAddress.isPrivateLiteral(device.host)) {
        throw TVError.UntrustedHost
    }
    val trust = ServerTrust.TrustOnFirstUse(credentials.pinnedCertificateSha256)
    try {
        open(LgEndpoint(usesTls = true, port = securePort), trust, credentials, ticket)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        val failure = error.toTVError()
        if (!mayFallBackToPlain(failure, credentials)) {
            throw failure
        }
        open(LgEndpoint(usesTls = false, port = LgAdapter.PLAIN_PORT), ServerTrust.System, credentials, ticket)
    }
}

internal fun mayFallBackToPlain(failure: TVError, credentials: DeviceCredentials): Boolean {
    if (credentials.pinnedCertificateSha256 != null || credentials.extras[LgCredentialKey.TRANSPORT] == "wss") {
        return false
    }
    return failure == TVError.ConnectionRefused || failure == TVError.Unreachable || failure == TVError.TimedOut
}

/** 3001, or the port discovery found (3000 is the plain port, never TLS). */
internal val LgController.securePort: Int
    get() {
        val port = device.port
        return if (port == null || port == LgAdapter.PLAIN_PORT) LgAdapter.SECURE_PORT else port
    }

private suspend fun LgController.open(
    endpoint: LgEndpoint,
    trust: ServerTrust,
    credentials: DeviceCredentials,
    ticket: Int,
) {
    val scheme = if (endpoint.usesTls) "wss" else "ws"
    val url = EndpointUrl.make(scheme = scheme, host = device.host, port = endpoint.port, path = "/")
        ?: throw TVError.Unreachable
    // No Origin header: webOS 26 closes connections from on-TV web apps with 1008 (section 3.3).
    val request = WebSocketRequest(url = url, trust = trust, connectTimeout = timing.connectTimeout)
    val connection = dependencies.webSockets.connect(request)
    if (ticket != epoch) {
        withContext(NonCancellable) { connection.close() }
        throw TVError.Cancelled
    }
    linkCounter += 1
    val opened = LgLink(linkCounter, connection, endpoint, scope, dependencies.timeSource)
    opened.credentials = credentials
    opened.macAddresses = LgCredentialKey.storedMacAddresses(credentials)
    opened.receiveJob = receive(connection, linkCounter)
    link = opened
}

/** Reads the main socket until it closes, then ends the link. */
private fun LgController.receive(connection: WebSocketConnection, linkId: Int): Job = scope.launch {
    try {
        connection.messages.collect { message -> handle(message, linkId) }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        // A failed socket ends like a closed one.
    }
    linkEnded(linkId)
}

/** One message from the main socket of link [linkId]. */
internal fun LgController.handle(message: WebSocketMessage, linkId: Int) {
    val current = link?.takeIf { it.id == linkId } ?: return
    current.keepAlive?.noteActivity()
    // SSAP is JSON text; anything else, and any frame that is not SSAP, is ignored (section 4).
    val text = (message as? WebSocketMessage.Text)?.text ?: return
    val inbound = try {
        SsapCodec.decode(text)
    } catch (_: TVError) {
        return
    }
    dispatch(inbound, current)
}

/** Hands a frame to whoever waits for it; subscription frames update the link first. */
internal fun LgController.dispatch(inbound: SsapInbound, current: LgLink) {
    when (inbound) {
        is SsapInbound.Hello -> current.replies.resolve(LgLink.HELLO_ID, inbound)
        is SsapInbound.Response -> {
            current.subscriptions[inbound.id]?.let { applyUpdate(it, inbound.payload) }
            current.replies.resolve(inbound.id, inbound)
        }
        is SsapInbound.Registered -> resolve(LgLink.REGISTER_ID, inbound, current)
        is SsapInbound.Error -> inbound.id?.let { resolve(it, inbound, current) }
        is SsapInbound.Invalid -> resolve(inbound.id, inbound, current)
        SsapInbound.Ignored -> Unit
    }
}

/** Resolves the waiter for [id]; a final frame for the register id also ends registration. */
private fun resolve(id: String, inbound: SsapInbound, current: LgLink) {
    current.replies.resolve(id, inbound)
    if (id == LgLink.REGISTER_ID) {
        current.replies.resolve(LgLink.REGISTER_RESULT_KEY, inbound)
    }
}

/**
 * The main socket of link [linkId] closed or went silent. A drop after connecting publishes
 * `Disconnected`; during a connect, the step that waits fails instead.
 */
internal suspend fun LgController.linkEnded(linkId: Int) {
    if (link?.id != linkId) return
    val ticket = epoch
    val wasConnected = currentState.connection == ConnectionState.Connected
    tearDown()
    if (wasConnected && ticket == epoch) {
        currentState = ControllerState(connection = ConnectionState.Disconnected)
    }
}

// endregion

// region Requests

/** Sends [frame] and waits for the reply resolved under [key]. */
internal suspend fun LgController.exchange(key: String, frame: String, timeout: Duration): SsapInbound {
    val current = link ?: throw TVError.Unreachable
    val connection = current.connection
    return current.replies.request(key, timeout) {
        connection.send(WebSocketMessage.Text(frame))
    }
}

/** Sends a request and waits for its reply. */
internal suspend fun LgController.request(
    uri: String,
    payload: Map<String, JsonValue> = emptyMap(),
    timeout: Duration,
): SsapInbound {
    val id = nextRequestId()
    return exchange(id, SsapCodec.request(id, uri, payload), timeout)
}

/** The payload of a successful reply; a failed one throws the matching [TVError]. */
internal suspend fun LgController.query(
    uri: String,
    payload: Map<String, JsonValue> = emptyMap(),
    timeout: Duration,
): Map<String, JsonValue> = when (val outcome = request(uri, payload, timeout).outcome) {
    is SsapOutcome.Success -> outcome.payload
    is SsapOutcome.Failure -> throw failure(outcome.error)
}

/**
 * The error for a failed request. `401 … (not registered)` after the TV accepted our key is no
 * refusal of it: the link ends like a drop and the key stays. The session manager reconnects, and
 * `register` then shows whether the TV still knows the key (issue #21).
 */
internal suspend fun LgController.failure(error: SsapError): TVError {
    val id = link?.id
    if (error.isNotRegistered && currentState.connection == ConnectionState.Connected && id != null) {
        linkEnded(id)
    }
    return error.requestFailure
}

// endregion
