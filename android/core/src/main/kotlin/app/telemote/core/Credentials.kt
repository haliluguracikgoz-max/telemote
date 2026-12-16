// CEO contract (ADR 0005), ported from ios/Packages/RemoteCore/Sources/RemoteCore/Credentials.swift.
// Propose changes through the CEO session.
package app.telemote.core

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/**
 * Secrets for one paired TV. Stored only through the Android Keystore (core-android encrypts them
 * with a Keystore key before they touch the disk); never logged. [toString] is redacted.
 */
@Serializable
data class DeviceCredentials(
    /** Access token (Samsung, Vizio). */
    val token: String? = null,
    /** Client key (LG). */
    val clientKey: String? = null,
    /** SHA-256 of the TV's TLS certificate, pinned on first use (private addresses only). */
    val pinnedCertificateSha256: Bytes? = null,
    /** Small protocol-specific values (for example a pairing id). */
    val extras: Map<String, String> = emptyMap(),
) {
    override fun toString(): String =
        "DeviceCredentials(token: ${if (token == null) "null" else "<redacted>"}, " +
            "clientKey: ${if (clientKey == null) "null" else "<redacted>"}, " +
            "pinned: ${pinnedCertificateSha256 != null}, extras: ${extras.size})"
}

/** Where adapters keep per-TV secrets. Implementations are safe to call from any thread. */
interface CredentialStore {
    suspend fun credentials(device: DeviceId): DeviceCredentials?

    /** Saves the credentials; null deletes them. */
    suspend fun setCredentials(credentials: DeviceCredentials?, device: DeviceId)
}

/** Credentials kept in memory: tests, previews and the Demo TV. */
class InMemoryCredentialStore(initial: Map<DeviceId, DeviceCredentials> = emptyMap()) : CredentialStore {
    private val mutex = Mutex()
    private val storage = initial.toMutableMap()

    override suspend fun credentials(device: DeviceId): DeviceCredentials? = mutex.withLock { storage[device] }

    override suspend fun setCredentials(credentials: DeviceCredentials?, device: DeviceId) {
        mutex.withLock {
            if (credentials == null) storage.remove(device) else storage[device] = credentials
        }
    }
}
