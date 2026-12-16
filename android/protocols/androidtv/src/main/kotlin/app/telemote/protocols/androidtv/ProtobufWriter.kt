package app.telemote.protocols.androidtv

import app.telemote.core.Bytes

/**
 * Writes protobuf fields in the order they are added. Messages write their fields in field-number
 * order and skip proto3 default values, so the output matches other runtimes byte for byte
 * (`roundtrip: true` fixtures).
 */
internal class ProtobufWriter {
    private var buffer = ByteArray(INITIAL_CAPACITY)
    private var count = 0

    /** A copy of what was written. */
    fun toByteArray(): ByteArray = buffer.copyOf(count)

    fun isEmpty(): Boolean = count == 0

    /** [value] as an unsigned 64-bit varint. */
    fun writeVarint(value: Long) {
        var remaining = value
        while (remaining ushr 7 != 0L) {
            writeByte(((remaining and 0x7F) or 0x80).toInt())
            remaining = remaining ushr 7
        }
        writeByte(remaining.toInt())
    }

    fun writeTag(number: Int, wireType: WireType) {
        writeVarint((number.toLong() shl 3) or wireType.raw.toLong())
    }

    /** An `int32` or enum value. Negative numbers take 10 bytes, as in every protobuf runtime. */
    fun writeInt32(number: Int, value: Int) {
        writeTag(number, WireType.Varint)
        writeVarint(value.toLong())
    }

    fun writeUInt32(number: Int, value: UInt) {
        writeTag(number, WireType.Varint)
        writeVarint(value.toLong())
    }

    fun writeBool(number: Int, value: Boolean) {
        writeTag(number, WireType.Varint)
        writeVarint(if (value) 1 else 0)
    }

    /** A `bytes` field, or the body of a `string` or embedded message. */
    fun writeBytes(number: Int, value: ByteArray) {
        writeTag(number, WireType.LengthDelimited)
        writeVarint(value.size.toLong())
        writeRaw(value)
    }

    fun writeBytes(number: Int, value: Bytes) {
        writeBytes(number, value.toByteArray())
    }

    /** A `string` field. Its length is counted in UTF-8 bytes, not characters. */
    fun writeString(number: Int, value: String) {
        writeBytes(number, value.toByteArray(Charsets.UTF_8))
    }

    /** An embedded message, written even when it is empty (`12 00` sets an empty message). */
    fun writeMessage(number: Int, message: WireMessage) {
        writeBytes(number, message.serialized())
    }

    /**
     * An optional embedded message: embedded messages have explicit presence, so a message that is
     * set is written even when it is empty, and a missing one is not written.
     */
    fun writeMessageIfPresent(number: Int, message: WireMessage?) {
        if (message != null) writeMessage(number, message)
    }

    // proto3 scalars have implicit presence: default values are not written.

    fun writeInt32IfSet(number: Int, value: Int) {
        if (value != 0) writeInt32(number, value)
    }

    fun writeUInt32IfSet(number: Int, value: UInt) {
        if (value != 0u) writeUInt32(number, value)
    }

    fun writeBoolIfSet(number: Int, value: Boolean) {
        if (value) writeBool(number, true)
    }

    fun writeStringIfSet(number: Int, value: String) {
        if (value.isNotEmpty()) writeString(number, value)
    }

    fun writeBytesIfSet(number: Int, value: Bytes) {
        if (!value.isEmpty()) writeBytes(number, value)
    }

    /** Bytes without a tag or length (frames). */
    fun writeRaw(value: ByteArray) {
        ensureCapacity(count + value.size)
        value.copyInto(buffer, destinationOffset = count)
        count += value.size
    }

    private fun writeByte(value: Int) {
        ensureCapacity(count + 1)
        buffer[count] = value.toByte()
        count += 1
    }

    private fun ensureCapacity(required: Int) {
        if (required <= buffer.size) return
        buffer = buffer.copyOf(maxOf(required, buffer.size * 2))
    }

    private companion object {
        const val INITIAL_CAPACITY = 64
    }
}
