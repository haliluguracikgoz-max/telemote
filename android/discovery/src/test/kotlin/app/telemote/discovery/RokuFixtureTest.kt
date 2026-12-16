// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/RokuFixtureTests.swift.
package app.telemote.discovery

import app.telemote.core.Bytes
import app.telemote.core.Capability
import app.telemote.core.TVProtocol
import app.telemote.transport.HttpResponse
import app.telemote.transport.testing.FixtureJson
import app.telemote.transport.testing.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Roku session's recorded answers (shared/protocol-fixtures/roku/manifest.json). */
class RokuFixtureTest {
    @Test
    fun searchRequestsAreByteExact() {
        val requests = required(Fixtures.json(FixtureFiles.ROKU)["ssdp"]?.get("requests"))
        val multicast = required(requests.element("id", "msearch-multicast")?.get("datagram")?.stringValue)
        assertEquals(multicast, Ssdp.multicastSearch(Ssdp.SearchTarget.ROKU_ECP).decodeUtf8())
        val unicast = required(requests.element("id", "msearch-unicast")?.get("datagram")?.stringValue)
        assertEquals(unicast, Ssdp.unicastSearch(Ssdp.SearchTarget.ROKU_ECP, host = "192.168.1.134")?.decodeUtf8())
    }

    /** An answer counts as a Roku when the generic SSDP parser accepts it and its ST is `roku:ecp`. */
    @Test
    fun searchAnswersMatchTheFixtures() {
        val responses = required(Fixtures.json(FixtureFiles.ROKU)["ssdp"]?.get("responses")?.arrayValue)
        assertTrue(responses.size >= 20)
        for (response in responses) {
            val id = response["id"]?.stringValue ?: "?"
            val datagram = response.bytes("datagram", "datagramBase64")
            val sender = required(response["from"]?.stringValue, id)
            val answer = SsdpParser.searchResponse(datagram, sender)?.takeIf { it.target == Ssdp.SearchTarget.ROKU_ECP.rawValue }
            if (response["expect"]?.get("result")?.stringValue != "accept") {
                assertNull("$id must be rejected", answer)
                continue
            }
            val advertisement = required(answer, "$id must be accepted")
            val fields = required(response["expect"]?.get("ssdp"), id)
            assertEquals(id, fields["serialNumber"]?.stringValue, advertisement.rokuSerial)
            assertEquals(id, fields["host"]?.stringValue, advertisement.host)
            assertEquals(id, fields["port"]?.intValue, advertisement.port)
            assertEquals(id, fields["wakeupMAC"]?.stringValue, advertisement.wakeup?.macAddress?.toString()?.lowercase())
            assertEquals(id, fields["wakeupTimeoutSeconds"]?.intValue, advertisement.wakeup?.timeoutSeconds)
            assertEquals(id, fields["maxAgeSeconds"]?.intValue, advertisement.maxAgeSeconds)
        }
    }

    @Test
    fun deviceInfoParsingCases() {
        val cases = required(Fixtures.json(FixtureFiles.ROKU)["parsing"]?.arrayValue)
        var checked = 0
        for (item in cases) {
            if (item["parser"]?.stringValue != "deviceInfo") continue
            val id = item["id"]?.stringValue ?: "?"
            val info = RokuDeviceInfo.parse(item.bytes("body", "bodyBase64"))
            if (item["expect"]?.get("result")?.stringValue == "accept") {
                check(required(info, "$id must be accepted"), required(item["expect"]?.get("deviceInfo"), id), id)
            } else {
                assertNull("$id must be rejected", info)
            }
            checked += 1
        }
        assertTrue(checked >= 30)
    }

    /**
     * Every body the Roku session accepts is well-formed XML for this parser too, and the XML-level
     * rejections are refused.
     */
    @Test
    fun otherParsingCasesAtTheXmlLevel() {
        val cases = required(Fixtures.json(FixtureFiles.ROKU)["parsing"]?.arrayValue)
        val xmlRejections = setOf("lt-in-attribute", "duplicate-attribute", "oversized-body")
        for (item in cases) {
            val id = item["id"]?.stringValue ?: "?"
            val body = item.bytes("body", "bodyBase64")
            if (id in xmlRejections) {
                val refused = try {
                    XmlTree.parse(body)
                    false
                } catch (error: XmlParseException) {
                    true
                }
                assertTrue(id, refused)
            } else if (item["expect"]?.get("result")?.stringValue == "accept") {
                assertNotNull(id, XmlTree.parseOrNull(body))
            }
        }
    }

    @Test
    fun rootDescriptions() {
        val manifest = Fixtures.json(FixtureFiles.ROKU)
        val parsing = required(manifest["parsing"]?.element("id", "root-description-other-device"))
        val other = required(DeviceDescription.parse(parsing.bytes("body", "bodyBase64")))
        check(other, required(parsing["expect"]?.get("rootDescription")), "other-device")

        val exchange = required(manifest["http"]?.element("id", "root-description"))
        val bodyFile = required(exchange["response"]?.get("bodyFile")?.stringValue)
        val roku = required(DeviceDescription.parse(fixtureBytes(FixtureFiles.rokuBody(bodyFile))))
        check(roku, required(exchange["expect"]?.get("rootDescription")), "root-description")
    }

    @Test
    fun recordedDeviceInfoAnswers() {
        val exchanges = required(Fixtures.json(FixtureFiles.ROKU)["http"]?.arrayValue)
        var checked = 0
        for (exchange in exchanges) {
            if (exchange["parser"]?.stringValue != "deviceInfo") continue
            val id = exchange["id"]?.stringValue ?: "?"
            val bodyFile = exchange["response"]?.get("bodyFile")?.stringValue ?: continue
            val info = required(RokuDeviceInfo.parse(fixtureBytes(FixtureFiles.rokuBody(bodyFile))), id)
            check(info, required(exchange["expect"]?.get("deviceInfo"), id), id)
            checked += 1
        }
        assertTrue(checked >= 5)
    }

    /** 401 from a Roku: "Control by mobile apps" is disabled; 403: a Roku that refused the request. */
    @Test
    fun refusedDeviceInfoAnswers() {
        val exchanges = required(Fixtures.json(FixtureFiles.ROKU)["http"])
        val cases = listOf(
            "device-info-disabled" to TVSupport.NeedsSettingChange(SettingChange.RokuMobileControl),
            "device-info-hostname-host-header" to null,
        )
        for ((id, expected) in cases) {
            val exchange = required(exchanges.element("id", id), id)
            val candidate = required(BrandProber.rokuCandidate(response(exchange), "192.168.1.134"), id)
            assertEquals(TVProtocol.RokuEcp, candidate.tvProtocol)
            assertEquals(id, expected, candidate.support)
        }
        val notRoku = HttpResponse(status = 401, headers = mapOf("server" to "nginx"))
        assertNull(BrandProber.rokuCandidate(notRoku, "192.168.1.134"))
    }

    @Test
    fun deviceInfoBecomesACandidate() {
        val body = Fixtures.bytes(FixtureFiles.rokuBody("bodies/device-info-tv.xml"))
        val response = HttpResponse(status = 200, headers = mapOf("server" to "Roku/16.1.0"), body = body)
        val candidate = required(BrandProber.rokuCandidate(response, "192.168.1.134"))
        assertEquals("Living Room & Den", candidate.name?.text)
        assertEquals(RankedName.Rank.DeviceApi, candidate.name?.rank)
        assertEquals("Oturma odası", candidate.room)
        assertEquals("Roku", candidate.manufacturer)
        assertEquals("Roku TV", candidate.model)
        assertEquals("02:1a:2b:3c:4d:5e", candidate.macAddress?.toString()?.lowercase())
        assertTrue("serial:x01900abc123" in candidate.hardwareIds)
        assertTrue("uuid:28000000-0000-1000-8008-021a2b3c4d5e" in candidate.hardwareIds)
        val expected = setOf(Capability.Dpad, Capability.Volume, Capability.Power, Capability.PowerOn, Capability.InputSwitch)
        assertTrue(candidate.capabilities.containsAll(expected))
        assertEquals(TVSupport.Supported, candidate.support)

        val stick = Fixtures.bytes(FixtureFiles.rokuBody("bodies/device-info-stick.xml"))
        val stickCandidate = required(BrandProber.rokuCandidate(HttpResponse(status = 200, body = stick), "192.168.1.135"))
        assertEquals("Bedroom Stick", stickCandidate.name?.text)
        assertFalse(Capability.Volume in stickCandidate.capabilities)
        assertFalse(Capability.Power in stickCandidate.capabilities)
    }

    // region Helpers

    private fun response(exchange: FixtureJson): HttpResponse {
        val response = required(exchange["response"])
        val headers = LinkedHashMap<String, String>()
        for (pair in response["headers"]?.arrayValue.orEmpty()) {
            val name = pair[0]?.stringValue ?: continue
            val value = pair[1]?.stringValue ?: continue
            headers[name.lowercase()] = value
        }
        val bodyFile = response["bodyFile"]?.stringValue
        val body = if (bodyFile != null) {
            Fixtures.bytes(FixtureFiles.rokuBody(bodyFile))
        } else {
            Bytes.wrap((response["body"]?.stringValue ?: "").toByteArray())
        }
        return HttpResponse(status = required(response["status"]?.intValue), headers = headers, body = body)
    }

    private fun check(info: RokuDeviceInfo, expected: FixtureJson, id: String) {
        assertEquals("$id serialNumber", expected["serialNumber"]?.stringValue, info.serialNumber)
        assertEquals("$id deviceId", expected["deviceId"]?.stringValue, info.deviceId)
        assertEquals("$id udn", expected["udn"]?.stringValue, info.udn)
        assertEquals("$id vendorName", expected["vendorName"]?.stringValue, info.vendorName)
        assertEquals("$id modelName", expected["modelName"]?.stringValue, info.modelName)
        assertEquals("$id modelNumber", expected["modelNumber"]?.stringValue, info.modelNumber)
        assertEquals("$id displayName", expected["displayName"]?.stringValue, info.displayName)
        assertEquals("$id location", expected["userDeviceLocation"]?.stringValue, info.userDeviceLocation)
        assertEquals("$id isTV", expected["isTV"]?.boolValue, info.isTv)
        assertEquals("$id softwareVersion", expected["softwareVersion"]?.stringValue, info.softwareVersion)
        assertEquals("$id networkType", expected["networkType"]?.stringValue, info.networkType)
        assertEquals("$id wifiMAC", expected["wifiMAC"]?.stringValue, info.wifiMac?.toString()?.lowercase())
        assertEquals("$id ethernetMAC", expected["ethernetMAC"]?.stringValue, info.ethernetMac?.toString()?.lowercase())
        assertEquals("$id powerMode", expected["powerMode"]?.stringValue, info.powerMode)
        assertEquals("$id isPoweredOn", expected["isPoweredOn"]?.boolValue, info.isPoweredOn)
        assertEquals("$id ecpSettingMode", expected["ecpSettingMode"]?.stringValue, info.ecpSettingMode)
        assertEquals("$id wake on WLAN", expected["supportsWakeOnWLAN"]?.boolValue, info.supportsWakeOnWlan)
        assertEquals("$id TV power control", expected["supportsTVPowerControl"]?.boolValue, info.supportsTvPowerControl)
    }

    private fun check(description: DeviceDescription, expected: FixtureJson, id: String) {
        assertEquals("$id isRokuECP", expected["isRokuECP"]?.boolValue, description.isRokuEcp)
        assertEquals("$id friendlyName", expected["friendlyName"]?.stringValue, description.friendlyName)
        assertEquals("$id manufacturer", expected["manufacturer"]?.stringValue, description.manufacturer)
        assertEquals("$id modelName", expected["modelName"]?.stringValue, description.modelName)
        assertEquals("$id serialNumber", expected["serialNumber"]?.stringValue, description.serialNumber)
        assertEquals("$id udn", expected["udn"]?.stringValue, description.udn)
    }

    // endregion
}
