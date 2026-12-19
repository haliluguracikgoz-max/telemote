package app.telemote.discovery

import android.app.Application
import android.net.wifi.WifiManager
import app.telemote.core.TVDevice
import app.telemote.core.TVPresence
import app.telemote.core.TVProtocol
import app.telemote.transport.TransportError
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.FakeStreamConnector
import app.telemote.transport.testing.FakeWebSocketConnector
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The Wi-Fi multicast lock, the local network permission and what the app builds, on Robolectric. */
@RunWith(RobolectricTestRunner::class)
class AndroidPlatformTest {
    private val application: Application = RuntimeEnvironment.getApplication()

    @Test
    fun theMulticastLockIsHeldFromAcquireToRelease() {
        val lock = WifiMulticastLock(application)
        assertFalse(lock.isHeld)
        assertTrue(lock.acquire())
        assertTrue(lock.isHeld)
        // Not reference counted: one release lets it go, and more are harmless.
        assertTrue(lock.acquire())
        lock.release()
        assertFalse(lock.isHeld)
        lock.release()
        assertFalse(lock.isHeld)
    }

    @Test
    fun withoutWiFiNoLockIsHeld() {
        val lock = WifiMulticastLock(wifi = null)
        assertFalse(lock.acquire())
        assertFalse(lock.isHeld)
        lock.release()
    }

    @Test
    fun theWiFiServiceMakesTheLock() {
        val wifi = application.getSystemService(WifiManager::class.java)
        val lock = WifiMulticastLock(wifi)
        assertTrue(lock.acquire())
        lock.release()
    }

    @Test
    fun android16NeedsNoPermission() {
        assertTrue(AndroidLocalNetworkPermission(application, sdkInt = 36).isGranted())
    }

    @Test
    fun android17NeedsTheRuntimePermission() {
        val permission = AndroidLocalNetworkPermission(application, sdkInt = 37)
        assertFalse(permission.isGranted())
        shadowOf(application).grantPermissions(ACCESS_LOCAL_NETWORK)
        assertTrue(permission.isGranted())
        shadowOf(application).denyPermissions(ACCESS_LOCAL_NETWORK)
        assertFalse(permission.isGranted())
    }

    /** The service the app builds refuses a bad address before touching the network. */
    @Test
    fun theLiveServiceIsWired() = runTest {
        val http = FakeHttpClient { throw TransportError.ConnectionFailed }
        val service = LocalNetworkDiscovery.live(
            context = application,
            http = http,
            webSockets = FakeWebSocketConnector(failingWith = TransportError.ConnectionFailed),
            streams = FakeStreamConnector(failingWith = TransportError.ConnectionFailed),
        )
        assertEquals(IdentificationResult.Refused(ManualAddressError.NotLocal), service.identify("8.8.8.8"))
        assertTrue(http.requests.isEmpty())
    }

    /** The presence that the app builds. Only Samsung TVs announce themselves, so it listens for no other. */
    @Test
    fun theLivePresenceIsWired() = runTest {
        val presence: TVPresence = AnnouncementPresence.live(application)
        assertFalse(presence.isAnnouncing(TVDevice(tvProtocol = TVProtocol.RokuEcp, name = "Den", host = "192.168.1.20")))
    }

    private companion object {
        const val ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
