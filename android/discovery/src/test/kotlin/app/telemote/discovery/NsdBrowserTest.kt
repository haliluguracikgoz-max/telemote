package app.telemote.discovery

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** NSD browsing and resolution against a scripted [NsdManager]. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class NsdBrowserTest {
    @Test
    fun browsesEachTypeAndReportsServicesWithTheBrowsedType() = runTest {
        val nsd = FakeNsd()
        val services = collect(NsdBrowser(nsd).browse(listOf(MdnsServiceType.ANDROID_TV_REMOTE, MdnsServiceType.GOOGLE_CAST)))
        runCurrent()
        assertEquals(listOf(MdnsServiceType.ANDROID_TV_REMOTE, MdnsServiceType.GOOGLE_CAST), nsd.discoveries.map { it.type })
        // Android writes the found type its own way; the browsed one is reported.
        nsd.discoveries[0].listener.onServiceFound(service("Living Room TV", "_androidtvremote2._tcp."))
        nsd.discoveries[1].listener.onServiceFound(service("", "_googlecast._tcp."))
        runCurrent()
        assertEquals(listOf("Living Room TV" to MdnsServiceType.ANDROID_TV_REMOTE), services.list.map { it.name to it.type })

        services.stop()
        runCurrent()
        assertEquals(nsd.discoveries.map { it.listener }.toSet(), nsd.stopped.toSet())
    }

    @Test
    fun aDiscoveryThatFailedToStartIsStartedAgain() = runTest {
        val nsd = FakeNsd()
        val services = collect(NsdBrowser(nsd).browse(listOf(MdnsServiceType.GOOGLE_CAST)))
        val failed = nsd.discoveries.single().listener
        failed.onStartDiscoveryFailed(MdnsServiceType.GOOGLE_CAST, NsdManager.FAILURE_INTERNAL_ERROR)
        advanceTimeBy(1_900.milliseconds)
        assertEquals(1, nsd.discoveries.size)
        advanceTimeBy(200.milliseconds)
        assertEquals(2, nsd.discoveries.size)
        val restarted = nsd.discoveries[1].listener
        restarted.onServiceFound(service("Kitchen speaker", "_googlecast._tcp"))
        runCurrent()
        assertEquals(listOf("Kitchen speaker"), services.list.map { it.name })

        services.stop()
        runCurrent()
        // Only the running discovery is stopped.
        assertEquals(listOf(restarted), nsd.stopped.toList())
    }

    @Test
    fun aDiscoveryRefusedAtOnceIsTriedAgainLater() = runTest {
        val nsd = FakeNsd(refusesDiscoveries = 1)
        val services = collect(NsdBrowser(nsd).browse(listOf(MdnsServiceType.SAMSUNG_MULTISCREEN)))
        assertTrue(nsd.discoveries.isEmpty())
        advanceTimeBy(2_100.milliseconds)
        assertEquals(listOf(MdnsServiceType.SAMSUNG_MULTISCREEN), nsd.discoveries.map { it.type })
        services.stop()
    }

    /** Android 14 and later: the first update with an IPv4 address resolves the service. */
    @Test
    fun resolvesWithServiceInfoCallbacks() = runTest {
        val nsd = FakeNsd()
        val browser = NsdBrowser(nsd, usesServiceInfoCallback = true)
        val result = async { browser.resolve(MdnsService("Living Room TV", MdnsServiceType.ANDROID_TV_REMOTE), 2.seconds) }
        runCurrent()
        val (info, callback) = nsd.callbacks.single()
        assertEquals("Living Room TV", info.serviceName)
        callback.onServiceUpdated(resolved(listOf("fe80::1"), mapOf("bt" to "02:11:22:33:44:55")))
        runCurrent()
        assertTrue(result.isActive)
        callback.onServiceUpdated(resolved(listOf("fe80::1", "192.168.1.40"), mapOf("bt" to "02:11:22:33:44:55")))
        val resolution = required(result.await(), "a resolution")
        assertEquals("192.168.1.40", resolution.addresses.first())
        assertEquals("02:11:22:33:44:55", resolution.txt["bt"])
        assertEquals(listOf(callback), nsd.unregistered.toList())
    }

    /** No IPv4 address in time: the latest update still carries the TXT record (a Samsung's info URL). */
    @Test
    fun settlesForTheLatestUpdateAtTheTimeout() = runTest {
        val nsd = FakeNsd()
        val browser = NsdBrowser(nsd, usesServiceInfoCallback = true)
        val result = async { browser.resolve(MdnsService("Samsung", MdnsServiceType.SAMSUNG_MULTISCREEN), 2.seconds) }
        runCurrent()
        val callback = nsd.callbacks.single().second
        callback.onServiceUpdated(resolved(listOf("fe80::2"), mapOf("se" to "http://192.168.1.20:8001/api/v2/")))
        advanceTimeBy(2_100.milliseconds)
        val resolution = required(result.await(), "a resolution")
        assertTrue(resolution.addresses.none { IPv4Host.parse(it) != null })
        assertEquals("http://192.168.1.20:8001/api/v2/", resolution.txt["se"])
        assertEquals(listOf(callback), nsd.unregistered.toList())
    }

    @Test
    fun aRefusedRegistrationResolvesNothing() = runTest {
        val nsd = FakeNsd()
        val browser = NsdBrowser(nsd, usesServiceInfoCallback = true)
        val result = async { browser.resolve(MdnsService("TV", MdnsServiceType.ANDROID_TV_REMOTE), 2.seconds) }
        runCurrent()
        nsd.callbacks.single().second.onServiceInfoCallbackRegistrationFailed(NsdManager.FAILURE_INTERNAL_ERROR)
        assertNull(result.await())
        assertEquals(0L, testScheduler.currentTime)
    }

    /** The service record from the browse is the one resolved: it knows the network it came from. */
    @Test
    fun resolvesTheRecordTheBrowseFound() = runTest {
        val nsd = FakeNsd()
        val browser = NsdBrowser(nsd, usesServiceInfoCallback = true)
        val services = collect(browser.browse(listOf(MdnsServiceType.ANDROID_TV_REMOTE)))
        val found = service("Bedroom TV", "_androidtvremote2._tcp.")
        nsd.discoveries.single().listener.onServiceFound(found)
        runCurrent()
        val result = async { browser.resolve(services.list.single(), 1.seconds) }
        runCurrent()
        assertSame(found, nsd.callbacks.single().first)
        result.cancel()
        services.stop()
    }

    /** Before Android 14: one `resolveService` at a time; a second waits for the first to answer. */
    @Test
    fun resolvesOneServiceAtATimeBeforeAndroid14() = runTest {
        val nsd = FakeNsd()
        val browser = NsdBrowser(nsd, usesServiceInfoCallback = false)
        val first = async { browser.resolve(MdnsService("A", MdnsServiceType.GOOGLE_CAST), 2.seconds) }
        val second = async { browser.resolve(MdnsService("B", MdnsServiceType.GOOGLE_CAST), 2.seconds) }
        runCurrent()
        assertEquals(listOf("A"), nsd.resolutions.map { it.first.serviceName })
        nsd.resolutions[0].second.onServiceResolved(legacyResolved("192.168.1.30", mapOf("md" to "Chromecast")))
        runCurrent()
        assertEquals(listOf("A", "B"), nsd.resolutions.map { it.first.serviceName })
        nsd.resolutions[1].second.onResolveFailed(nsd.resolutions[1].first, NsdManager.FAILURE_INTERNAL_ERROR)
        val resolution = required(first.await(), "a resolution")
        assertEquals(listOf("192.168.1.30"), resolution.addresses)
        assertEquals("Chromecast", resolution.txt["md"])
        assertNull(second.await())
    }

    /** A resolution that never answers is given up at its timeout, and the next one may start. */
    @Test
    fun aSilentResolutionTimesOutAndFreesTheTurn() = runTest {
        val nsd = FakeNsd()
        val browser = NsdBrowser(nsd, usesServiceInfoCallback = false)
        val first = async { browser.resolve(MdnsService("A", MdnsServiceType.GOOGLE_CAST), 2.seconds) }
        val second = async { browser.resolve(MdnsService("B", MdnsServiceType.GOOGLE_CAST), 2.seconds) }
        advanceTimeBy(2_100.milliseconds)
        assertNull(first.await())
        assertEquals(listOf("A", "B"), nsd.resolutions.map { it.first.serviceName })
        second.cancel()
    }

    @Test
    fun withoutNsdNothingIsFound() = runTest {
        val browser = NsdBrowser(nsd = null)
        assertTrue(browser.browse(MdnsServiceType.ALL).toList().isEmpty())
        assertNull(browser.resolve(MdnsService("TV", MdnsServiceType.ANDROID_TV_REMOTE), 1.seconds))
    }

    /** What a browse collected so far. */
    private class Collected(val list: MutableList<MdnsService>, val stop: () -> Unit)

    private fun TestScope.collect(flow: kotlinx.coroutines.flow.Flow<MdnsService>): Collected {
        val list = CopyOnWriteArrayList<MdnsService>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { flow.collect { list.add(it) } }
        return Collected(list) { job.cancel() }
    }

    private class Started(val type: String, val listener: NsdManager.DiscoveryListener)

    /** A scripted [NsdManager]: it records every call; the tests answer through the listeners. */
    private class FakeNsd(private var refusesDiscoveries: Int = 0) : NsdPlatform {
        val discoveries = CopyOnWriteArrayList<Started>()
        val stopped = CopyOnWriteArrayList<NsdManager.DiscoveryListener>()
        val resolutions = CopyOnWriteArrayList<Pair<NsdServiceInfo, NsdManager.ResolveListener>>()
        val callbacks = CopyOnWriteArrayList<Pair<NsdServiceInfo, NsdManager.ServiceInfoCallback>>()
        val unregistered = CopyOnWriteArrayList<NsdManager.ServiceInfoCallback>()

        override fun discoverServices(serviceType: String, listener: NsdManager.DiscoveryListener) {
            if (refusesDiscoveries > 0) {
                refusesDiscoveries -= 1
                throw SecurityException("no local network access")
            }
            discoveries.add(Started(serviceType, listener))
        }

        override fun stopServiceDiscovery(listener: NsdManager.DiscoveryListener) {
            stopped.add(listener)
        }

        override fun resolveService(service: NsdServiceInfo, listener: NsdManager.ResolveListener) {
            resolutions.add(service to listener)
        }

        override fun registerServiceInfoCallback(service: NsdServiceInfo, callback: NsdManager.ServiceInfoCallback) {
            callbacks.add(service to callback)
        }

        override fun unregisterServiceInfoCallback(callback: NsdManager.ServiceInfoCallback) {
            unregistered.add(callback)
        }
    }

    private companion object {
        fun service(name: String, type: String) = NsdServiceInfo().apply {
            serviceName = name
            serviceType = type
        }

        fun resolved(addresses: List<String>, txt: Map<String, String>) = NsdServiceInfo().apply {
            hostAddresses = addresses.map { InetAddress.getByName(it) }
            txt.forEach { (key, value) -> setAttribute(key, value) }
        }

        @Suppress("DEPRECATION")
        fun legacyResolved(address: String, txt: Map<String, String>) = NsdServiceInfo().apply {
            host = InetAddress.getByName(address)
            txt.forEach { (key, value) -> setAttribute(key, value) }
        }
    }
}
