package app.telemote.core

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.serialization.SerializationException
import org.junit.jupiter.api.Test

/**
 * Ported from RemoteCoreTests/TVDeviceCodingTests.swift. The JSON keys are the Kotlin contract's:
 * hardware ids are written as [HARDWARE_IDS] (iOS: `hardwareIDs`), and `id` and `hardwareIds` have
 * defaults, so only the protocol, the name and the host are required.
 */
class TVDeviceCodingTest {
    private fun decode(text: String): TVDevice = storedJson.decodeFromString(TVDevice.serializer(), text)

    @Test
    fun aTVSavedBeforeKeysExistedDecodesWithNone() {
        val device = decode(SAVED_BEFORE_KEYS)
        assertEquals(emptySet(), device.supportedKeys)
        assertEquals(DeviceId("tv-1"), device.id)
        assertEquals(TVProtocol.RokuEcp, device.tvProtocol)
        assertEquals("Den", device.displayName)
        assertEquals(8_060, device.port)
        assertEquals(setOf(Capability.Dpad, Capability.Volume), device.capabilities)
        assertEquals(setOf("uuid:roku:ecp:X1"), device.hardwareIds)
    }

    @Test
    fun aSavedListFromBeforeKeysExistedKeepsItsTVs() {
        val text = """{"version":1,"devices":[$SAVED_BEFORE_KEYS],"lastUsedID":"tv-1","pendingRemovals":[]}"""
        val saved = checkNotNull(DeviceListCoding.decode(text.toByteArray(Charsets.UTF_8)))
        assertEquals(listOf(DeviceId("tv-1")), saved.devices.map { it.id })
        assertEquals(DeviceId("tv-1"), saved.lastUsedId)
    }

    /**
     * Every key is written as on iOS: the RemoteKey raw value, which is the case name in lower camel
     * case (all 51 keys, in the same order as RemoteKey.swift).
     */
    @Test
    fun everyKeyRoundTrips() {
        for (key in RemoteKey.entries) {
            val text = storedJson.encodeToString(RemoteKey.serializer(), key)
            assertEquals("\"" + key.name.replaceFirstChar { it.lowercase() } + "\"", text)
            assertEquals(key, storedJson.decodeFromString(RemoteKey.serializer(), text))
        }
        val device = TVDevice(
            tvProtocol = TVProtocol.LgWebOs,
            name = "Living Room",
            host = "192.168.1.20",
            supportedKeys = RemoteKey.entries.toSet(),
        )
        assertEquals(device, decode(storedJson.encodeToString(TVDevice.serializer(), device)))
    }

    @Test
    fun unknownOrDamagedKeysAreDropped() {
        val mixed = decode("""{$REQUIRED_FIELDS,"supportedKeys":["up","teleport",7,"select"]}""")
        assertEquals(setOf(RemoteKey.Up, RemoteKey.Select), mixed.supportedKeys)
        for (damaged in listOf("\"up\"", "7", "null", "{}")) {
            val device = decode("""{$REQUIRED_FIELDS,"supportedKeys":$damaged}""")
            assertEquals(emptySet(), device.supportedKeys, damaged)
        }
    }

    @Test
    fun theProtocolNameAndHostAreRequired() {
        for (field in listOf("tvProtocol", "name", "host")) {
            val fields = REQUIRED_FIELDS.split(",").filterNot { it.startsWith("\"$field\"") }
            assertFailsWith<SerializationException>(field) { decode("{" + fields.joinToString(",") + "}") }
        }
    }

    private companion object {
        /** The key the Kotlin contract writes hardware ids under. */
        const val HARDWARE_IDS = "hardwareIds"

        /** A TV as saved before `supportedKeys` existed. */
        val SAVED_BEFORE_KEYS =
            """{"id":"tv-1","tvProtocol":"roku","name":"Living Room","customName":"Den","host":"192.168.1.30",""" +
                """"port":8060,"capabilities":["dpad","volume"],"$HARDWARE_IDS":["uuid:roku:ecp:X1"]}"""

        const val REQUIRED_FIELDS = """"id":"tv-1","tvProtocol":"lg","name":"TV","host":"h","capabilities":[]"""
    }
}
