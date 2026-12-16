package app.telemote.core

import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * What brings a TV's id back when its saved entry is gone but its secrets are not (pair once, #21,
 * #29). When the same TV is found again, its identity leads back to that id, so the TV connects with
 * the secrets it knows and does not ask again.
 *
 * On iOS the identities live in the Keychain, which survives a reinstall. On Android a reinstall
 * erases the Keystore keys and every file with the app (backups are off), so there is nothing to
 * come back to: the app keeps identities in memory ([InMemoryDeviceIdentityIndex]), and they only
 * matter while the app runs.
 *
 * An identity holds only hashed keys. Each is the hex SHA-256 of `<protocol>|<hardware id>`: the
 * [TVProtocol.rawValue], then a lower-cased entry of [TVDevice.hardwareIds] or `mac:<MAC address>`
 * (for example `samsung|uuid:…`). Never a host or a name: an address can move to another TV.
 */
data class DeviceIdentity(
    val id: DeviceId,
    /** The hashed keys. Sharing one makes two TVs the same TV. */
    val keys: Set<String>,
    /** When the identity last changed, in milliseconds since the Unix epoch. The newest wins. */
    val updatedEpochMillis: Long,
) {
    /**
     * True when this identity is one the app writes: an id, and 1 to [MAXIMUM_KEYS] keys of 64
     * lower-case hexadecimal digits each.
     */
    internal val isWellFormed: Boolean
        get() = id.rawValue.isNotEmpty() && keys.size in 1..MAXIMUM_KEYS && keys.all(::isDigest)

    companion object {
        /** At most the 32 hardware ids a TV report may add, and the MAC address. */
        internal const val MAXIMUM_KEYS: Int = DeviceMatching.MAXIMUM_HARDWARE_IDS + 1

        /**
         * The identity of [device] as of [updatedEpochMillis]. Null when the TV has no hardware id and
         * no MAC address (the Demo TV, a TV known only by its address).
         */
        fun of(device: TVDevice, updatedEpochMillis: Long): DeviceIdentity? {
            val keys = keys(device)
            if (keys.isEmpty()) return null
            return DeviceIdentity(device.id, keys, updatedEpochMillis)
        }

        /**
         * The hashed keys of [device]: its hardware ids and its MAC address. Hardware ids are
         * compared lower-cased. An empty one, or one over [DeviceMatching.MAXIMUM_HARDWARE_ID_LENGTH]
         * characters, is left out, and only the first [DeviceMatching.MAXIMUM_HARDWARE_IDS] in sorted
         * order count.
         */
        internal fun keys(device: TVDevice): Set<String> {
            val names = device.hardwareIds
                .map { it.lowercase(Locale.ROOT) }
                .toSet()
                .filter { it.isNotEmpty() && DeviceMatching.characterCount(it) <= MAXIMUM_HARDWARE_ID_LENGTH }
                .sorted()
                .take(DeviceMatching.MAXIMUM_HARDWARE_IDS)
                .toMutableList()
            device.macAddress?.let { names += "mac:" + it.toString().lowercase(Locale.ROOT) }
            val prefix = device.tvProtocol.rawValue + "|"
            return names.mapTo(HashSet()) { sha256Hex(prefix + it) }
        }

        /** Newest first; the id breaks a tie, so the order never depends on how identities were read. */
        internal val NEWEST_FIRST: Comparator<DeviceIdentity> =
            compareByDescending<DeviceIdentity> { it.updatedEpochMillis }.thenByDescending { it.id.rawValue }

        internal fun sha256Hex(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            val out = StringBuilder(digest.size * 2)
            for (byte in digest) {
                val value = byte.toInt() and 0xFF
                out.append(HEX[value ushr 4]).append(HEX[value and 0x0F])
            }
            return out.toString()
        }

        private const val HEX = "0123456789abcdef"
        private const val MAXIMUM_HARDWARE_ID_LENGTH = DeviceMatching.MAXIMUM_HARDWARE_ID_LENGTH

        private fun isDigest(key: String): Boolean = key.length == 64 && key.all { it in '0'..'9' || it in 'a'..'f' }
    }
}

/**
 * Where the identities of saved TVs are kept. [DeviceRepository] is the only writer. Implementations
 * are safe to call from any coroutine.
 */
interface DeviceIdentityIndex {
    /** Every identity kept. One that does not decode is left out. */
    suspend fun identities(): List<DeviceIdentity>

    /** Saves [identity], replacing the one with the same id. */
    suspend fun save(identity: DeviceIdentity)

    /** Deletes the identity of [id]. Nothing happens when there is none. */
    suspend fun remove(id: DeviceId)

    /** Deletes every identity. */
    suspend fun removeAll()
}

/** Identities kept in memory: the app on Android, tests and previews. */
class InMemoryDeviceIdentityIndex : DeviceIdentityIndex {
    private val mutex = Mutex()
    private val storage = LinkedHashMap<DeviceId, DeviceIdentity>()

    override suspend fun identities(): List<DeviceIdentity> = mutex.withLock { storage.values.toList() }

    override suspend fun save(identity: DeviceIdentity) {
        mutex.withLock { storage[identity.id] = identity }
    }

    override suspend fun remove(id: DeviceId) {
        mutex.withLock { storage.remove(id) }
    }

    override suspend fun removeAll() {
        mutex.withLock { storage.clear() }
    }
}
