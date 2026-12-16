// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/SSDPTests.swift.
package app.telemote.discovery

import app.telemote.transport.testing.FixtureJson
import app.telemote.transport.testing.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SsdpTest {
    @Test
    fun lgSearchAndAnswersMatchTheFixtures() {
        val cases = required(Fixtures.json(FixtureFiles.LG_SSDP)["cases"])
        val search = text("msearch.second-screen", cases)
        assertEquals(search, Ssdp.multicastSearch(Ssdp.SearchTarget.LG_SECOND_SCREEN).decodeUtf8())

        val secondScreen = text("response.second-screen", cases)
        val answer = required(SsdpParser.searchResponse(secondScreen.toByteArray(), "192.168.1.50"))
        assertEquals(Ssdp.SearchTarget.LG_SECOND_SCREEN.rawValue, answer.target)
        assertEquals("192.168.1.50", answer.host)
        assertEquals(1048, answer.port)
        assertEquals(1800, answer.maxAgeSeconds)
        assertEquals("00000000-0000-4000-8000-0000000000aa", answer.deviceUuid)
        assertNull(answer.lgDeviceName)

        val renderer = text("response.dlna-renderer", cases)
        val dlna = required(SsdpParser.searchResponse(renderer.toByteArray(), "192.168.1.50"))
        assertEquals("[LG] webOS TV SM8200PLA", dlna.lgDeviceName)
        assertEquals("00000000-0000-4000-8000-0000000000bb", dlna.deviceUuid)
        assertEquals(1792, dlna.port)
    }

    @Test
    fun samsungSearchAndAnswersMatchTheFixtures() {
        val ssdp = required(Fixtures.json(FixtureFiles.SAMSUNG_DISCOVERY)["ssdp"])
        val search = required(ssdp["msearch"]?.stringValue)
        assertEquals(search, Ssdp.multicastSearch(Ssdp.SearchTarget.SAMSUNG_REMOTE_CONTROL).decodeUtf8())
        for (response in required(ssdp["responses"]?.arrayValue)) {
            val id = response["id"]?.stringValue ?: "?"
            val raw = required(response["raw"]?.stringValue, id)
            val expect = required(response["expect"], id)
            val host = required(expect["host"]?.stringValue, id)
            val answer = required(SsdpParser.searchResponse(raw.toByteArray(), host), id)
            assertEquals(id, expect["maxAgeSeconds"]?.intValue, answer.maxAgeSeconds)
            assertEquals(id, expect["location"]?.stringValue, answer.location.toString())
            assertEquals(id, expect["st"]?.stringValue, answer.target)
            assertEquals(id, expect["deviceId"]?.stringValue, answer.deviceUuid?.let(HardwareId::uuid))
        }
    }

    @Test
    fun buildsSearchesForEveryTarget() {
        for (target in Ssdp.SearchTarget.ALL) {
            val multicast = Ssdp.multicastSearch(target).decodeUtf8()
            assertTrue(multicast.startsWith("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n"))
            assertTrue(multicast.endsWith("ST: ${target.rawValue}\r\n\r\n"))
            assertTrue(multicast.contains("MX: 2\r\n"))
            val unicast = required(Ssdp.unicastSearch(target, host = "10.0.0.7")).decodeUtf8()
            assertTrue(unicast.contains("HOST: 10.0.0.7:1900\r\n"))
            assertFalse(unicast.contains("MX:"))
        }
        assertNull(Ssdp.unicastSearch(Ssdp.SearchTarget.DIAL, host = "tv.local"))
        assertNull(Ssdp.unicastSearch(Ssdp.SearchTarget.DIAL, host = "fe80::1"))
        val clamped = Ssdp.multicastSearch(Ssdp.SearchTarget.DIAL, maximumWaitSeconds = 60).decodeUtf8()
        assertTrue(clamped.contains("MX: 5\r\n"))
        assertNull(Ssdp.SearchTarget.of("has space"))
        assertNull(Ssdp.SearchTarget.of(""))
        assertEquals("urn:x:y:1", Ssdp.SearchTarget.of("urn:x:y:1")?.rawValue)
    }

    @Test
    fun acceptsAliveAnnouncements() {
        val text = "NOTIFY * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nNT: roku:ecp\r\nNTS: ssdp:alive\r\n" +
            "USN: uuid:roku:ecp:P0A070000007\r\nLOCATION: http://192.168.1.134:8060/\r\n\r\n"
        val notify = required(SsdpParser.advertisement(text.toByteArray(), "192.168.1.134"))
        assertEquals(SsdpAdvertisement.Kind.AliveNotification, notify.kind)
        assertEquals("roku:ecp", notify.target)
        assertEquals("P0A070000007", notify.rokuSerial)
        assertNull(SsdpParser.searchResponse(text.toByteArray(), "192.168.1.134"))

        val byebye = text.replace("ssdp:alive", "ssdp:byebye")
        assertNull(SsdpParser.advertisement(byebye.toByteArray(), "192.168.1.134"))
        val search = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nST: roku:ecp\r\n\r\n"
        assertNull(SsdpParser.advertisement(search.toByteArray(), "192.168.1.134"))
    }

    @Test
    fun readsTheMaximumAge() {
        val cases = listOf(
            "max-age=1800" to 1800, "max-age:1800" to 1800, "no-cache, MAX-AGE = 60" to 60, "max-age=" to null,
            "max-age=abc" to null, "max-age=12345678" to null, "private" to null, "max-age 30" to null,
            "max-age=١٢" to null,
        )
        for ((value, expected) in cases) {
            assertEquals(value, expected, SsdpParser.maxAge(value))
        }
    }

    @Test
    fun readsTheWakeupHeader() {
        val full = SsdpParser.wakeup("MAC=02-1a-2b-3c-4d-5e;Timeout=10")
        assertEquals("02:1A:2B:3C:4D:5E", full?.macAddress?.toString())
        assertEquals(10, full?.timeoutSeconds)
        val macOnly = SsdpParser.wakeup(" mac = 02:1A:2B:3C:4D:5E ; Timeout=0")
        assertNotNull(macOnly?.macAddress)
        assertNull(macOnly?.timeoutSeconds)
        assertNull(SsdpParser.wakeup("MAC=zz-zz-zz;Timeout=ten"))
        assertNull(SsdpParser.wakeup(""))
        assertNull(SsdpParser.wakeup("Timeout=3601")?.timeoutSeconds)
        assertNull(SsdpParser.wakeup("Timeout=١٠"))
    }

    @Test
    fun acceptsTheSendersOwnHttpLocation() {
        val cases = listOf(
            "http://192.168.1.134:8060/" to "192.168.1.134",
            "HTTP://192.168.1.134/desc.xml" to "192.168.1.134",
            "http://10.0.0.8:49152/description.xml" to "10.0.0.8",
        )
        for ((location, sender) in cases) {
            val accepted = required(LocalHttpLocation.parse(location, sender), location)
            assertEquals(location, sender, accepted.host)
        }
        assertEquals(80, LocalHttpLocation.parse("HTTP://192.168.1.134/desc.xml", "192.168.1.134")?.port)
    }

    /** An SSDP answer may only point at the device that sent it, over plain HTTP on a private address. */
    @Test
    fun refusesOtherLocations() {
        val cases = listOf(
            "http://192.168.1.77:8060/" to "192.168.1.134", "http://203.0.113.7:8060/" to "203.0.113.7",
            "https://192.168.1.134:8060/" to "192.168.1.134", "http://roku.local:8060/" to "192.168.1.134",
            "http://[fe80::1]:80/" to "fe80::1", "http://192.168.1.134:0/" to "192.168.1.134",
            "http://192.168.1.134:70000/" to "192.168.1.134", "http://user@192.168.1.134:8060/" to "192.168.1.134",
            "ftp://192.168.1.134/" to "192.168.1.134", "" to "192.168.1.134",
            "http://192.168.1.134:8060/" + "a".repeat(512) to "192.168.1.134",
        )
        for ((location, sender) in cases) {
            assertNull(location, LocalHttpLocation.parse(location, sender))
        }
    }

    @Test
    fun parsesMessagesDefensively() {
        assertNull(SsdpMessage.parse(ByteArray(0)))
        assertEquals(SsdpMessage.Kind.Response(200), SsdpMessage.parse("HTTP/1.1 200 OK".toByteArray())?.kind)
        assertNull(SsdpMessage.parse("HTTP/1.1 2000 OK\r\n\r\n".toByteArray()))
        assertNull(SsdpMessage.parse("GET / HTTP/1.1\r\n\r\n".toByteArray()))
        assertNull(SsdpMessage.parse("HTTP/1.1 200 OK\r\nX: 1\u0000\r\n\r\n".toByteArray()))
        val manyHeaders = "HTTP/1.1 200 OK\r\n" + "X: 1\r\n".repeat(65)
        assertNull(SsdpMessage.parse(manyHeaders.toByteArray()))
        val text = "HTTP/1.1 200 OK\r\nST: first\r\nst: second\r\nBad header\r\n\r\nST: body"
        assertEquals(mapOf("st" to "first"), SsdpMessage.parse(text.toByteArray())?.headers)
        assertEquals(SsdpMessage.Kind.Response(200), SsdpMessage.parse("HTTP/1.1  200 OK\n\n".toByteArray())?.kind)
        assertNull(SsdpMessage.parse("HTTP/1.1 ٢٠٠ OK\r\n\r\n".toByteArray()))
    }

    private fun text(name: String, cases: FixtureJson): String =
        required(cases.element("name", name)?.get("steps")?.get(0)?.get("text")?.stringValue, name)
}
