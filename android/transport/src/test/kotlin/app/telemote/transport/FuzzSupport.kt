// Ported from ios/Packages/Transport/Tests/TransportTests/FuzzSupport.swift and the vector helpers
// of TestSupport.swift.
package app.telemote.transport

import app.telemote.core.Bytes
import app.telemote.transport.testing.FixtureJson
import app.telemote.transport.testing.Fixtures
import java.time.Instant
import kotlin.random.Random
import kotlin.random.nextInt
import kotlin.test.assertNotNull

/** SplitMix64: a small seedable generator, so a fuzz failure repeats exactly. */
class SplitMix64(seed: Long) : Random() {
    private var state = seed

    override fun nextLong(): Long {
        state += GOLDEN_GAMMA
        var value = state
        value = (value xor (value ushr 30)) * MIX_1
        value = (value xor (value ushr 27)) * MIX_2
        return value xor (value ushr 31)
    }

    override fun nextBits(bitCount: Int): Int = if (bitCount == 0) 0 else (nextLong() ushr (64 - bitCount)).toInt()

    private companion object {
        val GOLDEN_GAMMA = 0x9E37_79B9_7F4A_7C15uL.toLong()
        val MIX_1 = 0xBF58_476D_1CE4_E5B9uL.toLong()
        val MIX_2 = 0x94D0_49BB_1331_11EBuL.toLong()
    }
}

/**
 * Seeded input for fuzz tests: random numbers, bytes and text, and random edits of valid input. Each
 * test fixes its seed, so a failing case repeats exactly.
 */
class Fuzzer(seed: Long) {
    private val random = SplitMix64(seed)

    fun int(range: IntRange): Int = random.nextInt(range)

    fun byte(): Byte = random.nextLong().toByte()

    /** 32 random bits, as IPv4 addresses and netmasks are held. */
    fun int32(): Int = random.nextInt()

    fun uLong(): ULong = random.nextLong().toULong()

    /** One of [elements], which must not be empty. */
    fun <T> pick(elements: List<T>): T = elements[int(elements.indices)]

    fun bytes(count: Int): ByteArray = ByteArray(count) { byte() }

    /** Up to [maxCount] characters from [alphabet]. */
    fun string(alphabet: List<Char>, maxCount: Int): String = buildString {
        repeat(int(0..maxCount)) { append(pick(alphabet)) }
    }

    /** [text] with up to three characters from [alphabet] inserted, replaced or removed. */
    fun edit(text: String, alphabet: List<Char>): String {
        val characters = text.toMutableList()
        repeat(int(0..3)) {
            val position = int(0..characters.size)
            val character = pick(alphabet)
            when (int(0..2)) {
                0 -> characters.add(position, character)
                1 -> if (position < characters.size) characters[position] = character
                else -> if (position < characters.size) characters.removeAt(position)
            }
        }
        return characters.joinToString("")
    }

    /**
     * [input] with one to four random edits: a changed or flipped byte, inserted random bytes, a
     * dropped range or a cut end, a repeated range, or a range spliced in from [donor].
     */
    fun mutate(input: Bytes, donor: Bytes = Bytes.wrap(ByteArray(0))): Bytes {
        val bytes = input.toByteArray().toMutableList()
        val donorBytes = donor.toByteArray()
        repeat(int(1..4)) { randomEdit(bytes, donorBytes) }
        return Bytes.wrap(bytes.toByteArray())
    }

    private fun randomEdit(bytes: MutableList<Byte>, donor: ByteArray) {
        val position = int(0..bytes.size)
        when (int(0..4)) {
            0 -> {
                if (position >= bytes.size) return
                val flip = int(0..1) == 0
                val bit = 1 shl int(0..7)
                bytes[position] = if (flip) (bytes[position].toInt() xor bit).toByte() else byte()
            }
            1 -> bytes.addAll(position, bytes(int(1..8)).toList())
            2 -> {
                val cutEnd = int(0..1) == 0
                val length = int(1..16)
                val end = if (cutEnd) bytes.size else minOf(bytes.size, position + length)
                bytes.subList(position, end).clear()
            }
            3 -> {
                val length = int(1..32)
                val repeated = bytes.subList(position, minOf(bytes.size, position + length)).toList()
                bytes.addAll(int(0..bytes.size), repeated)
            }
            else -> {
                if (donor.isEmpty()) return
                val start = int(0..donor.size - 1)
                val length = int(1..64)
                bytes.addAll(position, donor.copyOfRange(start, minOf(donor.size, start + length)).toList())
            }
        }
    }
}

/** The base64 string field [key], decoded. */
fun FixtureJson.base64(key: String): Bytes =
    assertNotNull(this[key]?.stringValue?.let { Bytes.fromBase64(it) }, "missing base64 field $key")

/** The hex string field [key], decoded. */
fun FixtureJson.hex(key: String): Bytes = Fixtures.hexBytes(assertNotNull(this[key]?.stringValue, "missing hex field $key"))

/**
 * `shared/protocol-fixtures/androidtv/client-certificate-vector.json`: Telemote's client certificate
 * profile, built from fixed inputs with a TEST-ONLY key.
 */
class ClientCertificateVector private constructor(json: FixtureJson) {
    val commonName: String = assertNotNull(json["common_name"]?.stringValue)
    val serialNumber: Bytes = json.hex("serial_number_hex")
    val privateKeyPkcs1: Bytes = json.base64("private_key_pkcs1_der_base64")
    val publicKeyPkcs1: Bytes = json.base64("public_key_pkcs1_der_base64")
    val subjectPublicKeyInfo: Bytes = json.base64("subject_public_key_info_der_base64")
    val tbsCertificate: Bytes = json.base64("tbs_certificate_der_base64")
    val signature: Bytes = json.base64("signature_base64")
    val certificate: Bytes = json.base64("certificate_der_base64")
    val certificateSha256: Bytes = json.hex("certificate_sha256_hex")
    val subjectPublicKeyInfoSha256: Bytes = json.hex("spki_sha256_hex")

    /** The template the vector was made from. */
    fun template(): SelfSignedCertificateTemplate = SelfSignedCertificateTemplate(
        commonName = commonName,
        serialNumber = serialNumber,
        notBefore = NOT_BEFORE,
        notAfter = NOT_AFTER,
        publicKey = RsaPublicKey.fromPkcs1Der(publicKeyPkcs1),
    )

    companion object {
        const val PATH = "shared/protocol-fixtures/androidtv/client-certificate-vector.json"

        /** 2026-01-01T00:00:00Z. */
        val NOT_BEFORE: Instant = Instant.ofEpochSecond(1_767_225_600)

        /** 2046-01-01T00:00:00Z. */
        val NOT_AFTER: Instant = Instant.ofEpochSecond(2_398_377_600)

        fun load(): ClientCertificateVector = ClientCertificateVector(Fixtures.json(PATH))
    }
}

/** `shared/protocol-fixtures/androidtv/pairing-secret-vectors.json`, field `vectors`. */
fun pairingVectors(): List<FixtureJson> =
    assertNotNull(Fixtures.json("shared/protocol-fixtures/androidtv/pairing-secret-vectors.json")["vectors"]?.arrayValue)

/** The elements inside the one constructed element that [der] holds. */
fun children(der: Bytes): List<DerReader.Element> {
    val outer = DerReader(der)
    val inner = outer.readConstructed()
    outer.finish()
    val elements = mutableListOf<DerReader.Element>()
    while (!inner.isAtEnd) elements += inner.next()
    return elements
}
