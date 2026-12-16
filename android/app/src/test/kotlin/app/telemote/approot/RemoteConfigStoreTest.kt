package app.telemote.approot

import app.telemote.backend.RemoteConfig
import app.telemote.backend.RemoteConfigSnapshot
import app.telemote.core.TVProtocol
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cached remote configuration, driven by the real BackendClient against a local server. A port
 * of the iOS `RemoteConfigStoreTests`.
 */
class RemoteConfigStoreTest {
    private val directory: File = Files.createTempDirectory("RemoteConfigStoreTest").toFile()
    private val cache = File(directory, "remote-config.json")
    private val servers = mutableListOf<StubBackend>()

    @After
    fun tearDown() {
        servers.forEach(StubBackend::close)
        directory.deleteRecursively()
    }

    @Test
    fun startsWithNothingSwitchedOff() = runTest {
        val store = RemoteConfigStore(file = null)
        assertNull(store.current.value)
        for (tvProtocol in TVProtocol.entries) {
            assertFalse(store.isDisabled(tvProtocol))
        }
    }

    @Test
    fun appliesKillSwitchesAndKeepsThemForTheNextLaunch() = runTest {
        val backend = server(killSwitches = setOf("samsung")).client()

        val store = RemoteConfigStore(cache)
        assertTrue(store.refresh { backend.remoteConfig(it) })
        assertTrue(store.isDisabled(TVProtocol.SamsungTizen))
        assertFalse(store.isDisabled(TVProtocol.LgWebOs))
        assertEquals(24, store.current.value?.config?.freeWindowHours)

        val nextLaunch = RemoteConfigStore(cache)
        nextLaunch.load()
        assertTrue(nextLaunch.isDisabledNow(TVProtocol.SamsungTizen))
        assertEquals(store.current.value?.etag, nextLaunch.current.value?.etag)
    }

    @Test
    fun theFreeWindowNoticeShows24HoursUntilTheServerSendsAWindow() = runTest {
        val store = RemoteConfigStore(file = null)
        assertEquals(24, store.freeWindowHours)

        store.refresh { RemoteConfigSnapshot(RemoteConfig(), etag = null) }
        assertEquals(24, store.freeWindowHours)
    }

    @Test
    fun theFreeWindowNoticeFollowsTheServersWindow() = runTest {
        val store = RemoteConfigStore(file = null)
        store.refresh { RemoteConfigSnapshot(RemoteConfig(freeWindowHours = 48), etag = null) }
        assertEquals(48, store.freeWindowHours)

        // No free window: the notice hides itself.
        store.refresh { RemoteConfigSnapshot(RemoteConfig(freeWindowHours = 0), etag = null) }
        assertEquals(0, store.freeWindowHours)
    }

    @Test
    fun needsNoUpdateBeforeTheFirstDocument() {
        assertFalse(RemoteConfigStore(file = null).requiresUpdate("0.1.0"))
    }

    @Test
    fun comparesTheMinimumVersionNumerically() = runTest {
        val cases = listOf(
            Triple("1.2.0", "1.1.9", true),
            Triple("1.2.0", "1.2", false),
            Triple("1.2.0", "1.10.0", false),
            Triple("1.10", "1.9.5", true),
            Triple("2", "1.99.99", true),
            Triple("not a version", "0.1.0", false),
            Triple("1.0.0", "1.0.0-beta", false),
        )
        for ((minimum, appVersion, requiresUpdate) in cases) {
            val store = RemoteConfigStore(file = null)
            store.refresh { RemoteConfigSnapshot(RemoteConfig(minimumAppVersion = minimum), etag = null) }
            assertEquals("$minimum vs $appVersion", requiresUpdate, store.requiresUpdate(appVersion))
        }
    }

    @Test
    fun neverSwitchesOffTheDemoTV() = runTest {
        val store = RemoteConfigStore(file = null)
        store.refresh {
            RemoteConfigSnapshot(RemoteConfig(killSwitches = mapOf("demo" to true, "roku" to true)), etag = null)
        }
        assertTrue(store.isDisabledNow(TVProtocol.RokuEcp))
        assertFalse(store.isDisabledNow(TVProtocol.Demo))
    }

    @Test
    fun revalidatesWithTheCachedETag() = runTest {
        val server = server(killSwitches = setOf("roku"))
        val backend = server.client()
        val store = RemoteConfigStore(file = null)
        store.refresh { backend.remoteConfig(it) }
        val first = checkNotNull(store.current.value)

        assertTrue(store.refresh { backend.remoteConfig(it) })
        assertEquals(first.etag, server.requests.last().headers["If-None-Match"])
        assertEquals(first, store.current.value)
    }

    @Test
    fun keepsTheCachedDocumentWhenOffline() = runTest {
        val store = RemoteConfigStore(cache)
        val online = server(killSwitches = setOf("lg"))
        store.refresh { online.client().remoteConfig(it) }

        val offline = online.client()
        online.close()
        assertFalse(store.refresh { offline.remoteConfig(it) })
        assertTrue(store.isDisabledNow(TVProtocol.LgWebOs))

        val nextLaunch = RemoteConfigStore(cache)
        nextLaunch.load()
        assertTrue(nextLaunch.isDisabledNow(TVProtocol.LgWebOs))
    }

    @Test
    fun ignoresAnUnreadableCache() = runTest {
        cache.writeText("not json")
        val store = RemoteConfigStore(cache)
        store.load()
        assertNull(store.current.value)
        assertFalse(store.isDisabledNow(TVProtocol.SamsungTizen))
    }

    private fun server(killSwitches: Set<String>): StubBackend =
        StubBackend(StubBackend.config(killSwitches = killSwitches)).also(servers::add)
}
