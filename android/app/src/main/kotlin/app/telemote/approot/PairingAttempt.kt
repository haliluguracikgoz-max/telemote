package app.telemote.approot

import app.telemote.analytics.UsageEvent
import app.telemote.core.CredentialStore
import app.telemote.core.DeviceId
import app.telemote.core.PairingInteraction
import app.telemote.core.SessionManager
import app.telemote.core.TVController
import app.telemote.core.TVDevice
import app.telemote.features.pairing.PairingConnection
import app.telemote.features.pairing.PairingFailure
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.TimeSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The pairing on screen: the connection its screen uses, and the controller that the session manager
 * makes for it on the first attempt (checking the kill switches) and adopts once the TV is paired, so
 * the TV shows no second prompt. A port of the iOS `PairingAttempt`.
 *
 * @param record takes `pairing_succeeded` (with the attempt's duration, the user's part on the TV
 *   included) and `pairing_failed` for each attempt; a cancelled attempt is neither.
 */
class PairingAttempt(
    val device: TVDevice,
    sessions: SessionManager,
    credentials: CredentialStore,
    record: (UsageEvent) -> Unit = {},
    timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val slot = PairingControllerSlot(device, sessions)

    /** How the pairing screen reaches the TV: always through the one controller of this attempt. */
    val connection: PairingConnection = PairingConnection(
        connect = { pairing ->
            val start = timeSource.markNow()
            try {
                slot.connect(pairing)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                PairingFailure.from(error)?.let { record(UsageEvent.PairingFailed(device.tvProtocol, it.reason)) }
                throw error
            }
            record(UsageEvent.PairingSucceeded(device.tvProtocol, start.elapsedNow()))
        },
        disconnect = { slot.disconnect() },
        // Called once the user confirms that the TV's certificate changed: the next attempt pins the
        // new certificate, and the token and keys stay (#21).
        forgetCredentials = { credentials.forgetCertificatePin(device.id) },
    )

    /** The controller the attempts use; null until the first attempt made it. */
    fun controller(): TVController? = slot.current

    /**
     * Connects the attempts' controller without pairing UI, for "Test again" in the pairing screen's
     * troubleshooting: a TV whose settings refuse the app (Roku's "Control by mobile apps") shows that
     * only when connected to; a probe of its address passes. Throws a `TVError`
     * (`PairingRequired` when the TV needs pairing).
     */
    suspend fun connectWithoutPairing() {
        slot.make().connect(null)
    }
}

/**
 * Makes the pairing's controller once, through the session manager, and keeps it for every attempt: a
 * retry talks to the same controller, and the paired one is the one adopted.
 */
private class PairingControllerSlot(private val device: TVDevice, private val sessions: SessionManager) {
    private val making = Mutex()

    @Volatile
    var current: TVController? = null
        private set

    /** Throws `TVError.DisabledRemotely` when the TV's protocol is switched off remotely. */
    suspend fun make(): TVController = making.withLock {
        current ?: sessions.makePairingController(device).also { current = it }
    }

    /** Connects, pairing through [pairing] when the TV asks. Throws a `TVError`. */
    suspend fun connect(pairing: PairingInteraction) {
        val controller = make()
        currentCoroutineContext().ensureActive()
        controller.connect(pairing)
    }

    suspend fun disconnect() {
        current?.disconnect()
    }
}

/**
 * Forgets the certificate pinned for [device] and keeps its other secrets (token, client key, extras),
 * so the next connection pins the certificate the TV presents. Nothing left to keep deletes the entry.
 */
internal suspend fun CredentialStore.forgetCertificatePin(device: DeviceId) {
    val stored = credentials(device) ?: return
    if (stored.pinnedCertificateSha256 == null) return
    val unpinned = stored.copy(pinnedCertificateSha256 = null)
    val isEmpty = unpinned.token == null && unpinned.clientKey == null && unpinned.extras.isEmpty()
    setCredentials(if (isEmpty) null else unpinned, device)
}
