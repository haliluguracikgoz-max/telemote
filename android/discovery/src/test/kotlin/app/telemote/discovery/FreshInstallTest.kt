// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/FreshInstallTests.swift.
package app.telemote.discovery

import app.telemote.core.Bytes
import app.telemote.core.TVProtocol
import app.telemote.core.encodeUtf8
import app.telemote.transport.HttpResponse
import app.telemote.transport.TransportError
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.FakeStreamConnector
import app.telemote.transport.testing.FakeWebSocketConnector
import app.telemote.transport.testing.Fixtures
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A fresh install (issue #28): the list's first scan starts before the local network permission is
 * granted (Android 17, `ACCESS_LOCAL_NETWORK`), and nothing is saved to probe. On iOS the first
 * search round and sweep failed while the system prompt was up; Android sends nothing before the
 * grant, then starts at once. The probe ledger rules (a silent probe holds nothing back) are the same.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FreshInstallTest {
    /** After the grant, NSD reports the TV (AirPlay, manufacturer Samsung): it is identified at once. */
    @Test
    fun aTvThatNsdReportsAfterThePermissionIsFoundAtOnce() = runTest {
        val permission = TestFlag()
        val airPlay = samsungAirPlay()
        val mdns = ScriptedMdnsBrowser(answers = mapOf(airPlay.service.name to airPlay.resolution))
        val network = TestNetwork()
        network.permission = permission
        network.http = samsungHttp { true }
        network.mdns = mdns
        // No sweep in this test: only NSD can lead to the TV.
        val recorder = record(network.service(this, TestConfiguration.FAST.copy(sweepDelay = 60.seconds)).discover())

        assertTrue(recorder.wait { it.access == DiscoverySnapshot.Access.PermissionNeeded } != null)
        delay(2.seconds)
        assertTrue(network.http.requests.isEmpty() && !mdns.isBrowsing)
        permission.set()
        assertTrue(eventually { mdns.isBrowsing })
        mdns.report(airPlay.service)
        val found = recorder.wait(timeout = 5.seconds) { it.devices.isNotEmpty() }
        val device = required(found?.devices?.firstOrNull(), "the Samsung TV")
        assertEquals(TVProtocol.SamsungTizen, device.tvProtocol)
        assertEquals(TV_HOST, device.host)
        assertEquals("[TV] Samsung Q80 Series (55)", device.name)
        assertEquals(DiscoverySnapshot.Access.Granted, found?.access)
    }

    /** No hint for the TV at all: the sweep starts as soon as the permission is granted, and finds it. */
    @Test
    fun theSweepStartsAsSoonAsThePermissionIsGranted() = runTest {
        val permission = TestFlag()
        val network = TestNetwork()
        network.permission = permission
        network.http = samsungHttp { true }
        network.mdns = FakeMdnsBrowser(listOf(APPLE_TV))
        val recorder = record(network.service(this).discover())

        assertTrue(recorder.wait { it.access == DiscoverySnapshot.Access.PermissionNeeded } != null)
        delay(5.seconds)
        assertTrue(network.http.requests.isEmpty())
        permission.set()
        val granted = testScheduler.timeSource.markNow()
        val found = recorder.wait(timeout = 5.seconds) { it.devices.isNotEmpty() }
        assertEquals(TV_HOST, found?.devices?.firstOrNull()?.host)
        // Only a sweep reaches the TV: the next interface check, the head start and one probe.
        assertEquals(setOf(DiscoverySource.UnicastProbe), found?.results?.firstOrNull()?.sources)
        assertTrue(granted.elapsedNow() < 1.seconds)
    }

    /**
     * A probe that got no answer holds nothing back: the TV answers a search after the sweep found it
     * silent, and it is probed again at once.
     */
    @Test
    fun aSilentSweepProbeDoesNotHoldBackASearchAnswer() = runTest {
        val isAwake = TestFlag()
        val network = TestNetwork()
        network.http = samsungHttp { isAwake.isSet }
        network.mdns = FakeMdnsBrowser(listOf(APPLE_TV))
        val recorder = record(network.service(this).discover())

        val http = network.http
        assertTrue(eventually { http.requests.any { it.url.host == TV_HOST } })
        isAwake.set()
        network.channel.deliver(samsungSearchAnswer())
        val found = recorder.wait(timeout = 5.seconds) { it.devices.isNotEmpty() }
        assertEquals(TVProtocol.SamsungTizen, found?.devices?.firstOrNull()?.tvProtocol)
        val probes = http.requests.filter { it.url.host == TV_HOST && it.url.port == 8001 }
        assertEquals(TestConfiguration.FAST.probeTimeout, probes.first().timeout)
        assertTrue(probes.any { it.timeout == TestConfiguration.FAST.targetedProbeTimeout })
    }

    /**
     * A host that refuses every other brand's port but stays silent on 8001 within the sweep's short
     * timeout gets a second, longer look there (samsung.md §2: references wait up to 5 s).
     */
    @Test
    fun aHostThatAnswersElsewhereGetsASecondLookAtASilentPort() = runTest {
        val json = Bytes.wrap(BrandAnswers.samsungJson())
        val answers = TestCounter()
        val network = TestNetwork()
        network.http = FakeHttpClient { request ->
            if (request.url.host != TV_HOST) throw TransportError.ConnectionFailed
            if (request.url.port != 8001) throw TransportError.ConnectionRefused
            // The sweep's probe times out; the second look gets the answer.
            if (answers.next() <= 1) throw TransportError.TimedOut
            HttpResponse(status = 200, body = json)
        }
        network.webSockets = FakeWebSocketConnector { request ->
            throw if (request.url.host == TV_HOST) TransportError.ConnectionRefused else TransportError.ConnectionFailed
        }
        network.streams = FakeStreamConnector { request ->
            throw if (request.host == TV_HOST) TransportError.ConnectionRefused else TransportError.ConnectionFailed
        }
        network.mdns = FakeMdnsBrowser(listOf(APPLE_TV))
        val configuration = TestConfiguration.FAST
        val recorder = record(network.service(this, configuration).discover())

        val found = recorder.wait(timeout = 5.seconds) { it.devices.isNotEmpty() }
        assertEquals(TVProtocol.SamsungTizen, found?.devices?.firstOrNull()?.tvProtocol)
        val timeouts = network.http.requests.filter { it.url.host == TV_HOST && it.url.port == 8001 }.map { it.timeout }
        assertEquals(configuration.probeTimeout, timeouts.first())
        assertTrue(configuration.targetedProbeTimeout in timeouts)
    }

    /**
     * A 2023 Samsung answered its info within about 2 s (samsung.md §2). The sweep waits for it, even
     * when no other port answers (a TV that drops packets to closed ports gets no second look).
     */
    @Test
    fun aTvThatAnswersAfterTwoSecondsIsFoundByTheSweep() = runTest {
        val json = Bytes.wrap(BrandAnswers.samsungJson())
        val network = TestNetwork()
        network.http = FakeHttpClient { request ->
            if (request.url.host != TV_HOST || request.url.port != 8001) throw TransportError.ConnectionFailed
            delay(2.seconds)
            HttpResponse(status = 200, body = json)
        }
        val configuration = TestConfiguration.FAST.copy(probeTimeout = LocalNetworkDiscovery.Configuration().probeTimeout)
        val recorder = record(network.service(this, configuration).discover())

        val found = recorder.wait(timeout = 15.seconds) { it.devices.isNotEmpty() }
        assertEquals(TV_HOST, found?.devices?.firstOrNull()?.host)
        assertEquals(setOf(DiscoverySource.UnicastProbe), found?.results?.firstOrNull()?.sources)
    }

    /** A TV that just appeared can be slow to resolve: a failed resolution is tried again. */
    @Test
    fun aServiceThatFailsToResolveIsTriedAgain() = runTest {
        val airPlay = samsungAirPlay()
        val mdns = ScriptedMdnsBrowser(answers = mapOf(airPlay.service.name to airPlay.resolution), failedResolutions = 1)
        val network = TestNetwork()
        network.http = samsungHttp { true }
        network.mdns = mdns
        // No sweep in this test: only NSD can find the TV.
        val recorder = record(network.service(this, TestConfiguration.FAST.copy(sweepDelay = 60.seconds)).discover())

        assertTrue(eventually { mdns.isBrowsing })
        mdns.report(airPlay.service)
        val found = recorder.wait(timeout = 5.seconds) { it.devices.isNotEmpty() }
        assertEquals(TV_HOST, found?.devices?.firstOrNull()?.host)
        assertEquals(2, mdns.resolutions)
    }

    /** A service as NSD reports it, and what resolving it gives (the TXT record comes with that). */
    data class ResolvableService(val service: MdnsService, val resolution: MdnsResolution)

    private companion object {
        const val TV_HOST = "192.168.1.20"

        /** An Apple TV's AirPlay service: not a TV to probe. */
        val APPLE_TV = MdnsService(
            name = "Living Room",
            type = MdnsServiceType.AIR_PLAY,
            txt = TxtRecord.of(mapOf("manufacturer" to "Apple Inc.", "model" to "AppleTV14,1")),
        )

        /** The Samsung TV's AirPlay service (shared/protocol-fixtures/samsung/discovery.json). */
        fun samsungAirPlay(): ResolvableService {
            val entries = required(Fixtures.json(FixtureFiles.SAMSUNG_DISCOVERY)["bonjour"], "bonjour entries")
            val entry = required(entries.element("id", "airplay"), "airplay entry")
            val name = required(entry["instanceName"]?.stringValue, "instanceName")
            val manufacturer = required(entry["txt"]?.get("manufacturer")?.stringValue, "manufacturer")
            val model = required(entry["txt"]?.get("model")?.stringValue, "model")
            return ResolvableService(
                MdnsService(name = name, type = MdnsServiceType.AIR_PLAY),
                MdnsResolution(listOf(TV_HOST), TxtRecord.of(mapOf("manufacturer" to manufacturer, "model" to model))),
            )
        }

        /** The Samsung TV's answer to a search for its remote control receiver, from 192.168.1.20. */
        fun samsungSearchAnswer(): ReceivedDatagram {
            val responses = required(Fixtures.json(FixtureFiles.SAMSUNG_DISCOVERY)["ssdp"]?.get("responses"), "SSDP responses")
            val raw = required(responses.element("id", "colon-max-age")?.get("raw")?.stringValue, "colon-max-age")
            return ReceivedDatagram(raw.encodeUtf8(), TV_HOST, Ssdp.PORT)
        }

        /**
         * The TV at [TV_HOST] answers its info on 8001 while [isAnswering] holds; other hosts, and the
         * TV otherwise, stay silent (no such host, or the TV asleep).
         */
        fun samsungHttp(isAnswering: () -> Boolean): FakeHttpClient {
            val json = Bytes.wrap(BrandAnswers.samsungJson())
            return FakeHttpClient { request ->
                if (!isAnswering() || request.url.host != TV_HOST || request.url.port != 8001) throw TransportError.ConnectionFailed
                HttpResponse(status = 200, body = json)
            }
        }
    }
}
