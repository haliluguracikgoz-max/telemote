package app.telemote.core

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/**
 * Ported from RemoteCoreTests/DeviceIdentityTests.swift. Android hashes with the JDK's SHA-256, so
 * the vectors check [DeviceIdentity.sha256Hex] (a one-million-character vector stands in for the
 * Swift multi-block test of `PortableSHA256`). Identities stay in memory on Android, so the Swift
 * coding tests (`DeviceIdentityCoding`) have no twin.
 */
class DeviceIdentityTest {
    // SHA-256

    @ParameterizedTest
    @CsvSource(
        "'', e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
        "abc, ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
        "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq, " +
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
    )
    fun sha256MatchesTheNistVectors(text: String, hex: String) {
        assertEquals(hex, DeviceIdentity.sha256Hex(text))
    }

    @ParameterizedTest
    @CsvSource(
        "55, 9f4390f8d30c2dd92ec9f095b65e2b9ae9b0a925a5258e241c9f1e910f734318",
        "56, b35439a4ac6f0948b6d6f9e3c6af0f5f590ce20f1bde7090ef7970686ec6738a",
        "63, 7d3e74a05d7db15bce4ad9ec0658ea98e3f06eeecf16b4c6fff2da457ddc2f34",
        "64, ffe054fe7ae0cb6dc65c3af9b61d5209f439851db43d0ba5997337df154668eb",
    )
    fun sha256PadsAtEveryBlockBoundary(count: Int, hex: String) {
        assertEquals(hex, DeviceIdentity.sha256Hex("a".repeat(count)))
    }

    @Test
    fun sha256HashesManyBlocks() {
        val digest = DeviceIdentity.sha256Hex("a".repeat(1_000_000))
        assertEquals("cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0", digest)
    }

    // Keys

    @Test
    fun theKeySchemeNeverChanges() {
        // The same keys as iOS: a change here would make the platforms disagree on which TV is which.
        val identity = checkNotNull(DeviceIdentity.of(foundSamsung(), updatedEpochMillis = 0))
        val uuidKey = "d5620407c643e50fc7a0245256a706756a03ded16812f908d991e6e427304ea1"
        val macKey = "293c62f252f6dbc96796889eb9be61235dde0d8cf77273fdf45e1b4045f01b15"
        assertEquals(setOf(uuidKey, macKey), identity.keys)
        assertEquals(uuidKey, DeviceIdentity.sha256Hex("samsung|$SAMSUNG_UUID"))
    }

    @Test
    fun hostsNamesAndLetterCaseNeverChangeTheKeys() {
        val other = foundSamsung(host = "10.0.0.7").copy(
            name = "Bedroom",
            customName = "Kitchen",
            room = "Upstairs",
            hardwareIds = setOf(SAMSUNG_UUID.uppercase()),
        )
        assertEquals(DeviceIdentity.keys(foundSamsung()), DeviceIdentity.keys(other))

        val addressOnly = TVDevice(tvProtocol = TVProtocol.SamsungTizen, name = "Samsung", host = "192.168.1.20")
        assertEquals(emptySet(), DeviceIdentity.keys(addressOnly))
        assertNull(DeviceIdentity.of(addressOnly, updatedEpochMillis = 0))
    }

    @Test
    fun theDemoTVAndAnotherProtocolShareNoKey() {
        val demo = TVDevice(tvProtocol = TVProtocol.Demo, name = "Demo TV", host = "demo.invalid")
        assertNull(DeviceIdentity.of(demo, updatedEpochMillis = 0))

        val lgKeys = DeviceIdentity.keys(foundSamsung().copy(tvProtocol = TVProtocol.LgWebOs))
        assertEquals(2, lgKeys.size)
        assertTrue(lgKeys.intersect(DeviceIdentity.keys(foundSamsung())).isEmpty())
    }

    @Test
    fun overlongAndExtraHardwareIdsAreLeftOut() {
        val overlong = "serial:" + "9".repeat(130)
        val roku = TVDevice(
            tvProtocol = TVProtocol.RokuEcp,
            name = "Roku",
            host = "192.168.1.30",
            macAddress = IDENTITY_MAC,
            hardwareIds = (0 until 40).map { "serial:$it" }.toSet() + setOf(overlong, ""),
        )
        val keys = DeviceIdentity.keys(roku)
        assertEquals(DeviceIdentity.MAXIMUM_KEYS, keys.size)
        assertFalse(DeviceIdentity.sha256Hex("roku|$overlong") in keys)
        assertTrue(DeviceIdentity.sha256Hex("roku|mac:aa:bb:cc:dd:ee:01") in keys)
    }

    // In memory

    @Test
    fun theInMemoryIndexSavesReplacesAndRemoves() = runTest {
        val index = InMemoryDeviceIdentityIndex()
        val first = DeviceIdentity(DeviceId("tv-1"), setOf("a"), updatedEpochMillis = 0)
        val second = DeviceIdentity(DeviceId("tv-2"), setOf("c"), updatedEpochMillis = 0)
        index.save(first)
        index.save(DeviceIdentity(first.id, setOf("b"), updatedEpochMillis = 0))
        index.save(second)
        assertEquals(setOf(setOf("b"), setOf("c")), index.identities().map { it.keys }.toSet())

        index.remove(first.id)
        assertEquals(listOf(second), index.identities())
        index.removeAll()
        assertEquals(emptyList(), index.identities())
    }
}
