// Ported from ios/Packages/Transport/Tests/TransportTests/HashingTests.swift. The JVM always has
// SHA-256, so there is no portable implementation to compare with (iOS keeps one for Linux).
package app.telemote.transport

import app.telemote.core.Bytes
import app.telemote.core.encodeUtf8
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

class HashingTest {
    @Test
    fun nistVectors() {
        val vectors = mapOf(
            "" to "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            "abc" to "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq" to
                "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
        )
        for ((text, hex) in vectors) {
            assertEquals(hex, Hashing.sha256(text.encodeUtf8()).hex(), text)
        }
    }

    @Test
    fun paddingBoundaries() {
        val vectors = mapOf(
            55 to "9f4390f8d30c2dd92ec9f095b65e2b9ae9b0a925a5258e241c9f1e910f734318",
            56 to "b35439a4ac6f0948b6d6f9e3c6af0f5f590ce20f1bde7090ef7970686ec6738a",
            63 to "7d3e74a05d7db15bce4ad9ec0658ea98e3f06eeecf16b4c6fff2da457ddc2f34",
            64 to "ffe054fe7ae0cb6dc65c3af9b61d5209f439851db43d0ba5997337df154668eb",
            1_000_000 to "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0",
        )
        for ((count, hex) in vectors) {
            assertEquals(hex, Hashing.sha256(ByteArray(count) { 'a'.code.toByte() }).hex(), "$count bytes")
        }
    }

    @Test
    fun multiBlockInput() {
        val data = ByteArray(768) { it.toByte() }
        assertEquals("f3a25aa93aa2fbba28d79260535bbd6a5eb0fc1c24a8b0f04e12b484c1dfe363", Hashing.sha256(data).hex())
        assertEquals(Hashing.sha256(data), Hashing.sha256(Bytes.wrap(data)))
    }

    @Test
    fun peerCertificatesCarryTheirFingerprint() {
        val der = "certificate".encodeUtf8()
        val certificate = PeerCertificate(der)
        assertEquals(der, certificate.der)
        assertEquals(Hashing.sha256(der), certificate.sha256)
        assertEquals(32, certificate.sha256.size)
    }
}
