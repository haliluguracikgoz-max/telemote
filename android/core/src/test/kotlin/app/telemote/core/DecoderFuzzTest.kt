package app.telemote.core

import app.telemote.core.testing.mutate
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import org.junit.jupiter.api.Test

/**
 * Ported from RemoteCoreTests/DecoderFuzzTests.swift: random and mutated input for every decoder of
 * stored data. None may crash, hang or accept nesting beyond its limit. Seeds are fixed, so a failure
 * always reproduces.
 */
class DecoderFuzzTest {
    @Test
    fun randomBytesNeverCrashTheDecoders() {
        val random = Random(0x7E1E_0001)
        val elapsed = measureTime {
            repeat(1_000) {
                val data = random.nextBytes(random.nextInt(0, 513))
                DeviceListCoding.decode(data)
                CredentialCoding.decode(data)
                JsonShape.fits(data, maximumBytes = 1_024, maximumDepth = 8)
            }
        }
        assertTrue(elapsed < 30.seconds)
    }

    @Test
    fun mutatedListsNeverCrashTheDecoder() {
        val valid = DeviceListCoding.encode(SAMPLE_LIST)
        assertEquals(SAMPLE_LIST, DeviceListCoding.decode(valid))
        val random = Random(0x7E1E_0002)
        var decoded = 0
        val elapsed = measureTime {
            repeat(2_000) {
                if (DeviceListCoding.decode(mutate(valid, random)) != null) decoded += 1
            }
        }
        assertTrue(decoded > 0)
        assertTrue(elapsed < 30.seconds)
    }

    @Test
    fun mutatedCredentialsNeverCrashTheDecoder() {
        val valid = CredentialCoding.encode(SAMPLE_CREDENTIALS)
        assertEquals(SAMPLE_CREDENTIALS, CredentialCoding.decode(valid))
        val random = Random(0x7E1E_0003)
        val elapsed = measureTime {
            repeat(2_000) { CredentialCoding.decode(mutate(valid, random)) }
        }
        assertTrue(elapsed < 30.seconds)
    }

    @Test
    fun deepNestingIsRefusedQuickly() {
        val arrays = ByteArray(100_000) { '['.code.toByte() } + ByteArray(100_000) { ']'.code.toByte() }
        val objects = "{\"a\":".repeat(50_000).toByteArray(Charsets.UTF_8)
        val elapsed = measureTime {
            assertNull(DeviceListCoding.decode(arrays))
            assertNull(DeviceListCoding.decode(objects))
            assertNull(CredentialCoding.decode(ByteArray(1_000) { '{'.code.toByte() }))
        }
        assertTrue(elapsed < 1.seconds)
    }

    /** Valid records just over their limit are refused, and the same records just under it decode. */
    @Test
    fun oversizedRecordsAreRefusedBeforeDecoding() {
        val tooLarge = FULL_DEVICE.copy(room = "r".repeat(DeviceListCoding.MAXIMUM_BYTES))
        assertNull(DeviceListCoding.decode(DeviceListCoding.encode(SavedDevices(listOf(tooLarge)))))
        val fitting = FULL_DEVICE.copy(room = "r".repeat(DeviceListCoding.MAXIMUM_BYTES - 4_096))
        val decoded = DeviceListCoding.decode(DeviceListCoding.encode(SavedDevices(listOf(fitting))))
        assertEquals(listOf(fitting), decoded?.devices)

        val blob = "b".repeat(CredentialCoding.MAXIMUM_BYTES)
        assertNull(CredentialCoding.decode("{\"extras\":{\"blob\":\"$blob\"}}".toByteArray(Charsets.UTF_8)))
        val fittingCredentials = DeviceCredentials(extras = mapOf("blob" to blob.drop(64)))
        assertEquals(fittingCredentials, CredentialCoding.decode(CredentialCoding.encode(fittingCredentials)))
    }

    @Test
    fun truncatedRecordsNeverDecode() {
        val list = DeviceListCoding.encode(SAMPLE_LIST)
        for (length in 0 until list.size) {
            assertNull(DeviceListCoding.decode(list.copyOf(length)), "length $length")
        }
        val credentials = CredentialCoding.encode(SAMPLE_CREDENTIALS)
        for (length in 0 until credentials.size) {
            assertNull(CredentialCoding.decode(credentials.copyOf(length)), "length $length")
        }
    }

    @Test
    fun theShapeCheckCountsOnlyStructure() {
        fun fits(text: String, bytes: Int = 100, depth: Int = 1) =
            JsonShape.fits(text.toByteArray(Charsets.UTF_8), maximumBytes = bytes, maximumDepth = depth)
        assertTrue(fits("{\"a\":\"[[[[{{{{\"}"))
        assertTrue(fits("[\"\\\"]\"]"))
        assertTrue(fits("\"\\\\\"", depth = 0))
        assertFalse(fits("[[]]"))
        assertFalse(fits("[", depth = 4))
        assertFalse(fits("]", depth = 4))
        assertFalse(fits("[]]", depth = 4))
        assertFalse(fits("\"open", depth = 4))
        assertFalse(fits("[]", bytes = 1, depth = 4))
    }

    private companion object {
        val SAMPLE_LIST = SavedDevices(
            devices = listOf(
                FULL_DEVICE,
                sampleDevice(name = "Living Room", host = "192.168.1.20", mac = MacAddress.parse("AA:BB:CC:DD:EE:01")),
                TVDevice(
                    tvProtocol = TVProtocol.RokuEcp,
                    name = "Roku",
                    host = "fe80::1",
                    hardwareIds = setOf("serial:r1"),
                ),
            ),
            lastUsedId = FULL_DEVICE.id,
            pendingRemovals = listOf(DeviceId("removed")),
        )

        val SAMPLE_CREDENTIALS = DeviceCredentials(
            token = "token-value",
            clientKey = "client-key",
            pinnedCertificateSha256 = Bytes.of(ByteArray(32) { 1 }),
            extras = mapOf("pairingID" to "7", "name" to "Telemote"),
        )
    }
}
