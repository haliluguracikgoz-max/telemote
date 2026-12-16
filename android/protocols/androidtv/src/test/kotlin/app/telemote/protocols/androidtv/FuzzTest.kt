package app.telemote.protocols.androidtv

import app.telemote.core.TVError
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `fuzz/malformed.json` plus seeded random inputs: decoding must fail with a [WireException], never
 * anything else, and whatever decodes must re-encode to a message that decodes to the same value.
 */
class FuzzTest {
    @Serializable
    private data class FuzzFile(
        @SerialName("max_frame_size") val maxFrameSize: Int,
        @SerialName("max_message_depth") val maxMessageDepth: Int,
        val cases: List<FuzzCase>,
    )

    @Serializable
    private data class FuzzCase(
        val id: String,
        val layer: String,
        @SerialName("message_type") val messageType: String? = null,
        @SerialName("bytes_hex") val bytesHex: String,
        val expect: String,
        @SerialName("error_code") val errorCode: String? = null,
        @SerialName("expected_payloads_hex") val expectedPayloadsHex: List<String>? = null,
    ) {
        val isPairing: Boolean get() = messageType == "polo.wire.protobuf.OuterMessage"
    }

    private fun fuzzFile(): FuzzFile = AndroidTvFixtures.decode("fuzz/malformed.json")

    @Test
    fun limitsMatchTheFixture() {
        val file = fuzzFile()
        assertEquals(Framing.MAXIMUM_MESSAGE_SIZE, file.maxFrameSize)
        assertEquals(ProtobufReader.MAXIMUM_DEPTH, file.maxMessageDepth)
        assertTrue(file.cases.size >= 30)
    }

    @Test
    fun frameCasesBehaveAsSpecified() {
        for (fuzz in fuzzFile().cases.filter { it.layer == "frame" }) {
            val bytes = hexBytes(fuzz.bytesHex)
            val decoder = FrameDecoder()
            when (fuzz.expect) {
                "need_more_data" -> assertTrue(decoder.append(bytes).isEmpty(), fuzz.id)
                "frame_error" -> assertFailsWith<WireException>(fuzz.id) { decoder.append(bytes) }
                "ok" -> assertEquals(fuzz.expectedPayloadsHex, decoder.append(bytes).map { it.toHex() }, fuzz.id)
                else -> fail("Unknown expectation ${fuzz.expect} in ${fuzz.id}")
            }
        }
    }

    @Test
    fun payloadCasesFailWithTheExpectedErrorCode() {
        for (fuzz in fuzzFile().cases.filter { it.layer == "payload" }) {
            val bytes = hexBytes(fuzz.bytesHex)
            val result = runCatching {
                if (fuzz.isPairing) PoloOuterMessage.decode(bytes) else RemoteMessage.decode(bytes)
            }
            val error = result.exceptionOrNull()
            when {
                fuzz.expect == "decode_error" && error is WireException -> assertEquals(fuzz.errorCode, error.error.code, fuzz.id)
                (fuzz.expect == "ok" || fuzz.expect == "semantic_error") && error == null -> Unit
                else -> fail("${fuzz.id}: expected ${fuzz.expect}, got $result")
            }
        }
    }

    @Test
    fun acceptedCasesDecodeTheExpectedValues() {
        fun remote(hex: String): RemoteMessage = RemoteMessage.decode(hexBytes(hex))
        assertEquals(RemotePingRequest(val1 = 25, val2 = 1_239_962), remote("98060142060819109ad74b").pingRequest)
        assertEquals(RemotePingRequest(val1 = 25, val2 = 1_239_962), remote("420808191801109ad74b").pingRequest)
        assertEquals(RemotePingRequest(val1 = -1), remote("420b08ffffffffffffffffff01").pingRequest)
        assertEquals(RemoteKeyInject(keyCode = 20, direction = 3), remote("520208135202100352020814").keyInject)
        assertEquals(RemoteKeyInject(keyCode = 1_000, direction = 3), remote("520508e8071003").keyInject)
        assertEquals(RemoteMessage(), remote(""))
        assertEquals(RemotePingRequest(val1 = -1), remote("420b08ffffffffffffffffff7f").pingRequest)
        assertEquals(3, remote("aa01021a00".repeat(3)).imeBatchEdit?.editInfo?.size)
    }

    @Test
    fun thePairingHandshakeRefusesSemanticErrors() {
        for (hex in listOf("080210c801", "080110c80152150a0961747672656d6f7465120854656c656d6f7465")) {
            val message = PoloOuterMessage.decode(hexBytes(hex))
            assertFailsWith<TVError> { PairingHandshake().receive(message) }
        }
    }

    @Test
    fun randomMutationsOfFixturePayloadsNeverFail() {
        val random = Random(0x7E1E_0A7E)
        val seeds = AndroidTvFixtures.controlFile().messages.map { it.payload } +
            AndroidTvFixtures.pairingMessages().map { it.payload }
        var decoded = 0
        for (seed in seeds) {
            repeat(200) { decoded += checkDecoding(mutate(seed, random)) }
        }
        assertTrue(decoded > 0)
    }

    @Test
    fun randomBytesNeverFail() {
        val random = Random(0xA11D_7E57)
        repeat(5_000) { checkDecoding(random.nextBytes(random.nextInt(0, 65))) }
    }

    @Test
    fun randomChunkingFindsTheSameFrames() {
        val payloads = AndroidTvFixtures.controlFile().messages.map { it.payload }
        val stream = Framing.frames(payloads).toByteArray()
        val random = Random(0xC0FFEE)
        repeat(50) {
            val decoder = FrameDecoder()
            val found = ArrayList<ByteArray>()
            var offset = 0
            while (offset < stream.size) {
                val end = minOf(stream.size, offset + random.nextInt(1, 98))
                found += decoder.append(stream.copyOfRange(offset, end))
                offset = end
            }
            assertEquals(payloads.map { it.toHex() }, found.map { it.toHex() })
        }
    }

    @Test
    fun randomFrameStreamsEndInFramesOrAFramingError() {
        val random = Random(0xF4A3E5)
        repeat(2_000) {
            val decoder = FrameDecoder()
            var chunks = 0
            while (chunks < 8) {
                chunks += 1
                val payloads = try {
                    decoder.append(random.nextBytes(random.nextInt(0, 17)))
                } catch (_: WireException) {
                    break
                }
                for (payload in payloads) assertTrue(payload.size <= Framing.MAXIMUM_MESSAGE_SIZE)
            }
        }
    }

    /**
     * Decodes [bytes] as both message types. Returns how many decoded. Anything but a
     * [WireException] fails the test.
     */
    private fun checkDecoding(bytes: ByteArray): Int {
        var decoded = 0
        try {
            val message = RemoteMessage.decode(bytes)
            assertEquals(message, RemoteMessage.decode(message.serialized()))
            decoded += 1
        } catch (_: WireException) {
            // Expected for most samples.
        }
        try {
            val message = PoloOuterMessage.decode(bytes)
            assertEquals(message, PoloOuterMessage.decode(message.serialized()))
            decoded += 1
        } catch (_: WireException) {
            // Expected for most samples.
        }
        return decoded
    }
}
