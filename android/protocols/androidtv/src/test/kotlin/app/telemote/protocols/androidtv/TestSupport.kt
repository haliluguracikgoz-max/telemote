package app.telemote.protocols.androidtv

import app.telemote.core.Bytes
import app.telemote.core.CodeFormat
import app.telemote.core.PairingInteraction
import app.telemote.core.PairingPrompt
import app.telemote.core.TVError
import app.telemote.transport.testing.Fixtures
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Fixture files of this brand, under `shared/protocol-fixtures/androidtv/`. */
internal object AndroidTvFixtures {
    const val DIRECTORY: String = "shared/protocol-fixtures/androidtv/"

    inline fun <reified T> decode(file: String): T = Fixtures.decode(DIRECTORY + file)

    fun pairingMessages(): List<MessageFixture> = decode<MessageFile>("pairing/messages.json").messages

    fun controlFile(): ControlFile = decode("control/messages.json")

    fun controlMessage(id: String): MessageFixture =
        controlFile().messages.firstOrNull { it.id == id } ?: error("no control message $id")

    fun pairingMessage(id: String): MessageFixture =
        pairingMessages().firstOrNull { it.id == id } ?: error("no pairing message $id")

    fun secretVectors(): SecretVectorFile = decode("pairing-secret-vectors.json")

    fun vector(id: String): SecretVector = secretVectors().vectors.firstOrNull { it.id == id } ?: error("no vector $id")
}

@Serializable
internal data class MessageFile(val messages: List<MessageFixture>)

@Serializable
internal data class ControlFile(
    val messages: List<MessageFixture>,
    @SerialName("typical_sequence") val typicalSequence: List<String>,
)

@Serializable
internal data class MessageFixture(
    val id: String,
    val direction: String,
    @SerialName("payload_hex") val payloadHex: String,
    @SerialName("frame_hex") val frameHex: String,
    val roundtrip: Boolean,
) {
    val payload: ByteArray get() = hexBytes(payloadHex)

    val frame: ByteArray get() = hexBytes(frameHex)

    val isFromTv: Boolean get() = direction == "tv_to_client"
}

@Serializable
internal data class SecretVectorFile(
    val vectors: List<SecretVector>,
    @SerialName("invalid_codes") val invalidCodes: List<InvalidCode>,
)

@Serializable
internal data class SecretVector(
    val id: String,
    val code: String,
    @SerialName("client_certificate_der_base64") val clientCertificateBase64: String,
    @SerialName("server_certificate_der_base64") val serverCertificateBase64: String,
    @SerialName("secret_hex") val secretHex: String,
    @SerialName("secret_frame_hex") val secretFrameHex: String,
    @SerialName("secret_ack_frame_hex") val secretAckFrameHex: String,
) {
    val clientCertificate: Bytes get() = Bytes.fromBase64(clientCertificateBase64) ?: error("bad base64 in $id")

    val serverCertificate: Bytes get() = Bytes.fromBase64(serverCertificateBase64) ?: error("bad base64 in $id")
}

@Serializable
internal data class InvalidCode(val code: String, val error: String)

/** Bytes from hex text (whitespace ignored). */
internal fun hexBytes(hex: String): ByteArray = Fixtures.hexBytes(hex).toByteArray()

/** Lower-case hex, as in the fixtures. */
internal fun ByteArray.toHex(): String = Bytes.wrap(this).hex()

/** Fails unless [block] throws a [WireException] with [expected]. */
internal fun assertWireError(expected: WireError, block: () -> Unit) {
    val error = assertFailsWith<WireException> { block() }
    assertEquals(expected, error.error)
}

/**
 * One to three random edits of [seed]: a bit flip, a new byte, a cut, an insertion, a copy or a
 * removal. The fuzz tests use a seeded [Random], so runs repeat exactly.
 */
internal fun mutate(seed: ByteArray, random: Random): ByteArray {
    val bytes = seed.toMutableList()
    repeat(random.nextInt(1, 4)) {
        val position = if (bytes.isEmpty()) 0 else random.nextInt(bytes.size)
        val kind = random.nextInt(6)
        when {
            kind == 0 && bytes.isNotEmpty() ->
                bytes[position] = (bytes[position].toInt() xor (1 shl random.nextInt(8))).toByte()
            kind == 1 && bytes.isNotEmpty() -> bytes[position] = random.nextInt(256).toByte()
            kind == 2 -> bytes.subList(position, bytes.size).clear()
            kind == 3 -> bytes.add(position, random.nextInt(256).toByte())
            kind == 4 && bytes.isNotEmpty() -> {
                val end = random.nextInt(position, bytes.size + 1)
                bytes.addAll(position, bytes.subList(position, end).toList())
            }
            else -> {
                val end = random.nextInt(position, bytes.size + 1)
                bytes.subList(position, end).clear()
            }
        }
    }
    return bytes.toByteArray()
}

/** A pairing screen that types the given codes in order and records what the adapter asked. */
internal class ScriptedPairing(codes: List<String>) : PairingInteraction {
    private val lock = Any()
    private val remaining = ArrayDeque(codes)
    private val promptLog = ArrayList<PairingPrompt>()
    private val attemptLog = ArrayList<Int>()
    private var finishes = 0

    val prompts: List<PairingPrompt> get() = synchronized(lock) { promptLog.toList() }

    val attempts: List<Int> get() = synchronized(lock) { attemptLog.toList() }

    val finishCount: Int get() = synchronized(lock) { finishes }

    override suspend fun show(prompt: PairingPrompt) {
        synchronized(lock) { promptLog.add(prompt) }
    }

    override suspend fun requestCode(format: CodeFormat, attempt: Int): String {
        val code = synchronized(lock) {
            attemptLog.add(attempt)
            remaining.removeFirstOrNull()
        }
        return code ?: throw TVError.Cancelled
    }

    override suspend fun finish() {
        synchronized(lock) { finishes += 1 }
    }
}
