package app.telemote.entitlements

import android.os.SystemClock
import java.time.Clock
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlinx.coroutines.delay

/**
 * The clocks the access service reads and waits on. The app passes [SystemAccessClock]; tests pass a
 * manual clock.
 */
interface AccessClock {
    /** The device's clocks now. */
    fun reading(): ClockReading

    /** Suspends for [duration]. Cancellable. */
    suspend fun sleep(duration: Duration)
}

/**
 * The device's clocks for [AccessService]: the wall clock, and the time since boot including deep sleep
 * (`SystemClock.elapsedRealtimeNanos`). The access service measures elapsed time with the second one, so
 * setting the wall clock back does not extend the free window, and the window keeps running while the
 * phone sleeps.
 *
 * [sleep] uses the coroutine delay, which does not count deep sleep: the app calls
 * `AccessService.refresh()` when it returns to the foreground, which evaluates again and schedules the
 * next change from the clocks above.
 */
class SystemAccessClock(private val wallClock: Clock = Clock.systemUTC()) : AccessClock {
    override fun reading(): ClockReading =
        ClockReading(wallTime = Instant.now(wallClock), uptime = SystemClock.elapsedRealtimeNanos().nanoseconds)

    override suspend fun sleep(duration: Duration) {
        delay(duration)
    }
}
