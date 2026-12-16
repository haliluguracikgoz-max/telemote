package app.telemote.core

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * Ported from RemoteCoreTests/DeviceStoreTests.swift: the formats of the saved TV list and of one
 * TV's credentials. The file tests (a missing, damaged or too large file) are in :core-android, with
 * the DataStore store.
 */
class DeviceListCodingTest {
    @Test
    fun theListIsAVersionedJsonObject() {
        val text = DeviceListCoding.encode(SavedDevices()).toString(Charsets.UTF_8)
        assertEquals("""{"version":1,"devices":[],"pendingRemovals":[]}""", text)
    }

    @Test
    fun theListRoundTrips() {
        val saved = SavedDevices(
            devices = listOf(FULL_DEVICE, sampleDevice()),
            lastUsedId = FULL_DEVICE.id,
            pendingRemovals = listOf(DeviceId("gone")),
        )
        assertEquals(saved, DeviceListCoding.decode(DeviceListCoding.encode(saved)))
    }

    @Test
    fun aTVThatDoesNotDecodeIsSkipped() {
        val good = sampleDevice(name = "Good")
        val goodJson = storedJson.encodeToString(TVDevice.serializer(), good)
        val bad = """{"id":"x","tvProtocol":"martian","name":"Bad","host":"h","capabilities":[]}"""
        val text = """{"version":2,"devices":[$bad,$goodJson,$goodJson,7],""" +
            """"lastUsedID":"x","pendingRemovals":["x",5,"y","y","${good.id.rawValue}"]}"""
        val decoded = checkNotNull(DeviceListCoding.decode(text.toByteArray(Charsets.UTF_8)))
        assertEquals(listOf(good), decoded.devices)
        assertNull(decoded.lastUsedId)
        assertEquals(listOf(DeviceId("x"), DeviceId("y")), decoded.pendingRemovals)
    }

    @Test
    fun otherDocumentsAreNotAList() {
        val others = listOf(
            "",
            "null",
            "[]",
            "{}",
            """{"version":1}""",
            """{"devices":{}}""",
            """{"version":"1","devices":[]}""",
        )
        for (text in others) {
            assertNull(DeviceListCoding.decode(text.toByteArray(Charsets.UTF_8)), text)
        }
        val empty = """{"version":1,"devices":[]}"""
        assertEquals(SavedDevices(), DeviceListCoding.decode(empty.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun theInMemoryStoreKeepsWhatItIsGiven() = runTest {
        val store = InMemoryDeviceStore(SavedDevices(listOf(sampleDevice())))
        val saved = SavedDevices(listOf(FULL_DEVICE), lastUsedId = FULL_DEVICE.id)
        store.save(saved)
        val loaded = store.load()
        assertEquals(saved, loaded)
        assertEquals(FULL_DEVICE, loaded.lastUsed)
    }

    // Credential coding (CredentialCodingTests)

    @Test
    fun credentialsRoundTrip() {
        val credentials = DeviceCredentials(
            token = "token-value",
            clientKey = "client-key",
            pinnedCertificateSha256 = Bytes.of(ByteArray(32) { 7 }),
            extras = mapOf("pairingID" to "42"),
        )
        assertEquals(credentials, CredentialCoding.decode(CredentialCoding.encode(credentials)))
    }

    @Test
    fun oversizedCredentialsAreRefused() {
        val huge = DeviceCredentials(extras = mapOf("blob" to "a".repeat(CredentialCoding.MAXIMUM_BYTES)))
        assertFailsWith<CredentialStoreError.TooLarge> { CredentialCoding.encode(huge) }
    }

    @Test
    fun unreadableDataIsNoCredentials() {
        for (text in listOf("", "[]", """{"token":5,"extras":{}}""", """{"extras":[]}""")) {
            assertNull(CredentialCoding.decode(text.toByteArray(Charsets.UTF_8)), text)
        }
        assertEquals(DeviceCredentials(), CredentialCoding.decode("""{"extras":{}}""".toByteArray(Charsets.UTF_8)))
        // Unlike iOS, where extras is required, the Kotlin contract gives every field a default.
        assertEquals(DeviceCredentials(), CredentialCoding.decode("{}".toByteArray(Charsets.UTF_8)))
    }
}
