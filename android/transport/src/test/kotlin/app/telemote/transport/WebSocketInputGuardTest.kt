package app.telemote.transport

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.ProtocolException
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class WebSocketInputGuardTest {
    private val upgrade = ("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
        "Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=\r\n\r\n").toByteArray()

    @Test
    fun passesEveryByteThroughUnchangedAndReportsActivity() {
        val input = upgrade + frame(0x81, "hello".toByteArray()) + frame(0x89, byteArrayOf()) + frame(0x8A, "tv".toByteArray())
        var activity = 0
        val guard = WebSocketInputGuard(ByteArrayInputStream(input), maximumMessageSize = 1_024) { activity += 1 }
        assertContentEquals(input, guard.readBytes())
        assertTrue(activity > 0)
    }

    @Test
    fun everyReadOfPingsAndPongsCountsAsActivity() {
        val frames = frame(0x89, byteArrayOf()) + frame(0x8A, byteArrayOf())
        var activity = 0
        val guard = WebSocketInputGuard(Trickle(upgrade + frames), maximumMessageSize = 1_024) { activity += 1 }
        assertEquals(upgrade.size + frames.size, guard.readBytes().size)
        assertEquals(upgrade.size + frames.size, activity)
    }

    @Test
    fun aMessagePastTheLimitFailsAtItsHeader() {
        for (stream in streams(upgrade + frame(0x82, ByteArray(2_048)))) {
            assertTooLarge(stream)
        }
        assertEquals(upgrade.size + 4 + 1_024, read(upgrade + frame(0x82, ByteArray(1_024))).size)
    }

    @Test
    fun fragmentsAddUpAndControlFramesInBetweenDoNotCount() {
        val within = frame(0x01, ByteArray(600)) + frame(0x89, ByteArray(100)) + frame(0x80, ByteArray(424))
        assertEquals((upgrade + within).size, read(upgrade + within).size)
        val past = frame(0x02, ByteArray(512)) + frame(0x00, ByteArray(512)) + frame(0x80, ByteArray(1))
        for (stream in streams(upgrade + past)) assertTooLarge(stream)
        // The count starts again with each message.
        val two = frame(0x82, ByteArray(1_000)) + frame(0x82, ByteArray(1_000))
        assertEquals((upgrade + two).size, read(upgrade + two).size)
    }

    @Test
    fun hugeAndNegativeLengthsFail() {
        val huge = byteArrayOf(0x82.toByte(), 127, 0x7F) + ByteArray(7) { 0xFF.toByte() } + byteArrayOf(1, 2, 3)
        val negative = byteArrayOf(0x82.toByte(), 127) + ByteArray(8) { 0xFF.toByte() }
        val sixteenBit = byteArrayOf(0x82.toByte(), 126, 0x04, 0x01) // 1025 bytes
        for (frames in listOf(huge, negative, sixteenBit)) {
            for (stream in streams(upgrade + frames)) assertTooLarge(stream)
        }
    }

    @Test
    fun maskedFramesAreSizedWithTheirMaskKey() {
        val masked = byteArrayOf(0x82.toByte(), (0x80 or 5).toByte(), 1, 2, 3, 4, 9, 9, 9, 9, 9) + frame(0x82, ByteArray(1_024))
        assertEquals((upgrade + masked).size, read(upgrade + masked).size)
    }

    @Test
    fun anythingButASwitchIsLeftToOkHttp() {
        val refusal = "HTTP/1.1 403 Forbidden\r\nContent-Length: 4096\r\n\r\n".toByteArray() + ByteArray(4_096) { 0x7F }
        assertEquals(refusal.size, read(refusal).size)
        val endless = "HTTP/1.1 101 Switching Protocols\r\nX-Pad: ".toByteArray() + ByteArray(400 * 1_024) { 'a'.code.toByte() }
        assertEquals(endless.size, read(endless).size)
    }

    @Test
    fun anExtensionInTheUpgradeAnswerFails() {
        val head = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nsec-websocket-extensions: permessage-deflate\r\n\r\n"
        for (stream in streams(head.toByteArray())) {
            assertFailsWith<ProtocolException> { WebSocketInputGuard(stream, 1_024) {}.readBytes() }
        }
        val empty = "HTTP/1.1 101 Switching Protocols\r\nSec-WebSocket-Extensions:\r\n\r\n".toByteArray()
        assertEquals(empty.size, read(empty).size)
    }

    @Test
    fun textMessagesMustBeUtf8() {
        val invalid = listOf(
            frame(0x81, byteArrayOf(0xC3.toByte(), 0x28)),
            frame(0x81, byteArrayOf(0xC0.toByte(), 0x80.toByte())), // overlong
            frame(0x81, byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte())), // a surrogate
            frame(0x81, byteArrayOf(0xF4.toByte(), 0x90.toByte(), 0x80.toByte(), 0x80.toByte())), // past U+10FFFF
            frame(0x81, byteArrayOf(0xE2.toByte(), 0x82.toByte())), // cut off at the end of the message
            frame(0x01, byteArrayOf(0xE2.toByte())) + frame(0x89, byteArrayOf()) + frame(0x80, byteArrayOf(0x41)),
        )
        for (frames in invalid) {
            for (stream in streams(upgrade + frames)) assertTooLarge(stream)
        }
        // A character may span fragments, and binary messages are not text.
        val euro = "€😀".toByteArray()
        val valid = frame(0x01, euro.copyOfRange(0, 2)) + frame(0x80, euro.copyOfRange(2, euro.size)) +
            frame(0x82, byteArrayOf(0xC3.toByte(), 0x28))
        for (stream in streams(upgrade + valid)) {
            assertEquals((upgrade + valid).size, WebSocketInputGuard(stream, 1_024) {}.readBytes().size)
        }
    }

    @Test
    fun theValidatorFollowsTheUnicodeTable() {
        val valid = listOf("", "plain", "é", "€", "😀", "�", "\u007F", "퟿", "", String(Character.toChars(0x10FFFF)))
        for (text in valid) {
            val validator = Utf8Validator()
            val bytes = text.toByteArray()
            assertTrue(validator.accept(bytes, 0, bytes.size) && validator.isComplete, text)
        }
        val invalid = listOf(
            byteArrayOf(0x80.toByte()), byteArrayOf(0xC1.toByte(), 0xBF.toByte()), byteArrayOf(0xE0.toByte(), 0x9F.toByte(), 0xBF.toByte()),
            byteArrayOf(0xF0.toByte(), 0x8F.toByte(), 0xBF.toByte(), 0xBF.toByte()), byteArrayOf(0xF5.toByte()), byteArrayOf(0xFF.toByte()),
        )
        for (bytes in invalid) {
            assertFalse(Utf8Validator().accept(bytes, 0, bytes.size), bytes.joinToString())
        }
        val partial = Utf8Validator()
        assertTrue(partial.accept(byteArrayOf(0xF0.toByte(), 0x9F.toByte()), 0, 2))
        assertFalse(partial.isComplete)
        partial.reset()
        assertTrue(partial.isComplete)
    }

    private fun assertTooLarge(stream: InputStream) {
        val failure = assertFailsWith<TransportFailure> { WebSocketInputGuard(stream, maximumMessageSize = 1_024) {}.readBytes() }
        assertEquals(TransportError.ConnectionFailed, failure.error)
    }

    private fun read(bytes: ByteArray): ByteArray = WebSocketInputGuard(ByteArrayInputStream(bytes), 1_024) {}.readBytes()

    /** The bytes in one read, and one byte per read: frame headers and characters split anywhere. */
    private fun streams(bytes: ByteArray): List<InputStream> = listOf(ByteArrayInputStream(bytes), Trickle(bytes))

    /** A server frame: [first] holds FIN, the reserved bits and the opcode; no mask; the shortest length. */
    private fun frame(first: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(first)
        when {
            payload.size <= 125 -> out.write(payload.size)
            payload.size <= 0xFFFF -> {
                out.write(126)
                out.write(payload.size shr 8)
                out.write(payload.size and 0xFF)
            }
            else -> {
                out.write(127)
                for (shift in 56 downTo 0 step 8) out.write((payload.size.toLong() shr shift).toInt() and 0xFF)
            }
        }
        out.write(payload)
        return out.toByteArray()
    }

    /** Returns one byte per read. */
    private class Trickle(bytes: ByteArray) : InputStream() {
        private val source = ByteArrayInputStream(bytes)

        override fun read(): Int = source.read()

        override fun read(b: ByteArray, off: Int, len: Int): Int = if (len == 0) 0 else source.read(b, off, 1)
    }
}
