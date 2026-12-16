package app.telemote.core.android

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import app.telemote.core.Bytes
import app.telemote.core.JsonShape
import java.io.InputStream
import java.io.OutputStream
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The credentials file: each TV's sealed credentials, by the TV's id. Immutable. */
internal class SealedCredentials(val entries: Map<String, Bytes>) {
    fun with(id: String, sealed: Bytes): SealedCredentials = SealedCredentials(entries + (id to sealed))

    fun without(id: String): SealedCredentials = if (id in entries) SealedCredentials(entries - id) else this

    override fun equals(other: Any?): Boolean = other is SealedCredentials && other.entries == entries

    override fun hashCode(): Int = entries.hashCode()

    /** Only the ids: the entries are sealed, but they stay out of logs all the same. */
    override fun toString(): String = "SealedCredentials(${entries.size} entries)"

    companion object {
        val EMPTY: SealedCredentials = SealedCredentials(emptyMap())
    }
}

/**
 * The format of the credentials file: `{"version":1,"entries":{"<TV id>":"<base64>"}}`. Decoding is
 * defensive: size and nesting are checked first, and an entry that does not decode is skipped. A
 * file that is not such an object is damaged.
 */
internal object SealedCredentialsSerializer : Serializer<SealedCredentials> {
    const val VERSION: Int = 1

    /** Room for far more TVs than anyone has: an entry is at most about 90 KiB. */
    const val MAXIMUM_BYTES: Int = 8 shl 20
    private const val MAXIMUM_DEPTH = 8
    private const val MAXIMUM_ID_LENGTH = 256

    override val defaultValue: SealedCredentials = SealedCredentials.EMPTY

    override suspend fun readFrom(input: InputStream): SealedCredentials =
        decode(input.readAtMost(MAXIMUM_BYTES + 1)) ?: throw CorruptionException("The credentials file does not decode")

    override suspend fun writeTo(t: SealedCredentials, output: OutputStream) {
        output.write(encode(t))
    }

    fun encode(sealed: SealedCredentials): ByteArray = buildJsonObject {
        put("version", VERSION)
        putJsonObject("entries") {
            for ((id, entry) in sealed.entries) put(id, entry.base64())
        }
    }.toString().toByteArray(Charsets.UTF_8)

    fun decode(bytes: ByteArray): SealedCredentials? {
        if (!JsonShape.fits(bytes, MAXIMUM_BYTES, MAXIMUM_DEPTH)) return null
        val root = try {
            Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: return null
        if ((root["version"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull == null) return null
        val entries = root["entries"] as? JsonObject ?: return null
        val kept = LinkedHashMap<String, Bytes>()
        for ((id, value) in entries) {
            if (id.isEmpty() || id.length > MAXIMUM_ID_LENGTH) continue
            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            val sealed = Bytes.fromBase64(text)?.takeUnless { it.isEmpty() } ?: continue
            kept[id] = sealed
        }
        return SealedCredentials(kept)
    }
}
