// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/DiscoveryServiceTests.swift ("Scanning") and
// the "Typed address" suite of BrandProberTests.swift.
package app.telemote.discovery

import app.telemote.core.Bytes
import app.telemote.core.Capability
import app.telemote.core.DeviceId
import app.telemote.core.MacAddress
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.transport.HttpResponse
import app.telemote.transport.TransportError
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.FakeStreamConnection
import app.telemote.transport.testing.FakeStreamConnector
import app.telemote.transport.testing.Fixtures
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whole scans against fake networks: what the onboarding screen sees. */
class LocalNetworkDiscoveryTest {
    @Test
    fun findsARokuWithUnicastSearches() = runTest {
        val network = TestNetwork()
        network.http = rokuHttp(ROKU_HOST)
        network.channel = rokuChannel(answering = ROKU_HOST)
        val recorder = record(network.service(this).discover())

        val snapshot = required(
            recorder.wait { it.results.firstOrNull()?.sources?.containsAll(listOf(DiscoverySource.Ssdp, DiscoverySource.UnicastProbe)) == true },
            "a Roku found by SSDP and its probe",
        )
        assertEquals(1, snapshot.results.size)
        val result = snapshot.results.first()
        assertEquals(TVProtocol.RokuEcp, result.device.tvProtocol)
        assertEquals("Living Room & Den", result.device.name)
        assertEquals("Oturma odası", result.device.room)
        assertTrue(Capability.PowerOn in result.device.capabilities)
        assertEquals(TVSupport.Supported, result.support)
        assertEquals(listOf(ROKU_HOST), snapshot.devices.map { it.host })
        assertEquals(DiscoverySnapshot.Access.Granted, snapshot.access)
        assertEquals(DiscoverySnapshot.NetworkStatus.Available, snapshot.network)
        assertFalse(snapshot.isMulticastActive)
        assertTrue(network.channel.sent.none { it.host == Ssdp.MULTICAST_ADDRESS })

        val settled = recorder.wait { !it.isSearching }
        assertEquals(1, settled?.results?.size)
    }

    /** Android searches by multicast and to each host in every round (an access point may drop multicast). */
    @Test
    fun searchesByMulticastWhileItWorks() = runTest {
        val lock = FakeMulticastLock()
        val network = TestNetwork()
        network.multicastLock = lock
        network.http = rokuHttp(ROKU_HOST)
        network.channel = rokuChannel(answering = Ssdp.MULTICAST_ADDRESS)
        val recorder = record(network.service(this).discover())

        val snapshot = required(recorder.wait { it.isMulticastActive && it.devices.isNotEmpty() }, "a Roku found by multicast")
        assertEquals(TVProtocol.RokuEcp, snapshot.devices.first().tvProtocol)
        val multicast = network.channel.sent.filter { it.host == Ssdp.MULTICAST_ADDRESS }
        assertTrue(multicast.isNotEmpty())
        assertTrue(multicast.all { it.port == Ssdp.PORT && it.text.contains("\r\nMX: 2\r\n") })
        assertTrue(network.channel.sent.any { it.host == ROKU_HOST })
        assertTrue(lock.isHeld)

        recorder.stop()
        assertTrue(eventually { !lock.isHeld && network.channel.isClosed })
        assertEquals(1, lock.timesAcquired)
    }

    @Test
    fun fallsBackToUnicastWhenMulticastFails() = runTest {
        val network = TestNetwork()
        network.multicastLock = FakeMulticastLock()
        network.http = rokuHttp(ROKU_HOST)
        network.channel = rokuChannel(answering = ROKU_HOST, failsMulticast = true)
        val recorder = record(network.service(this).discover())

        val snapshot = required(recorder.wait { it.devices.isNotEmpty() }, "a Roku")
        assertFalse(snapshot.isMulticastActive)
        assertTrue(network.channel.sent.any { it.host == ROKU_HOST })
        assertTrue(network.channel.sent.none { it.host == Ssdp.MULTICAST_ADDRESS })
    }

    /** NSD reports the TXT record with the resolution, not with the service it found. */
    @Test
    fun findsAndroidTvOverNsd() = runTest {
        val network = TestNetwork()
        val service = MdnsService(name = "Living Room TV", type = MdnsServiceType.ANDROID_TV_REMOTE)
        val resolution = MdnsResolution(
            addresses = listOf("fe80::1", "192.168.1.40"),
            txt = TxtRecord.of(mapOf("bt" to "02:11:22:33:44:55")),
        )
        network.mdns = FakeMdnsBrowser(listOf(service), mapOf("Living Room TV" to resolution))
        val recorder = record(network.service(this).discover())

        val snapshot = required(recorder.wait { it.devices.isNotEmpty() }, "an Android TV")
        val device = snapshot.devices.first()
        assertEquals(TVProtocol.AndroidTvRemote, device.tvProtocol)
        assertEquals("192.168.1.40", device.host)
        assertEquals("Living Room TV", device.name)
        assertTrue("bt:02:11:22:33:44:55" in device.hardwareIds)
        assertEquals(setOf(DiscoverySource.Mdns), snapshot.results.first().sources)
        assertEquals(DiscoverySnapshot.Access.Granted, snapshot.access)
    }

    @Test
    fun findsSamsungThroughItsNsdInfoUrl() = runTest {
        val json = Bytes.wrap(BrandAnswers.samsungJson())
        val network = TestNetwork()
        network.http = FakeHttpClient { request ->
            if (request.url.toString() != "http://192.168.1.20:8001/api/v2/") throw TransportError.ConnectionFailed
            HttpResponse(status = 200, body = json)
        }
        val service = MdnsService(name = "uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee", type = MdnsServiceType.SAMSUNG_MULTISCREEN)
        // No IPv4 address: only the info URL in the TXT record leads to the TV.
        val resolution = MdnsResolution(
            addresses = listOf("fe80::2"),
            txt = TxtRecord.of(mapOf("se" to "http://192.168.1.20:8001/api/v2/")),
        )
        network.mdns = FakeMdnsBrowser(listOf(service), mapOf(service.name to resolution))
        val recorder = record(network.service(this).discover())

        val snapshot = required(recorder.wait { it.devices.isNotEmpty() }, "a Samsung TV")
        val device = snapshot.devices.first()
        assertEquals(TVProtocol.SamsungTizen, device.tvProtocol)
        assertEquals("[TV] Samsung Q80 Series (55)", device.name)
        assertEquals(MacAddress.parse("02:00:00:12:34:56"), device.macAddress)
        assertTrue("uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee" in device.hardwareIds)
        assertTrue(device.capabilities.containsAll(listOf(Capability.PowerOn, Capability.Touchpad)))
    }

    /** A service that already carries its TXT record (as on iOS) needs no resolution. */
    @Test
    fun aServiceWithItsInfoUrlNeedsNoResolution() = runTest {
        val json = Bytes.wrap(BrandAnswers.samsungJson())
        val network = TestNetwork()
        network.http = FakeHttpClient { request ->
            if (request.url.toString() != "http://192.168.1.20:8001/api/v2/") throw TransportError.ConnectionFailed
            HttpResponse(status = 200, body = json)
        }
        val mdns = ScriptedMdnsBrowser()
        network.mdns = mdns
        val recorder = record(network.service(this).discover())

        assertTrue(eventually { mdns.isBrowsing })
        mdns.report(
            MdnsService(
                name = "uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee",
                type = MdnsServiceType.SAMSUNG_MULTISCREEN,
                txt = TxtRecord.of(mapOf("se" to "http://192.168.1.20:8001/api/v2/")),
            ),
        )
        val snapshot = required(recorder.wait { it.devices.isNotEmpty() }, "a Samsung TV")
        assertEquals(TVProtocol.SamsungTizen, snapshot.devices.first().tvProtocol)
        assertEquals(0, mdns.resolutions)
    }

    /** Android 17 without `ACCESS_LOCAL_NETWORK`: reported, and nothing reaches the local network. */
    @Test
    fun reportsThatThePermissionIsNeededAndSendsNothing() = runTest {
        val mdns = ScriptedMdnsBrowser()
        val lock = FakeMulticastLock()
        val network = TestNetwork()
        network.permission = TestFlag()
        network.mdns = mdns
        network.multicastLock = lock
        val known = TVDevice(tvProtocol = TVProtocol.RokuEcp, name = "Salon", host = ROKU_HOST)
        val recorder = record(network.service(this).discover(listOf(known)))

        val snapshot = required(recorder.wait { it.access == DiscoverySnapshot.Access.PermissionNeeded }, "a permission request")
        assertTrue(snapshot.results.isEmpty())
        assertTrue(snapshot.isSearching)
        // Well past the first search round, sweep and known-TV probe.
        recorder.wait(timeout = TestConfiguration.FAST.searchDuration * 10) { false }
        assertTrue(network.http.requests.isEmpty())
        assertTrue(network.webSockets.requests.isEmpty())
        assertTrue(network.streams.requests.isEmpty())
        assertTrue(network.channel.sent.isEmpty())
        assertFalse(mdns.isBrowsing)
        assertEquals(0, lock.timesAcquired)
        assertTrue(recorder.wait { true }?.isSearching == true)
    }

    /** Wi-Fi comes on after the scan started: the new network is searched at once. */
    @Test
    fun searchesANetworkThatAppearsLater() = runTest {
        val interfaces = TestInterfaces(emptyList())
        val network = TestNetwork()
        network.interfaces = interfaces
        network.http = rokuHttp(ROKU_HOST)
        network.channel = rokuChannel(answering = ROKU_HOST)
        val recorder = record(network.service(this).discover())

        val offline = recorder.wait { it.network == DiscoverySnapshot.NetworkStatus.Unavailable }
        assertTrue(offline?.results?.isEmpty() == true)
        interfaces.set(listOf(TestInterfaces.HOME_WIFI))
        val online = recorder.wait { it.network == DiscoverySnapshot.NetworkStatus.Available && it.devices.isNotEmpty() }
        assertEquals(TVProtocol.RokuEcp, online?.devices?.firstOrNull()?.tvProtocol)
    }

    @Test
    fun aKnownTvIsProbedFirstAndKeepsItsIdentity() = runTest {
        val network = TestNetwork()
        network.interfaces = TestInterfaces(emptyList())
        network.http = rokuHttp(ROKU_HOST)
        val known = TVDevice(
            id = DeviceId("saved-roku"),
            tvProtocol = TVProtocol.RokuEcp,
            name = "Salon",
            customName = "My TV",
            host = ROKU_HOST,
            room = "Salon",
            capabilities = setOf(Capability.Dpad),
        )
        val recorder = record(network.service(this).discover(listOf(known)))

        val snapshot = required(recorder.wait { it.results.isNotEmpty() }, "the known TV")
        val result = snapshot.results.first()
        assertEquals(known.id, result.id)
        assertTrue(result.isKnown)
        assertEquals(setOf(DiscoverySource.UnicastProbe, DiscoverySource.KnownDevice), result.sources)
        assertEquals("My TV", result.device.customName)
        assertEquals("Living Room & Den", result.device.name)
        assertEquals("Salon", result.device.room)
        assertEquals(setOf(Capability.Dpad), result.device.capabilities)
        assertEquals(TestNetwork.LAST_SEEN, result.device.lastSeenEpochMillis)
    }

    @Test
    fun stopsWhenTheCollectorStops() = runTest {
        val mdns = ScriptedMdnsBrowser()
        val network = TestNetwork()
        network.mdns = mdns
        network.multicastLock = FakeMulticastLock()
        val recorder = record(network.service(this).discover())
        assertNotNull(recorder.wait { true })
        assertTrue(eventually { mdns.isBrowsing && network.channel.sent.isNotEmpty() })
        recorder.stop()
        val channel = network.channel
        assertTrue(eventually { channel.isClosed && !mdns.isBrowsing })
    }

    // region Typed address

    @Test
    fun refusesInvalidAddressesBeforeSendingAnything() = runTest {
        val network = TestNetwork()
        val service = network.service(this)
        assertEquals(IdentificationResult.Refused(ManualAddressError.InvalidFormat), service.identify("tv.local"))
        assertEquals(IdentificationResult.Refused(ManualAddressError.NotLocal), service.identify("8.8.8.8"))
        assertTrue(network.http.requests.isEmpty())
        assertTrue(network.webSockets.requests.isEmpty())
        assertTrue(network.streams.requests.isEmpty())
    }

    @Test
    fun findsARokuAtATypedAddress() = runTest {
        val network = TestNetwork()
        network.http = rokuHttp(ROKU_HOST)
        val result = network.service(this).identify(" $ROKU_HOST ")
        val found = (result as? IdentificationResult.Found)?.result ?: throw AssertionError("Expected a TV, got $result")
        assertEquals(TVProtocol.RokuEcp, found.device.tvProtocol)
        assertEquals("Living Room & Den", found.device.name)
        assertEquals(setOf(DiscoverySource.ManualEntry), found.sources)
        assertEquals(TVSupport.Supported, found.support)
        assertFalse(found.isKnown)
    }

    @Test
    fun tellsSilenceFromAnUnknownDevice() = runTest {
        assertEquals(IdentificationResult.NoResponse, TestNetwork().service(this).identify("192.168.1.50"))
        val refusing = TestNetwork()
        refusing.http = FakeHttpClient { throw TransportError.ConnectionRefused }
        assertEquals(IdentificationResult.UnrecognizedDevice, refusing.service(this).identify("192.168.1.50"))
    }

    @Test
    fun prefersTheBrandProtocolOverAndroidTv() = runTest {
        val json = Bytes.wrap(BrandAnswers.samsungJson())
        val network = TestNetwork()
        network.http = FakeHttpClient { request ->
            if (request.url.port != 8001) throw TransportError.ConnectionRefused
            HttpResponse(status = 200, body = json)
        }
        network.streams = FakeStreamConnector { FakeStreamConnection() }
        val result = network.service(this).identify("192.168.1.20")
        val found = (result as? IdentificationResult.Found)?.result ?: throw AssertionError("Expected a TV, got $result")
        assertEquals(TVProtocol.SamsungTizen, found.device.tvProtocol)
    }

    @Test
    fun aKnownTvKeepsItsIdentity() = runTest {
        val network = TestNetwork()
        network.http = rokuHttp(ROKU_HOST)
        val known = TVDevice(
            id = DeviceId("saved-roku"),
            tvProtocol = TVProtocol.RokuEcp,
            name = "Salon",
            host = "192.168.1.99",
            hardwareIds = setOf("serial:x01900abc123"),
        )
        val result = network.service(this).identify(ROKU_HOST, knownDevices = listOf(known))
        val found = (result as? IdentificationResult.Found)?.result ?: throw AssertionError("Expected a TV, got $result")
        assertEquals(known.id, found.id)
        assertTrue(found.isKnown)
        assertEquals(setOf(DiscoverySource.ManualEntry, DiscoverySource.KnownDevice), found.sources)
        assertEquals(ROKU_HOST, found.device.host)
    }

    @Test
    fun loopbackOnlyWhenAllowed() = runTest {
        val network = TestNetwork()
        network.http = rokuHttp("127.0.0.1")
        val service = network.service(this)
        assertEquals(IdentificationResult.Refused(ManualAddressError.Reserved), service.identify("127.0.0.1"))
        val result = service.identify("127.0.0.1", allowsLoopback = true)
        val found = (result as? IdentificationResult.Found)?.result ?: throw AssertionError("Expected a TV, got $result")
        assertEquals("127.0.0.1", found.device.host)
    }

    // endregion

    companion object {
        const val ROKU_HOST = "192.168.1.134"

        /** The Roku TV's answer to `ST: roku:ecp` (shared/protocol-fixtures/roku/manifest.json). */
        fun rokuAnswer(): ReceivedDatagram {
            val responses = required(Fixtures.json(FixtureFiles.ROKU)["ssdp"]?.get("responses"), "Roku SSDP responses")
            val answer = required(responses.element("id", "ssdp-answer-tv"), "ssdp-answer-tv")
            return ReceivedDatagram(Bytes.wrap(answer.bytes("datagram", "datagramBase64")), ROKU_HOST, Ssdp.PORT)
        }

        /** A channel on which the Roku answers searches sent to [answering]. */
        fun rokuChannel(answering: String, failsMulticast: Boolean = false): FakeDatagramChannel {
            val answer = rokuAnswer()
            return FakeDatagramChannel(failsMulticast) { sent ->
                if (sent.host == answering && sent.port == Ssdp.PORT && sent.text.contains("\r\nST: roku:ecp\r\n")) {
                    listOf(answer)
                } else {
                    emptyList()
                }
            }
        }
    }
}
