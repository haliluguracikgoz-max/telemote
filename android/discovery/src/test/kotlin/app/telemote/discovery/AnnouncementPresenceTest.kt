// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/AnnouncementPresenceTests.swift, on virtual time.
package app.telemote.discovery

import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whether a saved TV that does not answer is on ([AnnouncementPresence]). */
@OptIn(ExperimentalCoroutinesApi::class)
class AnnouncementPresenceTest {
    private val lock = FakeMulticastLock()

    @Test
    fun aTvThatAnnouncesItselfIsOn() = runTest {
        assertTrue(answer(Announcement.samsung()))
        // It has a new address now.
        assertTrue(answer(Announcement.samsung(host = "192.168.1.25")))
    }

    @Test
    fun aTvThatSaysGoodbyeIsNotOn() = runTest {
        assertFalse(answer(Announcement.samsung(type = "down")))
    }

    /**
     * The app's own listening time, with a TV that announces itself every 2 s: one announcement may get
     * lost. A TV that is off costs the whole time.
     */
    @Test
    fun itListensLongEnoughForTwoAnnouncements() = runTest {
        val announcements = FakeAnnouncements()
        val presence = presence(announcements)
        val started = testScheduler.timeSource.markNow()
        assertFalse(presence.isAnnouncing(SAVED))
        assertEquals(4_500.milliseconds, started.elapsedNow())
        assertEquals(0, announcements.networks.size)
        assertFalse(lock.isHeld)

        val question = async { presence.isAnnouncing(SAVED) }
        delay(4.seconds)
        assertTrue(lock.isHeld)
        announcements.send(Announcement.samsung())
        assertTrue(question.await())
        assertFalse(lock.isHeld)
        assertEquals(2, lock.timesAcquired)
    }

    /** The announcement of another TV says nothing about this one, not even from its old address. */
    @Test
    fun anotherTvIsNotThisOne() = runTest {
        val announcements = FakeAnnouncements()
        AnnouncingTv(this, Announcement.samsung(uuid = "0000-0001"), announcements)
        assertFalse(presence(announcements).isAnnouncing(SAVED))
        assertTrue(announcements.networks.isEmpty())
    }

    /** Only Samsung TVs are known to announce themselves. */
    @Test
    fun otherBrandsAreNeverHeard() = runTest {
        val announcements = FakeAnnouncements()
        for (tvProtocol in listOf(TVProtocol.LgWebOs, TVProtocol.RokuEcp, TVProtocol.AndroidTvRemote)) {
            val device = TVDevice(tvProtocol = tvProtocol, name = "Den", host = Announcement.TV_HOST)
            assertFalse(presence(announcements).isAnnouncing(device))
        }
        assertEquals(0, announcements.openings)
        assertEquals(0, lock.timesAcquired)
    }

    /** Without the permission, without a network and when the socket does not open: at once. */
    @Test
    fun withoutAListenerTheAnswerIsNo() = runTest {
        val announcements = FakeAnnouncements(failedOpenings = 1)
        val started = testScheduler.timeSource.markNow()
        assertFalse(presence(announcements, permission = TestFlag()).isAnnouncing(SAVED))
        assertFalse(presence(announcements, interfaces = TestInterfaces(emptyList())).isAnnouncing(SAVED))
        assertEquals(0, lock.timesAcquired)
        assertFalse(presence(announcements).isAnnouncing(SAVED))
        assertEquals(0, announcements.openings)
        assertFalse(lock.isHeld)
        assertEquals(Duration.ZERO, started.elapsedNow())
    }

    /** A device without Wi-Fi has no lock to hold, but its network passes everything. */
    @Test
    fun itListensWithoutTheLockToo() = runTest {
        val announcements = FakeAnnouncements()
        AnnouncingTv(this, Announcement.samsung(), announcements)
        assertTrue(presence(announcements, lock = FakeMulticastLock(isAvailable = false)).isAnnouncing(SAVED))
    }

    @Test
    fun cancellingEndsTheListening() = runTest {
        val announcements = FakeAnnouncements()
        val question = async { presence(announcements).isAnnouncing(SAVED) }
        assertTrue(eventually { announcements.networks.isNotEmpty() && lock.isHeld })
        val cancelled = testScheduler.timeSource.markNow()
        question.cancelAndJoin()
        assertEquals(Duration.ZERO, cancelled.elapsedNow())
        assertTrue(announcements.networks.isEmpty())
        assertFalse(lock.isHeld)
    }

    /**
     * The answer about [SAVED] while [announcement] comes every 50 ms. Long before the listening time is
     * over, and nobody listens any more.
     */
    private suspend fun TestScope.answer(announcement: ReceivedDatagram): Boolean {
        val announcements = FakeAnnouncements()
        val tv = AnnouncingTv(this, announcement, announcements)
        val started = testScheduler.timeSource.markNow()
        val isAnnouncing = presence(announcements).isAnnouncing(SAVED)
        assertTrue(started.elapsedNow() < 1.seconds)
        assertTrue(announcements.networks.isEmpty())
        assertFalse(lock.isHeld)
        tv.switchOff()
        return isAnnouncing
    }

    private fun TestScope.presence(
        announcements: FakeAnnouncements,
        interfaces: TestInterfaces = TestInterfaces.small(),
        permission: LocalNetworkPermission = LocalNetworkPermission.ALWAYS_GRANTED,
        lock: FakeMulticastLock = this@AnnouncementPresenceTest.lock,
    ) = AnnouncementPresence(
        interfaces = interfaces,
        permission = permission,
        makeMulticastLock = { lock },
        makeChannel = announcements::open,
        dispatcher = StandardTestDispatcher(testScheduler),
    )

    private companion object {
        val SAVED = TVDevice(
            tvProtocol = TVProtocol.SamsungTizen,
            name = "Den",
            host = Announcement.TV_HOST,
            hardwareIds = setOf(HardwareId.uuid(Announcement.UUID)),
        )
    }
}
