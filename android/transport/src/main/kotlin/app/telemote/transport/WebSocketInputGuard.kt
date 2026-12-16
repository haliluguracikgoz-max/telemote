package app.telemote.transport

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.ProtocolException

/**
 * Watches a WebSocket client's input on its way to OkHttp without changing a byte: first the HTTP
 * response head, then (after `101 Switching Protocols`) the frames (RFC 6455 section 5.2).
 *
 * - Every read that returns bytes is a sign of life ([onActivity]): pings and pongs count, although
 *   OkHttp answers and swallows them.
 * - A data message whose frames add up to more than [maximumMessageSize] bytes fails the read with
 *   [TransportError.ConnectionFailed] as soon as a frame header announces it, before OkHttp buffers
 *   the payload.
 * - A text message that is not valid UTF-8 fails the same way (RFC 6455 section 8.1); OkHttp would
 *   decode it leniently.
 * - A response that negotiates an extension fails: Telemote offers none, so frame payloads are the
 *   message bytes and the size check is exact (a compressed frame could inflate past any limit).
 *
 * Anything else malformed is OkHttp's to reject.
 */
internal class WebSocketInputGuard(
    private val input: InputStream,
    private val maximumMessageSize: Long,
    private val onActivity: () -> Unit,
) : InputStream() {
    private enum class Phase { Head, Frames, Passthrough }

    private var phase = Phase.Head
    private val head = ByteArrayOutputStream()
    private var headMatch = 0

    private val header = ByteArray(MAX_HEADER)
    private var headerLength = 0
    private var headerNeeded = 2
    private var payloadRemaining = 0L
    private var frameIsControl = false
    private var frameIsFinal = false
    private var frameIsText = false
    private var messageSize = 0L
    private var messageIsText = false
    private val utf8 = Utf8Validator()

    override fun read(): Int {
        val one = ByteArray(1)
        while (true) {
            val count = read(one, 0, 1)
            if (count < 0) return -1
            if (count == 1) return one[0].toInt() and 0xFF
        }
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val count = input.read(b, off, len)
        if (count > 0) {
            inspect(b, off, count)
            onActivity()
        }
        return count
    }

    override fun skip(n: Long): Long {
        if (n <= 0) return 0
        val scratch = ByteArray(minOf(n, SKIP_BUFFER.toLong()).toInt())
        val count = read(scratch, 0, scratch.size)
        return if (count < 0) 0 else count.toLong()
    }

    override fun available(): Int = input.available()

    override fun close() {
        input.close()
    }

    private fun inspect(bytes: ByteArray, offset: Int, count: Int) {
        var index = offset
        val end = offset + count
        if (phase == Phase.Head) {
            index = scanHead(bytes, index, end)
        }
        if (phase == Phase.Frames) {
            inspectFrames(bytes, index, end)
        }
    }

    /** Collects the response head; returns where the bytes after it start. */
    private fun scanHead(bytes: ByteArray, start: Int, end: Int): Int {
        var index = start
        while (index < end) {
            val byte = bytes[index++]
            head.write(byte.toInt())
            headMatch = when {
                byte == HEAD_END[headMatch] -> headMatch + 1
                byte == HEAD_END[0] -> 1
                else -> 0
            }
            if (headMatch == HEAD_END.size) {
                phase = judgeHead(String(head.toByteArray(), Charsets.ISO_8859_1))
                head.reset()
                return index
            }
            if (head.size() > MAX_HEAD) {
                // OkHttp refuses heads this large itself; stop collecting.
                phase = Phase.Passthrough
                head.reset()
                return end
            }
        }
        return end
    }

    private fun judgeHead(text: String): Phase {
        val lines = text.split("\r\n")
        val status = lines.firstOrNull()?.split(' ')?.getOrNull(1)
        if (status != "101") return Phase.Passthrough
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val name = line.substring(0, colon).trim()
            val value = line.substring(colon + 1).trim()
            if (name.equals("Sec-WebSocket-Extensions", ignoreCase = true) && value.isNotEmpty()) {
                throw ProtocolException("the server negotiated an extension that was not offered")
            }
        }
        return Phase.Frames
    }

    private fun inspectFrames(bytes: ByteArray, start: Int, end: Int) {
        var index = start
        while (index < end) {
            if (payloadRemaining > 0) {
                val take = minOf(payloadRemaining, (end - index).toLong()).toInt()
                if (frameIsText && !utf8.accept(bytes, index, take)) {
                    throw TransportFailure(TransportError.ConnectionFailed)
                }
                payloadRemaining -= take
                index += take
                if (payloadRemaining == 0L) frameDone()
                continue
            }
            header[headerLength++] = bytes[index++]
            if (headerLength == 2) {
                val lengthCode = header[1].toInt() and 0x7F
                val extended = when (lengthCode) {
                    126 -> 2
                    127 -> 8
                    else -> 0
                }
                val mask = if (header[1].toInt() and 0x80 != 0) 4 else 0
                headerNeeded = 2 + extended + mask
            }
            if (headerLength == headerNeeded) headerDone()
        }
    }

    private fun headerDone() {
        val first = header[0].toInt() and 0xFF
        val lengthCode = header[1].toInt() and 0x7F
        val length = when (lengthCode) {
            126 -> ((header[2].toLong() and 0xFF) shl 8) or (header[3].toLong() and 0xFF)
            127 -> (0 until 8).fold(0L) { value, index -> (value shl 8) or (header[2 + index].toLong() and 0xFF) }
            else -> lengthCode.toLong()
        }
        val opcode = first and 0x0F
        val masked = header[1].toInt() and 0x80 != 0
        frameIsFinal = first and 0x80 != 0
        frameIsControl = opcode >= 8
        if (!frameIsControl) {
            val before = if (opcode == CONTINUATION) messageSize else 0L
            // A negative length (the top bit set) is as fatal as a length past the limit.
            if (length < 0 || length > maximumMessageSize - before) {
                throw TransportFailure(TransportError.ConnectionFailed)
            }
            messageSize = before + length
            if (opcode != CONTINUATION) {
                messageIsText = opcode == TEXT
                utf8.reset()
            }
        }
        // Masked payloads are not text yet; OkHttp refuses masked frames from a server anyway.
        frameIsText = !frameIsControl && !masked && messageIsText
        payloadRemaining = length
        headerLength = 0
        headerNeeded = 2
        if (length == 0L) frameDone()
    }

    private fun frameDone() {
        if (frameIsControl || !frameIsFinal) return
        if (frameIsText && !utf8.isComplete) throw TransportFailure(TransportError.ConnectionFailed)
        messageSize = 0
        messageIsText = false
        utf8.reset()
    }

    private companion object {
        const val CONTINUATION = 0
        const val TEXT = 1
        const val MAX_HEADER = 14
        const val MAX_HEAD = 300 * 1024
        const val SKIP_BUFFER = 8 * 1024
        val HEAD_END = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
    }
}

/**
 * Checks bytes as they arrive for well-formed UTF-8 (Unicode table 3-7): no overlong forms, no
 * surrogates, nothing past U+10FFFF. A sequence may span calls.
 */
internal class Utf8Validator {
    private var remaining = 0
    private var lower = CONTINUATION_LOW
    private var upper = CONTINUATION_HIGH

    /** Whether no sequence is cut off: the bytes so far end on a character boundary. */
    val isComplete: Boolean get() = remaining == 0

    fun reset() {
        remaining = 0
        lower = CONTINUATION_LOW
        upper = CONTINUATION_HIGH
    }

    /** Takes [count] bytes of [bytes] from [offset]; false at the first byte that cannot be UTF-8. */
    fun accept(bytes: ByteArray, offset: Int, count: Int): Boolean {
        for (index in offset until offset + count) {
            if (!accept(bytes[index].toInt() and 0xFF)) return false
        }
        return true
    }

    private fun accept(byte: Int): Boolean {
        if (remaining > 0) {
            if (byte < lower || byte > upper) return false
            remaining -= 1
            lower = CONTINUATION_LOW
            upper = CONTINUATION_HIGH
            return true
        }
        when (byte) {
            in 0x00..0x7F -> Unit
            in 0xC2..0xDF -> expect(1, CONTINUATION_LOW, CONTINUATION_HIGH)
            0xE0 -> expect(2, 0xA0, CONTINUATION_HIGH)
            in 0xE1..0xEC, 0xEE, 0xEF -> expect(2, CONTINUATION_LOW, CONTINUATION_HIGH)
            0xED -> expect(2, CONTINUATION_LOW, 0x9F)
            0xF0 -> expect(3, 0x90, CONTINUATION_HIGH)
            in 0xF1..0xF3 -> expect(3, CONTINUATION_LOW, CONTINUATION_HIGH)
            0xF4 -> expect(3, CONTINUATION_LOW, 0x8F)
            else -> return false
        }
        return true
    }

    private fun expect(count: Int, low: Int, high: Int) {
        remaining = count
        lower = low
        upper = high
    }

    private companion object {
        const val CONTINUATION_LOW = 0x80
        const val CONTINUATION_HIGH = 0xBF
    }
}
