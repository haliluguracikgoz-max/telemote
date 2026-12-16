package app.telemote.protocols.androidtv

import app.telemote.core.Bytes

/**
 * Every message on both ports is preceded by its length as a protobuf varint (§4). The limits are
 * ours: a TV message never comes close to them, and a length-delimited stream cannot resynchronise,
 * so a violation closes the connection.
 */
internal object Framing {
    const val MAXIMUM_MESSAGE_SIZE: Int = 65_536
    const val MAXIMUM_LENGTH_PREFIX_SIZE: Int = 5

    /** The payload with its length prefix, ready to write to the TLS stream. */
    fun frame(payload: ByteArray): Bytes = frames(listOf(payload))

    /** Several payloads in one write, in order. */
    fun frames(payloads: List<ByteArray>): Bytes {
        val writer = ProtobufWriter()
        for (payload in payloads) {
            writer.writeVarint(payload.size.toLong())
            writer.writeRaw(payload)
        }
        return Bytes.wrap(writer.toByteArray())
    }
}

/**
 * Collects incoming chunks (cut anywhere) and returns complete payloads. A declared length above
 * [Framing.MAXIMUM_MESSAGE_SIZE] or a length prefix longer than 5 bytes throws as soon as it is seen,
 * before the body is buffered. Not thread-safe: one reader owns it.
 */
internal class FrameDecoder {
    private var buffer = ByteArray(INITIAL_CAPACITY)
    private var count = 0

    /** Bytes waiting for the rest of their frame. */
    val bufferedByteCount: Int get() = count

    fun append(chunk: Bytes): List<ByteArray> = append(chunk.toByteArray())

    /** Appends [chunk] and returns the payloads it completed, in order. */
    fun append(chunk: ByteArray): List<ByteArray> {
        ensureCapacity(count + chunk.size)
        chunk.copyInto(buffer, destinationOffset = count)
        count += chunk.size
        val payloads = ArrayList<ByteArray>()
        var start = 0
        while (true) {
            val prefix = lengthPrefix(start)
            if (prefix < 0) break
            val length = (prefix ushr 8).toInt()
            val bodyStart = start + (prefix and 0xFF).toInt()
            if (count - bodyStart < length) break
            payloads.add(buffer.copyOfRange(bodyStart, bodyStart + length))
            start = bodyStart + length
        }
        if (start > 0) {
            buffer.copyInto(buffer, destinationOffset = 0, startIndex = start, endIndex = count)
            count -= start
        }
        return payloads
    }

    /**
     * The declared length (shifted left by 8) and the size of its prefix (low 8 bits) at [start], or
     * -1 when the prefix is not complete yet.
     */
    private fun lengthPrefix(start: Int): Long {
        var length = 0L
        var index = start
        while (index < count) {
            val byte = buffer[index].toInt() and 0xFF
            length = length or ((byte and 0x7F).toLong() shl (7 * (index - start)))
            index += 1
            if (byte and 0x80 == 0) {
                if (length > Framing.MAXIMUM_MESSAGE_SIZE) throw WireException(WireError.FrameTooLarge)
                return (length shl 8) or (index - start).toLong()
            }
            if (index - start >= Framing.MAXIMUM_LENGTH_PREFIX_SIZE) {
                throw WireException(WireError.LengthPrefixTooLong)
            }
        }
        return -1
    }

    private fun ensureCapacity(required: Int) {
        if (required <= buffer.size) return
        buffer = buffer.copyOf(maxOf(required, buffer.size * 2))
    }

    private companion object {
        const val INITIAL_CAPACITY = 256
    }
}
