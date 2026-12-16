package app.telemote.protocols.androidtv

import app.telemote.core.Bytes
import app.telemote.core.ConnectionState
import app.telemote.core.TVError
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Timeout

/**
 * Worst cases for the decoders and for the code that acts on what they decode: the largest frame
 * one byte at a time, nesting at the depth limit, a field repeated thousands of times, and mutated
 * messages and certificates fed to the control session, the pairing handshake and the pairing
 * secret. Nothing may fail with anything unexpected, hang or take more than linear time.
 */
@Timeout(value = 1, unit = TimeUnit.MINUTES)
class FuzzLimitTest {
    @Test
    fun aFrameAtTheLimitArrivesByteByByte() {
        val payload = ByteArray(Framing.MAXIMUM_MESSAGE_SIZE) { it.toByte() }
        val decoder = FrameDecoder()
        val found = ArrayList<ByteArray>()
        for (byte in Framing.frame(payload).toByteArray()) {
            found += decoder.append(byteArrayOf(byte))
        }
        assertEquals(listOf(payload.toHex()), found.map { it.toHex() })
        assertEquals(0, decoder.bufferedByteCount)
    }

    @Test
    fun aChunkOfEmptyFramesYieldsEveryFrame() {
        val payloads = FrameDecoder().append(ByteArray(Framing.MAXIMUM_MESSAGE_SIZE))
        assertEquals(Framing.MAXIMUM_MESSAGE_SIZE, payloads.size)
        assertTrue(payloads.all { it.isEmpty() })
    }

    /**
     * `RemoteError` carries a `RemoteMessage`, so the two can nest without end. The reader stops at
     * [ProtobufReader.MAXIMUM_DEPTH]; the outer message is depth 1.
     */
    @Test
    fun nestingStopsAtTheDepthLimit() {
        val deepest = RemoteMessage.decode(nested(ProtobufReader.MAXIMUM_DEPTH))
        assertNotNull(deepest.error)
        assertWireError(WireError.MaxDepth) { RemoteMessage.decode(nested(ProtobufReader.MAXIMUM_DEPTH + 1)) }
    }

    /**
     * A singular message field that occurs again merges into the first one (protobuf). A repeated
     * field inside must grow in place: copying it at every occurrence takes quadratic time, which at
     * this size runs far past the time limit.
     */
    @Test
    fun repeatedOccurrencesMergeInLinearTime() {
        // remote_ime_batch_edit { edit_info {} }
        val edit = field(21, field(3, ByteArray(0)))
        val edits = RemoteMessage.decode(repeated(edit, 200_000))
        assertEquals(200_000, edits.imeBatchEdit?.editInfo?.size)

        // remote_error { message { remote_ime_batch_edit } }
        val error = field(3, field(2, edit))
        val errors = RemoteMessage.decode(repeated(error, 50_000))
        assertEquals(50_000, errors.error?.message?.imeBatchEdit?.editInfo?.size)
    }

    @Test
    fun repeatedPairingOptionsMergeInLinearTime() {
        // protocol_version 2, STATUS_OK
        val header = byteArrayOf(0x08, 0x02, 0x10, 0xC8.toByte(), 0x01)
        val options = PoloOptions(
            inputEncodings = mutableListOf(PoloOuterMessage.hexadecimalCode()),
            preferredRole = PoloRoleType.Input,
        )
        val occurrence = field(20, options.serialized())
        val message = PoloOuterMessage.decode(header + repeated(occurrence, 50_000))
        assertEquals(50_000, message.options?.inputEncodings?.size)
    }

    @Test
    fun mutatedControlMessagesNeverFailTheSession() {
        val random = Random(0x5E55_10E5)
        var decoded = 0
        for (seed in AndroidTvFixtures.controlFile().messages.map { it.payload }) {
            val session = RemoteSession(RemoteSession.ClientInfo.TELEMOTE)
            repeat(200) {
                val message = try {
                    RemoteMessage.decode(mutate(seed, random))
                } catch (_: WireException) {
                    return@repeat
                }
                decoded += 1
                for (reply in session.receive(message)) {
                    assertEquals(reply, RemoteMessage.decode(reply.serialized()))
                }
                session.controllerState(ConnectionState.Connected)
            }
        }
        assertTrue(decoded > 0)
    }

    @Test
    fun mutatedPairingMessagesNeverFailTheHandshake() {
        val random = Random(0x9A1E_5EED)
        val steps = handshakesAtEveryStep()
        var decoded = 0
        for (seed in AndroidTvFixtures.pairingMessages().map { it.payload }) {
            repeat(200) {
                val message = try {
                    PoloOuterMessage.decode(mutate(seed, random))
                } catch (_: WireException) {
                    return@repeat
                }
                decoded += 1
                try {
                    PairingHandshake.check(message.status)
                } catch (_: TVError) {
                    // A refusal is an answer.
                }
                for (step in steps) {
                    try {
                        step.copy().receive(message)
                    } catch (_: TVError) {
                        // A refusal is an answer.
                    }
                }
            }
        }
        assertTrue(decoded > 0)
        assertEquals(5, steps.size)
    }

    /**
     * The TV's certificate is parsed for its RSA key (§6.3). A certificate that does not parse is a
     * protocol violation, never anything else.
     */
    @Test
    fun mutatedServerCertificatesNeverFailThePairingSecretOtherwise() {
        val vector = AndroidTvFixtures.vector("telemote_client__shield_style_tv")
        val client = vector.clientCertificate
        val server = vector.serverCertificate.toByteArray()
        val random = Random(0xCE27_F00D)
        var rejected = 0
        repeat(500) {
            val mutated = Bytes.wrap(mutate(server, random))
            try {
                PairingSecret.alpha(client, mutated, Bytes.of(1, 2))
            } catch (error: TVError) {
                assertEquals(TVError.ProtocolViolation("Unsupported certificate"), error)
                rejected += 1
            }
        }
        assertTrue(rejected > 0)
    }

    /**
     * One handshake at every step that waits for the TV: after the request, after the options,
     * after the configuration, while the code is typed, and after the secret.
     */
    private fun handshakesAtEveryStep(): List<PairingHandshake> {
        val handshake = PairingHandshake()
        val steps = mutableListOf(handshake.copy())
        for (id in listOf("tv2c_pairing_request_ack", "tv2c_options", "tv2c_configuration_ack")) {
            handshake.receive(PoloOuterMessage.decode(AndroidTvFixtures.pairingMessage(id).payload))
            steps += handshake.copy()
        }
        handshake.secret(Bytes.wrap(ByteArray(32) { 0xAB.toByte() }))
        steps += handshake.copy()
        return steps
    }

    /** One length-delimited field: tag, length, bytes. */
    private fun field(number: Int, value: ByteArray): ByteArray {
        val writer = ProtobufWriter()
        writer.writeVarint(((number shl 3) or 2).toLong())
        writer.writeVarint(value.size.toLong())
        return writer.toByteArray() + value
    }

    private fun repeated(bytes: ByteArray, count: Int): ByteArray {
        val result = ByteArray(bytes.size * count)
        for (index in 0 until count) bytes.copyInto(result, index * bytes.size)
        return result
    }

    /**
     * A `RemoteMessage` whose deepest message is at [depth]: `remote_error` (field 3) and
     * `RemoteError.message` (field 2) in turn.
     */
    private fun nested(depth: Int): ByteArray {
        var bytes = ByteArray(0)
        for (level in depth - 1 downTo 1) {
            bytes = field(if (level % 2 == 0) 2 else 3, bytes)
        }
        return bytes
    }
}
