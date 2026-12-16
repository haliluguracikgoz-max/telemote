package app.telemote.features.pairing

import app.telemote.core.CredentialStore
import app.telemote.core.DeviceId
import app.telemote.core.PairingInteraction
import app.telemote.core.TVController

/**
 * How the pairing screen reaches the TV. Usually built from the TV's controller with [controller];
 * the app can also route through its session manager.
 *
 * A paired TV stays paired (issue #21): nothing here deletes its token or client key. A new pairing
 * replaces them only when it succeeds, when the adapter saves what the TV sent.
 */
class PairingConnection(
    /**
     * Connects, pairing first through the given interaction when the TV asks for it. Throws a
     * `TVError` on failure ([TVController.connect]).
     */
    val connect: suspend (PairingInteraction) -> Unit,
    /** Closes every socket of the attempt. Safe to call at any time. */
    val disconnect: suspend () -> Unit,
    /**
     * Forgets the TV's certificate pin and keeps its other secrets (token, client key, extras), so the
     * next attempt trusts the certificate the TV presents now. Called only when the user confirms with
     * "Pair again" that a TV whose certificate changed is theirs.
     */
    val forgetCredentials: suspend () -> Unit,
) {
    companion object {
        /**
         * Pairs through [controller]. [credentials] is the store the controller's adapter uses;
         * without it, "Pair again" after a changed certificate keeps the old pin, so the TV fails the
         * same way.
         */
        fun controller(controller: TVController, credentials: CredentialStore? = null): PairingConnection {
            val deviceId = controller.device.id
            return PairingConnection(
                connect = { pairing -> controller.connect(pairing) },
                disconnect = { controller.disconnect() },
                forgetCredentials = { credentials?.forgetCertificatePin(deviceId) },
            )
        }
    }
}

/**
 * Clears the TV's certificate pin and keeps everything else; deletes the entry when nothing else is
 * left. Does nothing when no pin is stored.
 */
internal suspend fun CredentialStore.forgetCertificatePin(device: DeviceId) {
    val stored = credentials(device) ?: return
    if (stored.pinnedCertificateSha256 == null) return
    val unpinned = stored.copy(pinnedCertificateSha256 = null)
    val isEmpty = unpinned.token == null && unpinned.clientKey == null && unpinned.extras.isEmpty()
    setCredentials(if (isEmpty) null else unpinned, device)
}
