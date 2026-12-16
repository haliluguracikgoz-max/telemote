package app.telemote.core

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull

/**
 * A cheap check before decoding stored JSON: the size and the nesting depth of arrays and objects, so
 * damaged or hostile data can never exhaust memory or the stack. It does not validate the JSON; the
 * decoder does. The stores in :core-android use it for their own files.
 */
object JsonShape {
    /**
     * Whether [bytes] is at most [maximumBytes] long, nests at most [maximumDepth] deep and closes
     * every bracket and string. Brackets inside strings do not count.
     */
    fun fits(bytes: ByteArray, maximumBytes: Int, maximumDepth: Int): Boolean {
        if (bytes.size > maximumBytes) return false
        var depth = 0
        var isInString = false
        var isEscaped = false
        for (byte in bytes) {
            if (isInString) {
                when {
                    isEscaped -> isEscaped = false
                    byte == BACKSLASH -> isEscaped = true
                    byte == QUOTE -> isInString = false
                }
                continue
            }
            when (byte) {
                QUOTE -> isInString = true
                OPEN_ARRAY, OPEN_OBJECT -> {
                    depth += 1
                    if (depth > maximumDepth) return false
                }
                CLOSE_ARRAY, CLOSE_OBJECT -> {
                    depth -= 1
                    if (depth < 0) return false
                }
            }
        }
        return depth == 0 && !isInString
    }

    private const val QUOTE = '"'.code.toByte()
    private const val BACKSLASH = '\\'.code.toByte()
    private const val OPEN_ARRAY = '['.code.toByte()
    private const val CLOSE_ARRAY = ']'.code.toByte()
    private const val OPEN_OBJECT = '{'.code.toByte()
    private const val CLOSE_OBJECT = '}'.code.toByte()
}

/**
 * How stored JSON is written and read: nulls left out, defaults written, unknown keys ignored, so a
 * field added to the contract later never fails an older file. The keys are the Kotlin contract's
 * own, not iOS's: the files never leave the device (ADR 0005, decision 4).
 */
@OptIn(ExperimentalSerializationApi::class)
internal val storedJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

/**
 * The format of the saved TV list: a versioned JSON object, `{"version":1,"devices":[...],
 * "lastUsedID":"...","pendingRemovals":[...]}`, the envelope of iOS (the TVs inside use [storedJson]
 * keys). Decoding is defensive: size and nesting are checked first, a TV that does not decode
 * (damaged, or from a newer version) is skipped instead of failing the whole list, and duplicate ids
 * and dangling references are dropped.
 */
object DeviceListCoding {
    const val VERSION: Int = 1
    const val MAXIMUM_BYTES: Int = 1 shl 20
    const val MAXIMUM_DEPTH: Int = 16

    @Serializable
    private class Envelope(
        val version: Int,
        val devices: List<TVDevice>,
        @SerialName("lastUsedID") val lastUsedId: DeviceId? = null,
        val pendingRemovals: List<DeviceId>,
    )

    /** The UTF-8 JSON of [saved]. */
    fun encode(saved: SavedDevices): ByteArray = storedJson.encodeToString(
        Envelope.serializer(),
        Envelope(VERSION, saved.devices, saved.lastUsedId, saved.pendingRemovals),
    ).toByteArray(Charsets.UTF_8)

    /** The saved TVs in [bytes], or null when it is not a saved TV list at all. */
    fun decode(bytes: ByteArray): SavedDevices? {
        if (!JsonShape.fits(bytes, MAXIMUM_BYTES, MAXIMUM_DEPTH)) return null
        val root = try {
            storedJson.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: return null
        if ((root["version"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull == null) return null
        val devices = root["devices"] as? JsonArray ?: return null
        val removals = when (val element = root["pendingRemovals"]) {
            null, JsonNull -> JsonArray(emptyList())
            is JsonArray -> element
            else -> return null
        }

        val ids = HashSet<DeviceId>()
        val kept = devices.mapNotNull { lossy<TVDevice>(it) }.filter { ids.add(it.id) }
        val pending = HashSet<DeviceId>()
        val pendingRemovals = removals.mapNotNull { lossy<DeviceId>(it) }.filter { it !in ids && pending.add(it) }
        val lastUsed = root["lastUsedID"]?.let { lossy<DeviceId>(it) }?.takeIf { it in ids }
        return SavedDevices(kept, lastUsed, pendingRemovals)
    }

    /** A value that is null instead of failing when it does not decode. */
    private inline fun <reified T> lossy(element: JsonElement): T? = try {
        storedJson.decodeFromJsonElement<T>(element)
    } catch (_: IllegalArgumentException) {
        // SerializationException, and the limits checked when a value is built.
        null
    }
}

/** Why credentials could not be read or stored. Safe to log: it never carries a secret. */
sealed class CredentialStoreError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    override fun fillInStackTrace(): Throwable = this

    /** The credentials are larger than one entry may be (64 KiB once encoded). */
    data object TooLarge : CredentialStoreError("credentials too large")

    /**
     * The secure storage cannot be used now (on Android, the Keystore or the file failed): nothing was
     * read or written, and the next call tries again. It never means the TV must pair again (#21).
     */
    class Unavailable(cause: Throwable) : CredentialStoreError("credential storage unavailable", cause)
}

/**
 * How one TV's credentials are kept before they are encrypted: compact JSON, at most 64 KiB. Data
 * that does not decode (damaged, or written by an unknown version) reads as no credentials, so the
 * TV asks to pair again instead of failing.
 */
object CredentialCoding {
    const val MAXIMUM_BYTES: Int = 64 * 1_024
    const val MAXIMUM_DEPTH: Int = 8

    /** The UTF-8 JSON of [credentials]; throws [CredentialStoreError.TooLarge] above the limit. */
    fun encode(credentials: DeviceCredentials): ByteArray {
        val bytes = storedJson.encodeToString(DeviceCredentials.serializer(), credentials).toByteArray(Charsets.UTF_8)
        if (bytes.size > MAXIMUM_BYTES) throw CredentialStoreError.TooLarge
        return bytes
    }

    /** The credentials in [bytes], or null when they do not decode. */
    fun decode(bytes: ByteArray): DeviceCredentials? {
        if (!JsonShape.fits(bytes, MAXIMUM_BYTES, MAXIMUM_DEPTH)) return null
        return try {
            storedJson.decodeFromString(DeviceCredentials.serializer(), bytes.toString(Charsets.UTF_8))
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
