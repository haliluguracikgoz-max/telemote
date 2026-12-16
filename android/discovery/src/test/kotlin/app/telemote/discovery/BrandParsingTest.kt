// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/BrandParsingTests.swift.
package app.telemote.discovery

import app.telemote.core.Capability
import app.telemote.core.TVProtocol
import app.telemote.transport.testing.FixtureJson
import app.telemote.transport.testing.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrandParsingTest {
    /** shared/protocol-fixtures/samsung/rest-device-info-*.json: every exchange and its `expect`. */
    @Test
    fun samsungDeviceInfo() {
        for (name in listOf("2015-unsupported", "2016", "2017", "2020", "2020-standby", "frame-2022")) {
            val fixture = Fixtures.json(FixtureFiles.samsungDeviceInfo(name))
            val expect = required(fixture["expect"], "expect of $name")
            for (exchange in required(fixture["exchanges"]?.arrayValue, "exchanges of $name")) {
                val json = required(exchange["response"]?.get("json"), "json of $name")
                val info = required(SamsungDeviceInfo.parse(json.jsonText.toByteArray()), "device info of $name")
                assertEquals(name, expect["modelYear"]?.intValue, info.modelYear)
                assertEquals(name, expect["tokenAuth"]?.boolValue, info.supportsTokenAuth)
                assertEquals(name, expect["powerState"]?.stringValue, info.powerState)
                assertEquals(name, expect["frameTV"]?.boolValue, info.isFrameTv)
                assertEquals(name, expect["touchPad"]?.boolValue, info.hasTouchPad)
                assertEquals(name, expect["wolMac"]?.stringValue, info.wifiMac?.toString()?.lowercase())
                assertEquals(name, expect["displayName"]?.stringValue, info.name)
                assertEquals(name, expect["deviceId"]?.stringValue, info.deviceUuid?.let(HardwareId::uuid))
                assertEquals(name, expect["supported"]?.boolValue == false, info.needsEncryptedPairing)

                val candidate = CandidateFactory.samsung(info, host = "192.168.1.20")
                val expectedSupport = if (expect["supported"]?.boolValue == false) {
                    TVSupport.Unsupported(UnsupportedReason.EncryptedPairing)
                } else {
                    TVSupport.Supported
                }
                assertEquals(name, expectedSupport, candidate.support)
                assertEquals(name, TVProtocol.SamsungTizen, candidate.tvProtocol)
                assertEquals(name, RankedName.Rank.DeviceApi, candidate.name?.rank)
                assertTrue(name, Capability.PowerOn in candidate.capabilities)
                assertEquals(name, info.hasTouchPad == true, Capability.Touchpad in candidate.capabilities)
            }
        }
    }

    @Test
    fun samsungRefusesOtherJson() {
        assertNotNull(SamsungDeviceInfo.parse("""{"type":"Samsung SmartTV"}""".toByteArray()))
        assertNull(SamsungDeviceInfo.parse("""{"device":{"type":"Other"}}""".toByteArray()))
        assertNull(SamsungDeviceInfo.parse("[]".toByteArray()))
        assertNull(SamsungDeviceInfo.parse("not json".toByteArray()))
        val deep = "[".repeat(40) + "]".repeat(40)
        assertNull(SamsungDeviceInfo.parse(deep.toByteArray()))
    }

    @Test
    fun samsungModelYearAndSeries() {
        assertEquals(2015, SamsungDeviceInfo.year("15_HAWKM_UHD_2D"))
        assertEquals(2020, SamsungDeviceInfo.year("20_NIKEM_UHD"))
        assertNull(SamsungDeviceInfo.year("NIKEM"))
        assertNull(SamsungDeviceInfo.year("05_OLD"))
        val jSeries = """{"device":{"type":"Samsung SmartTV","modelName":"UE48J6200","model":"16_X"}}"""
        assertEquals(true, SamsungDeviceInfo.parse(jSeries.toByteArray())?.needsEncryptedPairing)
        val mSeries = """{"device":{"type":"Samsung SmartTV","modelName":"UE55MU6400"}}"""
        assertEquals(false, SamsungDeviceInfo.parse(mSeries.toByteArray())?.needsEncryptedPairing)
    }

    /** shared/protocol-fixtures/lg/handshake.json: hello answers of three webOS generations. */
    @Test
    fun lgHello() {
        val cases = required(Fixtures.json(FixtureFiles.LG_HANDSHAKE)["cases"])
        for (name in listOf("hello.webos26", "hello.webos6", "hello.legacy")) {
            val steps = required(cases.element("name", name)?.get("steps")?.arrayValue, "steps of $name")
            val request = required(steps.firstOrNull { it["from"]?.stringValue == "client" }?.get("json"), name)
            assertEquals(name, request, FixtureJson.parse(LgHandshake.HELLO))
            val answer = required(steps.firstOrNull { it["from"]?.stringValue == "tv" }?.get("json"), name)
            val hello = required(LgHandshake.parseHello(answer.jsonText), "hello of $name")
            assertEquals(name, "c0ffee00-0000-4000-8000-000000000001", hello.deviceUuid)
            assertNotNull(name, hello.osVersion)
        }
    }

    @Test
    fun lgSystemInfo() {
        val cases = required(Fixtures.json(FixtureFiles.LG_HANDSHAKE)["cases"])
        val steps = required(cases.element("name", "getSystemInfo.before-register")?.get("steps"))
        val request = required(FixtureJson.parse(LgHandshake.SYSTEM_INFO_REQUEST))
        assertEquals(steps[0]?.get("json")?.get("uri"), request["uri"])
        assertEquals(FixtureJson.Obj(emptyMap()), request["payload"])
        val fixtureReply = required(steps[1]?.get("json")?.jsonText)
        val reply = fixtureReply.replace("get_sys_info", LgHandshake.SYSTEM_INFO_ID)
        assertTrue(LgHandshake.isSystemInfoReply(reply))
        assertEquals("OLED65C25LB", LgHandshake.modelName(reply))
        assertFalse(LgHandshake.isSystemInfoReply(fixtureReply))

        val error = """{"type":"error","id":"telemote-system-info","error":"401 insufficient permissions","payload":{}}"""
        assertTrue(LgHandshake.isSystemInfoReply(error))
        assertNull(LgHandshake.modelName(error))
    }

    @Test
    fun lgHelloRefusesOtherMessages() {
        assertNull(LgHandshake.parseHello("""{"type":"hello"}"""))
        assertNull(LgHandshake.parseHello("""{"type":"response","payload":{"deviceType":"tv"}}"""))
        assertNull(LgHandshake.parseHello("""{"type":"hello","payload":{"deviceType":"speaker"}}"""))
        assertNull(LgHandshake.parseHello("hello"))
        val noUuid = LgHandshake.parseHello("""{"type":"hello","payload":{"deviceOS":"webOS"}}""")
        assertNotNull(noUuid)
        assertNull(noUuid?.deviceUuid)
    }

    @Test
    fun capabilityGuesses() {
        assertTrue(CapabilityGuess.roku(isTv = false).intersect(setOf(Capability.Volume, Capability.Power, Capability.PowerOn)).isEmpty())
        assertTrue(
            CapabilityGuess.roku(isTv = true).containsAll(
                setOf(Capability.Volume, Capability.Mute, Capability.Power, Capability.PowerOn, Capability.InputSwitch),
            ),
        )
        assertTrue(Capability.PowerOn in CapabilityGuess.lg(hasMac = true))
        assertFalse(Capability.PowerOn in CapabilityGuess.lg(hasMac = false))
        assertTrue(CapabilityGuess.samsung(hasTouchPad = null, hasMac = false).intersect(setOf(Capability.Touchpad, Capability.PowerOn)).isEmpty())
        assertTrue(Capability.Dpad in CapabilityGuess.ANDROID_TV)
    }
}
