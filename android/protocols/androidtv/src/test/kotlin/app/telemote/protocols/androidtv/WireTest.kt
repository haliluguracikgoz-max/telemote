package app.telemote.protocols.androidtv

import app.telemote.core.Bytes
import app.telemote.core.TVError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

class WireTest {
    @Test
    fun varintsMatchTheProtobufEncoding() {
        val cases = listOf(
            0L to "00",
            1L to "01",
            127L to "7f",
            128L to "8001",
            300L to "ac02",
            65_536L to "808004",
            // UInt64.max
            -1L to "ffffffffffffffffff01",
        )
        for ((value, hex) in cases) {
            val writer = ProtobufWriter()
            writer.writeTag(1, WireType.Varint)
            writer.writeVarint(value)
            assertEquals("08$hex", writer.toByteArray().toHex())
            val reader = ProtobufReader(writer.toByteArray())
            val field = assertNotNull(reader.nextField())
            assertEquals(1, field.number)
            assertEquals(value, field.varint())
            assertNull(reader.nextField())
        }
    }

    @Test
    fun negativeInt32TakesTenBytesAndReadsBack() {
        val writer = ProtobufWriter()
        writer.writeInt32(1, -1)
        assertEquals("08ffffffffffffffffff01", writer.toByteArray().toHex())
        val field = assertNotNull(ProtobufReader(writer.toByteArray()).nextField())
        assertEquals(-1, field.int32())
    }

    @Test
    fun proto3DefaultsAreNotWritten() {
        val writer = ProtobufWriter()
        writer.writeInt32IfSet(1, 0)
        writer.writeUInt32IfSet(2, 0u)
        writer.writeBoolIfSet(3, false)
        writer.writeStringIfSet(4, "")
        writer.writeBytesIfSet(5, Bytes.EMPTY)
        assertTrue(writer.isEmpty())
    }

    @Test
    fun emptyEmbeddedMessagesAreWritten() {
        val message = RemoteMessage(adjustVolumeLevel = RemoteEmptyMessage())
        assertEquals("9a0300", message.serialized().toHex())
    }

    @Test
    fun fixedWidthFieldsAreSkippedAsUnknown() {
        // Field 99 as fixed64 and field 98 as fixed32, then a ping request.
        val message = RemoteMessage.decode(hexBytes("99060102030405060708" + "95060102030442020819"))
        assertEquals(RemotePingRequest(val1 = 25), message.pingRequest)
    }

    @Test
    fun tagsAbove32BitsAreRejected() {
        assertWireError(WireError.InvalidTag) { RemoteMessage.decode(hexBytes("80808080800100")) }
    }

    @Test
    fun stringsKeepAByteOrderMark() {
        val link = "﻿https://example.test/"
        val message = RemoteMessage(appLinkLaunchRequest = RemoteAppLinkLaunchRequest(link))
        assertEquals(link, RemoteMessage.decode(message.serialized()).appLinkLaunchRequest?.appLink)
    }

    @Test
    fun wireErrorsMapToProtocolViolations() {
        assertEquals(TVError.ProtocolViolation("truncated"), WireError.Truncated.tvError)
        assertEquals(TVError.ProtocolViolation("max_depth"), WireError.MaxDepth.tvError)
    }
}

class FramingTest {
    @Serializable
    private data class StreamFile(
        @SerialName("max_frame_size") val maxFrameSize: Int,
        val streams: List<StreamCase>,
    )

    @Serializable
    private data class StreamCase(
        val id: String,
        @SerialName("chunks_hex") val chunksHex: List<String>,
        @SerialName("expected_payloads_hex") val expectedPayloadsHex: List<String>,
    )

    @Test
    fun fixtureStreamsSplitIntoTheExpectedFrames() {
        val file = AndroidTvFixtures.decode<StreamFile>("framing/streams.json")
        assertEquals(Framing.MAXIMUM_MESSAGE_SIZE, file.maxFrameSize)
        assertEquals(4, file.streams.size)
        for (stream in file.streams) {
            val decoder = FrameDecoder()
            val payloads = stream.chunksHex.flatMap { chunk -> decoder.append(hexBytes(chunk)).map { it.toHex() } }
            assertEquals(stream.expectedPayloadsHex, payloads, stream.id)
        }
    }

    @Test
    fun framesRoundTripThroughTheDecoder() {
        val payloads = listOf(
            ByteArray(0),
            byteArrayOf(0x12, 0x00),
            ByteArray(300) { 0xAB.toByte() },
            ByteArray(65_536) { 1 },
        )
        val decoded = FrameDecoder().append(Framing.frames(payloads))
        assertEquals(payloads.map { it.toHex() }, decoded.map { it.toHex() })
    }

    @Test
    fun aFrameAtTheLimitIsAcceptedAndOneMoreByteIsNot() {
        val decoder = FrameDecoder()
        assertTrue(decoder.append(hexBytes("808004")).isEmpty())
        assertEquals(3, decoder.bufferedByteCount)
        assertWireError(WireError.FrameTooLarge) { FrameDecoder().append(hexBytes("818004")) }
    }

    @Test
    fun aLongLengthPrefixFailsAsSoonAsItIsSeen() {
        val prefix = ByteArray(5) { 0x80.toByte() }
        assertWireError(WireError.LengthPrefixTooLong) { FrameDecoder().append(prefix) }
    }
}
