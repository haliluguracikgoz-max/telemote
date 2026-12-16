package app.telemote.protocols.androidtv

import app.telemote.core.Bytes
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** Protobuf wire types. Groups (3 and 4) are not used by the Android TV messages and are rejected. */
internal enum class WireType(val raw: Int) {
    Varint(0),
    Fixed64(1),
    LengthDelimited(2),
    Fixed32(5),
}

/**
 * Reads the fields of one protobuf message (docs/protocols/androidtv.md §12). Defensive: every
 * length is checked against the bytes that are left, varints are at most 10 bytes, tags must fit in
 * 32 bits, and messages nest at most [MAXIMUM_DEPTH] deep. Errors are [WireException]s; nothing
 * else is thrown.
 */
internal class ProtobufReader private constructor(
    private val buffer: ByteArray,
    private var position: Int,
    private val end: Int,
    private val depth: Int,
) {
    /** A reader for a whole top-level message. */
    constructor(bytes: ByteArray) : this(bytes, 0, bytes.size, 1)

    /** The next field, or null at the end of the message. */
    fun nextField(): ProtobufField? {
        if (position >= end) return null
        val tag = readVarint()
        if (tag ushr 32 != 0L) throw WireException(WireError.InvalidTag)
        val number = (tag ushr 3).toInt()
        val rawWireType = (tag and 7).toInt()
        if (number == 0) throw WireException(WireError.InvalidFieldNumber)
        if (rawWireType == 3 || rawWireType == 4) throw WireException(WireError.GroupNotSupported)
        return when (rawWireType) {
            WireType.Varint.raw -> field(number, WireType.Varint, readVarint())
            WireType.Fixed64.raw -> field(number, WireType.Fixed64, readLittleEndian(byteCount = 8))
            WireType.Fixed32.raw -> field(number, WireType.Fixed32, readLittleEndian(byteCount = 4))
            WireType.LengthDelimited.raw -> {
                val length = readVarint()
                // Unsigned: a "negative" length is far beyond what is left.
                if (length < 0 || length > end - position) throw WireException(WireError.Truncated)
                val start = position
                position += length.toInt()
                ProtobufField(number, WireType.LengthDelimited, 0, start, position, buffer, depth)
            }
            else -> throw WireException(WireError.InvalidWireType)
        }
    }

    private fun field(number: Int, wireType: WireType, value: Long): ProtobufField =
        ProtobufField(number, wireType, value, 0, 0, buffer, depth)

    private fun readLittleEndian(byteCount: Int): Long {
        if (end - position < byteCount) throw WireException(WireError.Truncated)
        var value = 0L
        for (offset in 0 until byteCount) {
            value = value or ((buffer[position + offset].toLong() and 0xFF) shl (8 * offset))
        }
        position += byteCount
        return value
    }

    /** At most 10 bytes; bits above 64 are dropped, as every protobuf runtime does. */
    private fun readVarint(): Long {
        var value = 0L
        for (index in 0 until MAXIMUM_VARINT_SIZE) {
            if (position >= end) throw WireException(WireError.Truncated)
            val byte = buffer[position].toInt() and 0xFF
            position += 1
            value = value or ((byte and 0x7F).toLong() shl (7 * index))
            if (byte and 0x80 == 0) return value
        }
        throw WireException(WireError.VarintTooLong)
    }

    companion object {
        /** Nesting limit. The outer message is depth 1 (`max_message_depth` in the fuzz fixtures). */
        const val MAXIMUM_DEPTH: Int = 32
        private const val MAXIMUM_VARINT_SIZE = 10

        /** A reader for an embedded message: `buffer[start, end)` at nesting [depth]. */
        fun nested(buffer: ByteArray, start: Int, end: Int, depth: Int): ProtobufReader {
            if (depth > MAXIMUM_DEPTH) throw WireException(WireError.MaxDepth)
            return ProtobufReader(buffer, start, end, depth)
        }
    }
}

/**
 * One field read from a message: its number and its raw value, with typed accessors that check the
 * wire type ([WireError.WireTypeMismatch] otherwise). A length-delimited value is `buffer[start, end)`
 * of the message's buffer (shared, not copied).
 */
internal class ProtobufField(
    val number: Int,
    val wireType: WireType,
    /** The varint or fixed value; 0 for a length-delimited field. */
    private val raw: Long,
    private val start: Int,
    private val end: Int,
    private val buffer: ByteArray,
    /** Nesting depth of the message this field belongs to. */
    private val depth: Int,
) {
    /** The raw varint (64 bits, unsigned). */
    fun varint(): Long {
        if (wireType != WireType.Varint) throw WireException(WireError.WireTypeMismatch)
        return raw
    }

    /** An `int32` or enum value: the low 32 bits of the varint, as protobuf runtimes read them. */
    fun int32(): Int = varint().toInt()

    fun uint32(): UInt = varint().toUInt()

    fun bool(): Boolean = varint() != 0L

    /** The value of a fixed64 or fixed32 field (for tests; the messages skip them as unknown). */
    fun fixed(): Long {
        if (wireType != WireType.Fixed64 && wireType != WireType.Fixed32) {
            throw WireException(WireError.WireTypeMismatch)
        }
        return raw
    }

    fun bytes(): Bytes {
        requireLengthDelimited()
        return Bytes.wrap(buffer.copyOfRange(start, end))
    }

    /** A `string` field: valid UTF-8 or [WireError.InvalidUtf8]. */
    fun string(): String {
        requireLengthDelimited()
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(buffer, start, end - start)).toString()
        } catch (_: CharacterCodingException) {
            throw WireException(WireError.InvalidUtf8)
        }
    }

    /** A reader for an embedded message, one level deeper. */
    fun message(): ProtobufReader {
        requireLengthDelimited()
        return ProtobufReader.nested(buffer, start, end, depth + 1)
    }

    private fun requireLengthDelimited() {
        if (wireType != WireType.LengthDelimited) throw WireException(WireError.WireTypeMismatch)
    }
}
