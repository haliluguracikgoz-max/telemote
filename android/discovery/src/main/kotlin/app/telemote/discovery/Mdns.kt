// Ported from ios/Packages/Discovery/Sources/Discovery/Bonjour/Bonjour.swift. Bonjour is DNS-SD over
// multicast DNS; Android reaches it through NsdManager (NsdBrowser).
package app.telemote.discovery

import kotlin.time.Duration
import kotlinx.coroutines.flow.Flow

/** The DNS-SD service types discovery browses. */
object MdnsServiceType {
    /** Android TV / Google TV remote service (Android TV Remote v2). */
    const val ANDROID_TV_REMOTE = "_androidtvremote2._tcp"

    /** Samsung Tizen multiscreen: TXT `se` holds the device-info URL. */
    const val SAMSUNG_MULTISCREEN = "_samsungmsf._tcp"

    /** AirPlay receivers: TVs report their maker in TXT `manufacturer`. */
    const val AIR_PLAY = "_airplay._tcp"

    /** Google Cast receivers: TXT `fn` is the name and `md` the model. */
    const val GOOGLE_CAST = "_googlecast._tcp"

    /** Every type a scan browses. */
    val ALL: List<String> = listOf(ANDROID_TV_REMOTE, SAMSUNG_MULTISCREEN, AIR_PLAY, GOOGLE_CAST)
}

/**
 * The key/value pairs of a DNS-SD TXT record (RFC 6763 §6). Keys are case-insensitive (stored
 * lower-cased), the first occurrence of a key wins and a key without `=` has an empty value.
 */
class TxtRecord private constructor(val entries: Map<String, String>) {
    operator fun get(key: String): String? = entries[key.lowercase()]

    override fun equals(other: Any?): Boolean = other is TxtRecord && other.entries == entries

    override fun hashCode(): Int = entries.hashCode()

    override fun toString(): String = "TxtRecord(keys=${entries.keys})"

    companion object {
        val EMPTY: TxtRecord = TxtRecord(emptyMap())

        /** Larger wire-format records are refused unread. */
        const val MAXIMUM_WIRE_BYTES = 8192

        /** From a dictionary: keys in sorted order, lower-cased; an empty key is dropped. */
        fun of(dictionary: Map<String, String>): TxtRecord {
            val entries = LinkedHashMap<String, String>()
            for (key in dictionary.keys.sorted()) {
                val normalized = key.lowercase()
                val value = dictionary[key] ?: continue
                if (normalized.isEmpty() || entries.containsKey(normalized)) continue
                entries[normalized] = value
            }
            return TxtRecord(entries)
        }

        /**
         * From NSD attributes (`NsdServiceInfo.getAttributes`): a null value is an empty one, a key
         * that is not printable ASCII or a value that is not UTF-8 is dropped. A record that would
         * take more than [MAXIMUM_WIRE_BYTES] on the wire is refused (empty), as [fromWireFormat]
         * refuses it.
         */
        fun fromAttributes(attributes: Map<String, ByteArray?>): TxtRecord {
            var wireBytes = 0L
            for ((key, value) in attributes) {
                wireBytes += 1L + Utf8.length(key) + (if (value == null) 0 else 1 + value.size)
            }
            if (wireBytes > MAXIMUM_WIRE_BYTES) return EMPTY
            val entries = LinkedHashMap<String, String>()
            for (key in attributes.keys.sorted()) {
                if (key.isEmpty() || !key.all { it.code in AsciiByte.SPACE until AsciiByte.DELETE }) continue
                val normalized = key.lowercase()
                if (entries.containsKey(normalized)) continue
                val raw = attributes[key]
                val value = if (raw == null) "" else Utf8.decode(raw) ?: continue
                entries[normalized] = value
            }
            return TxtRecord(entries)
        }

        /** From the wire format: length-prefixed strings. Null when a length runs past the end. */
        fun fromWireFormat(data: ByteArray): TxtRecord? {
            if (data.size > MAXIMUM_WIRE_BYTES) return null
            val entries = LinkedHashMap<String, String>()
            var index = 0
            while (index < data.size) {
                val length = data[index].toInt() and 0xFF
                index += 1
                if (length > data.size - index) return null
                add(data, index, index + length, entries)
                index += length
            }
            return TxtRecord(entries)
        }

        /** The entries of [preferred] and those of [other] whose keys [preferred] lacks. */
        internal fun merged(preferred: TxtRecord, other: TxtRecord): TxtRecord {
            if (other.entries.isEmpty()) return preferred
            if (preferred.entries.isEmpty()) return other
            val entries = LinkedHashMap(preferred.entries)
            for ((key, value) in other.entries) {
                entries.putIfAbsent(key, value)
            }
            return TxtRecord(entries)
        }

        private fun add(data: ByteArray, from: Int, to: Int, entries: MutableMap<String, String>) {
            var separator = -1
            for (position in from until to) {
                if (data[position].toInt() == '='.code) {
                    separator = position
                    break
                }
            }
            val keyEnd = if (separator >= 0) separator else to
            if (keyEnd == from) return
            for (position in from until keyEnd) {
                val byte = data[position].toInt() and 0xFF
                if (byte < AsciiByte.SPACE || byte >= AsciiByte.DELETE) return
            }
            val key = String(data, from, keyEnd - from, Charsets.US_ASCII).lowercase()
            if (entries.containsKey(key)) return
            if (separator < 0) {
                entries[key] = ""
                return
            }
            entries[key] = Utf8.decode(data, separator + 1, to) ?: return
        }
    }
}

/** A DNS-SD service instance, as a browse found it. */
data class MdnsService(
    /** The instance name (often the device's name). */
    val name: String,
    /** For example `_samsungmsf._tcp`. */
    val type: String,
    val domain: String = "local.",
    /** Empty from an Android browse: NSD reports the TXT record with the resolution. */
    val txt: TxtRecord = TxtRecord.EMPTY,
)

/** What resolving a service gave. */
data class MdnsResolution(
    /** The service's address literals, IPv4 first; scans use only the IPv4 ones. */
    val addresses: List<String>,
    val txt: TxtRecord = TxtRecord.EMPTY,
)

/** DNS-SD browsing and resolution. The Android implementation is [NsdBrowser]; tests use fakes. */
interface MdnsBrowsing {
    /**
     * Browses [serviceTypes] until the collection is cancelled. A service can be reported again
     * (another interface, a new announcement).
     */
    fun browse(serviceTypes: List<String>): Flow<MdnsService>

    /** The IPv4 addresses and TXT record of [service]; null when it cannot be resolved within [timeout]. */
    suspend fun resolve(service: MdnsService, timeout: Duration): MdnsResolution?
}
