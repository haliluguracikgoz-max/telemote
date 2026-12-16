// Ported from ios/Packages/Protocols/Sources/LGWebOS/LGWebOSController+Handshake.swift.
package app.telemote.protocols.lg

import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.DeviceCredentials
import app.telemote.core.PairingInteraction
import app.telemote.core.PairingPrompt
import app.telemote.core.TVError
import app.telemote.protocols.support.JsonValue
import app.telemote.protocols.support.toTVError
import app.telemote.transport.WebSocketMessage
import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * `hello`, then `register` with the stored key, or with the prompt on the TV when there is none
 * (docs/protocols/lg.md section 5). [skipStoredKey] pairs anew after the TV refused the stored key
 * while the user pairs.
 *
 * Pair once (issue #21): without a pairing screen, only the TV's own answer to the stored key ends
 * in a pairing error, and the key is never deleted here; a new pairing replaces it.
 */
internal suspend fun LgController.handshake(pairing: PairingInteraction?, skipStoredKey: Boolean, ticket: Int) {
    val reply = exchange(LgLink.HELLO_ID, SsapCodec.hello(LgLink.HELLO_ID), timing.handshakeTimeout)
    if (reply !is SsapInbound.Hello) {
        throw TVError.ProtocolViolation("Unexpected reply to hello")
    }
    checkTicket(ticket)
    val hello = LgHelloInfo.from(reply.payload)
    val current = link ?: throw TVError.Unreachable
    current.hello = hello
    val credentials = current.credentials
    val storedKey = if (skipStoredKey) null else LgPairing.usableKey(credentials, hello)
    if (storedKey == null && pairing == null) {
        // A key goes only to the TV that issued it. Another TV answering at the paired TV's
        // address is not the paired TV: unreachable for now, not a lost pairing.
        throw if (LgPairing.keyIssuedElsewhere(credentials, hello)) TVError.Unreachable else TVError.PairingRequired
    }
    val registered = try {
        register(storedKey, pairing)
    } catch (failure: TVError) {
        if (failure == TVError.Unauthorized && storedKey != null && pairing != null) {
            throw LgHandshakeSignal.KeyRefusedWhilePairing
        }
        if (storedKey != null && pairing == null && LgPairing.refusesTheKey(failure)) {
            rememberKeyRefused()
        }
        throw failure
    }
    checkTicket(ticket)
    saveRegistration(registered, storedKey, hello)
}

/** Rules of pair once (issue #21) that need no connection. */
internal object LgPairing {
    /**
     * The stored key, unless another TV issued it (`deviceUUID` changed): a key is only ever sent to
     * the TV that issued it.
     */
    fun usableKey(credentials: DeviceCredentials, hello: LgHelloInfo): String? {
        val key = credentials.clientKey?.takeIf { LgClientKey.isUsable(it) } ?: return null
        val issuer = credentials.extras[LgCredentialKey.DEVICE_UUID] ?: return key
        val current = hello.deviceUuid ?: return key
        return if (issuer == current) key else null
    }

    /**
     * The TV's own refusal of the key it was sent: its prompt (it no longer knows the key), `401` or
     * `403`. A timeout or a closed socket is none.
     */
    fun refusesTheKey(failure: TVError): Boolean =
        failure == TVError.PairingRequired || failure == TVError.Unauthorized || failure == TVError.PairingRejected

    /** Whether a usable key is stored but was issued by a TV with another `deviceUUID`. */
    fun keyIssuedElsewhere(credentials: DeviceCredentials, hello: LgHelloInfo): Boolean {
        if (credentials.clientKey?.let { LgClientKey.isUsable(it) } != true) return false
        val issuer = credentials.extras[LgCredentialKey.DEVICE_UUID] ?: return false
        val current = hello.deviceUuid ?: return false
        return issuer != current
    }

    /**
     * `400` while the TV boots; `401` for a key the TV rejects; `403 cancelled` when the user
     * declined, or when the TV gave up on its prompt after about 120 s (section 5.3). Anything that
     * is not the TV's answer (a timeout, a closed socket) stays transient in `register`.
     */
    fun registrationFailure(error: SsapError, promptShownFor: Duration?, expiry: Duration): Exception =
        when (error.code) {
            400 -> LgHandshakeSignal.Booting
            401 -> TVError.Unauthorized
            403 -> if (promptShownFor != null && promptShownFor >= expiry) {
                TVError.PairingTimedOut
            } else {
                TVError.PairingRejected
            }
            else -> TVError.ProtocolViolation("Registration failed")
        }
}

/** Marks the stored key as refused by the TV ([LgCredentialKey.KEY_REFUSED]); the key stays. */
internal suspend fun LgController.rememberKeyRefused() {
    val store = dependencies.credentials
    val stored = try {
        store.credentials(device.id)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        null
    }
    if (stored?.clientKey == null || stored.extras[LgCredentialKey.KEY_REFUSED] != null) return
    try {
        store.setCredentials(stored.copy(extras = stored.extras + (LgCredentialKey.KEY_REFUSED to "1")), device.id)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        // Not stored: the next connect without a pairing screen asks the TV again.
    }
}

/**
 * The TV's first answer to `register`. A PROMPT acknowledgement means the prompt is now on the
 * screen; anything else is already the outcome, which also resolved the result waiter. Without a
 * pairing screen a key was sent, so the prompt is the TV's refusal of it: the TV no longer knows the
 * key (reset, or removed in its settings).
 */
internal suspend fun LgController.registrationAnswered(first: SsapInbound, pairing: PairingInteraction?) {
    if (first !is SsapInbound.Response) return
    if (first.outcome !is SsapOutcome.Success) {
        throw TVError.ProtocolViolation("Registration failed")
    }
    if (pairing == null) {
        throw TVError.PairingRequired
    }
    prompt = dependencies.timeSource.markNow()
    currentState = ControllerState(connection = ConnectionState.Pairing(PairingPrompt.AcceptOnTV))
    pairing.show(PairingPrompt.AcceptOnTV)
}

/**
 * Sends `register` and returns the `registered` payload. After a PROMPT acknowledgement the user
 * decides on the TV, for up to `promptTimeout`.
 */
private suspend fun LgController.register(clientKey: String?, pairing: PairingInteraction?): Map<String, JsonValue> {
    val current = link ?: throw TVError.Unreachable
    val replies = current.replies
    val connection = current.connection
    val frame = SsapCodec.register(LgLink.REGISTER_ID, clientKey)
    val firstReplyTimeout = timing.handshakeTimeout
    prompt = null
    val outcome = try {
        // The result waiter exists before the frame goes out, so a `registered` frame right behind
        // the acknowledgement is never missed.
        replies.request(LgLink.REGISTER_RESULT_KEY, timing.promptTimeout) {
            val first = replies.request(LgLink.REGISTER_ID, firstReplyTimeout) {
                connection.send(WebSocketMessage.Text(frame))
            }
            registrationAnswered(first, pairing)
        }
    } catch (cancellation: CancellationException) {
        withContext(NonCancellable) { endPrompt(pairing) }
        throw cancellation
    } catch (error: Exception) {
        val prompted = prompt != null
        endPrompt(pairing)
        val failure = error.toTVError()
        throw if (prompted && failure == TVError.TimedOut) TVError.PairingTimedOut else failure
    }
    val shownFor = prompt?.elapsedNow()
    endPrompt(pairing)
    return when (outcome) {
        is SsapInbound.Registered -> outcome.payload
        is SsapInbound.Error -> throw LgPairing.registrationFailure(outcome.error, shownFor, timing.promptExpiry)
        else -> throw TVError.ProtocolViolation("Unexpected reply to register")
    }
}

/** Ends a prompt shown while registering: back to `Connecting`, and the pairing UI hears of it. */
private suspend fun LgController.endPrompt(pairing: PairingInteraction?) {
    if (prompt == null) return
    prompt = null
    if (currentState.connection is ConnectionState.Pairing) {
        currentState = ControllerState(connection = ConnectionState.Connecting)
    }
    pairing?.finish()
}

/** Stores the key, the certificate pin and the TV's identity; writes only on a change. */
private suspend fun LgController.saveRegistration(
    payload: Map<String, JsonValue>,
    sentKey: String?,
    hello: LgHelloInfo,
) {
    val current = link ?: throw TVError.Unreachable
    val key = LgClientKey.parse(payload) ?: sentKey ?: throw TVError.ProtocolViolation("No client key")
    val extras = current.credentials.extras.toMutableMap()
    extras.remove(LgCredentialKey.KEY_REFUSED)
    hello.deviceUuid?.let { extras[LgCredentialKey.DEVICE_UUID] = it }
    var pin = current.credentials.pinnedCertificateSha256
    if (current.endpoint.usesTls) {
        extras[LgCredentialKey.TRANSPORT] = "wss"
        current.connection.peerCertificate?.sha256?.let { pin = it }
    }
    val updated = current.credentials.copy(clientKey = key, pinnedCertificateSha256 = pin, extras = extras)
    if (updated == current.credentials) return
    current.credentials = updated
    try {
        dependencies.credentials.setCredentials(updated, device.id)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        // A failed write only means the TV prompts again next time.
    }
}
