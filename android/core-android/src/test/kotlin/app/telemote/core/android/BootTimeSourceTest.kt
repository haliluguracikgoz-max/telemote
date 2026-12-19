package app.telemote.core.android

import android.os.SystemClock
import app.telemote.core.SessionManager
import app.telemote.core.testing.FakeFactory
import app.telemote.core.testing.FakeKillSwitches
import app.telemote.core.testing.FakeTVController
import java.time.Duration as JavaDuration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowSystemClock

/** The clock of the session manager, on a phone that sleeps when the test says so. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BootTimeSourceTest {
    @Test
    fun theTimeGoesOnWhileThePhoneSleeps() {
        val uptime = SystemClock.uptimeMillis()
        val mark = BootTimeSource.markNow()
        ShadowSystemClock.simulateDeepSleep(JavaDuration.ofHours(1))
        assertEquals(1.hours, mark.elapsedNow())
        // The clock of every delay stood still meanwhile.
        assertEquals(uptime, SystemClock.uptimeMillis())
        ShadowSystemClock.advanceBy(JavaDuration.ofSeconds(90))
        assertEquals(1.hours + 90.seconds, mark.elapsedNow())
        assertTrue(BootTimeSource.markNow() > mark)
    }

    /** The phone slept in a pocket: no timer ran, so only this clock tells that the connection is old. */
    @Test
    fun aSessionStartsOverAfterALongSleep() = runTest {
        val fake = FakeTVController(sampleDevice())
        val factory = FakeFactory()
        factory.register(fake)
        val manager = SessionManager(factory, FakeKillSwitches(), backgroundScope, timeSource = BootTimeSource)
        manager.connect(fake.device)
        manager.enterBackground()
        ShadowSystemClock.simulateDeepSleep(JavaDuration.ofHours(1))
        manager.enterForeground()
        runCurrent()
        assertTrue(manager.state.value.isConnected)
        assertEquals(2, fake.connects.value)
        assertEquals(0L, testScheduler.currentTime)
    }
}
