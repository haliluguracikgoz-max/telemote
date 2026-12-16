// CEO contract (ADR 0005). Propose changes through the CEO session.
package app.telemote.core

import java.util.Base64
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * Immutable bytes compared by content (a `ByteArray` compares by identity): certificates,
 * fingerprints and binary frames. Serialized as base64. `toString` shows only the size, so a secret
 * never reaches a log by accident.
 */
@Serializable(with = BytesSerializer::class)
class Bytes private constructor(private val array: ByteArray) {
    val size: Int get() = array.size

    fun isEmpty(): Boolean = array.isEmpty()

    operator fun get(index: Int): Byte = array[index]

    /** The byte at [index] as 0..255. */
    fun unsigned(index: Int): Int = array[index].toInt() and 0xFF

    /** A copy of the bytes. */
    fun toByteArray(): ByteArray = array.copyOf()

    fun copyOfRange(fromIndex: Int, toIndex: Int): Bytes = Bytes(array.copyOfRange(fromIndex, toIndex))

    operator fun plus(other: Bytes): Bytes = Bytes(array + other.array)

    /** Lower-case hex. Only for values that are not secret (fingerprints, test output). */
    fun hex(): String {
        val out = CharArray(array.size * 2)
        array.forEachIndexed { index, byte ->
            val value = byte.toInt() and 0xFF
            out[index * 2] = HEX_DIGITS[value ushr 4]
            out[index * 2 + 1] = HEX_DIGITS[value and 0x0F]
        }
        return String(out)
    }

    fun base64(): String = Base64.getEncoder().encodeToString(array)

    /** Decodes UTF-8, replacing malformed input. */
    fun decodeUtf8(): String = String(array, Charsets.UTF_8)

    override fun equals(other: Any?): Boolean = other is Bytes && array.contentEquals(other.array)

    override fun hashCode(): Int = array.contentHashCode()

    override fun toString(): String = "Bytes(size=${array.size})"

    companion object {
        private const val HEX_DIGITS = "0123456789abcdef"

        val EMPTY: Bytes = Bytes(ByteArray(0))

        /** A copy of [array]. */
        fun of(array: ByteArray): Bytes = Bytes(array.copyOf())

        /** Bytes from values 0..255 (or -128..127). */
        fun of(vararg values: Int): Bytes = Bytes(ByteArray(values.size) { values[it].toByte() })

        /**
         * Takes [array] without copying. Only for an array nobody else keeps or changes, such as a
         * buffer a read just filled.
         */
        fun wrap(array: ByteArray): Bytes = Bytes(array)

        fun fromBase64(text: String): Bytes? =
            try {
                Bytes(Base64.getDecoder().decode(text))
            } catch (_: IllegalArgumentException) {
                null
            }

        /** Parses hex (either case, no separators), or null. */
        fun fromHex(text: String): Bytes? {
            if (text.length % 2 != 0) return null
            val out = ByteArray(text.length / 2)
            for (index in out.indices) {
                val high = Character.digit(text[index * 2], 16)
                val low = Character.digit(text[index * 2 + 1], 16)
                if (high < 0 || low < 0 || !text[index * 2].isAsciiHex() || !text[index * 2 + 1].isAsciiHex()) {
                    return null
                }
                out[index] = ((high shl 4) or low).toByte()
            }
            return Bytes(out)
        }

        private fun Char.isAsciiHex(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
    }
}

/** The UTF-8 encoding of this string. */
fun String.encodeUtf8(): Bytes = Bytes.wrap(toByteArray(Charsets.UTF_8))

internal object BytesSerializer : KSerializer<Bytes> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("app.telemote.core.Bytes", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Bytes) = encoder.encodeString(value.base64())

    override fun deserialize(decoder: Decoder): Bytes =
        Bytes.fromBase64(decoder.decodeString()) ?: throw SerializationException("Invalid base64")
}
