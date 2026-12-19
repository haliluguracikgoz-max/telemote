package app.telemote.core.android

import android.os.SystemClock
import kotlin.time.AbstractLongTimeSource
import kotlin.time.DurationUnit

/**
 * The time since the phone started, deep sleep included (`SystemClock.elapsedRealtimeNanos`), like the
 * `ContinuousClock` of the iOS session manager. `TimeSource.Monotonic` stands still in deep sleep: after
 * an hour in a pocket the [SessionManager][app.telemote.core.SessionManager] would take a connection that
 * is long dead for one it left a few minutes ago.
 *
 * A coroutine `delay` stands still in deep sleep whatever the time source, so it can end long after its
 * time: read this clock again after one.
 */
object BootTimeSource : AbstractLongTimeSource(DurationUnit.NANOSECONDS) {
    override fun read(): Long = SystemClock.elapsedRealtimeNanos()
}
