@file:UseSerializers(InstantSecondsSerializer::class, DurationSecondsSerializer::class)

package app.telemote.entitlements

import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/** The device's clocks at one instant. */
data class ClockReading(
    /** Wall-clock time. The user can change it at any moment. */
    val wallTime: Instant,
    /**
     * Time since the device booted, deep sleep included (`SystemClock.elapsedRealtimeNanos`). It never
     * jumps when the wall clock changes and restarts from zero at boot.
     */
    val uptime: Duration,
)

/**
 * Estimates the server's current time from the last backend response, so that changing the device
 * clock does not extend the free window (ADR 0002 §4).
 *
 * Three estimates are combined and the latest wins:
 * 1. the server time at the last sync plus the uptime elapsed since then (exact while the device has
 *    not rebooted, whatever the wall clock does),
 * 2. the device wall clock plus the offset measured at the last sync (right after a reboot when the
 *    clock was not changed),
 * 3. the latest server time this device has already seen or estimated, so time never runs backwards.
 *
 * None of them can run ahead of the real server time unless the user moves the clock forward, which
 * only shortens the window until the next sync corrects it.
 */
@Serializable
data class ServerClock(
    /** Server time at the last sync. */
    val syncServerTime: Instant? = null,
    /** Device wall clock at the last sync. */
    val syncWallTime: Instant? = null,
    /** Device uptime at the last sync; null when the sample was too old to anchor it. */
    val syncUptime: Duration? = null,
    /** The latest server time this device has seen or estimated. */
    val latestServerTime: Instant? = null,
) {
    /** True once a backend response has been recorded. */
    val hasSynced: Boolean get() = syncServerTime != null

    /**
     * This clock with a backend response recorded. [reading] is the device clock now;
     * `sample.receivedAt` is when the response arrived, usually a moment earlier. A sample older than the
     * last recorded one is ignored.
     */
    fun recording(sample: ServerTimeSample, reading: ClockReading): ServerClock {
        if (syncServerTime != null && sample.serverTime < syncServerTime) {
            return this
        }
        val age = reading.wallTime.durationSince(sample.receivedAt)
        val anchoredUptime = reading.uptime - age
        val isFresh = !age.isNegative() && age <= MAXIMUM_SAMPLE_AGE && !anchoredUptime.isNegative()
        val latest = when {
            // The server is the authority: a fresh sync also discards an estimate that a wall clock set
            // ahead had pushed too far.
            isFresh -> sample.serverTime + age
            // An old sample says nothing about now; keep the later estimate.
            latestServerTime != null && latestServerTime > sample.serverTime -> latestServerTime
            else -> sample.serverTime
        }
        return ServerClock(
            syncServerTime = sample.serverTime,
            syncWallTime = sample.receivedAt,
            syncUptime = if (isFresh) anchoredUptime else null,
            latestServerTime = latest,
        )
    }

    /**
     * The estimated server time at [reading]. Before any sync it is the device wall clock (or the latest
     * server time seen, if that is later).
     */
    fun now(reading: ClockReading): Instant {
        var estimate = if (syncServerTime != null && syncWallTime != null) {
            reading.wallTime + syncServerTime.durationSince(syncWallTime)
        } else {
            reading.wallTime
        }
        if (syncServerTime != null && syncUptime != null && reading.uptime >= syncUptime) {
            estimate = maxOf(estimate, syncServerTime + (reading.uptime - syncUptime))
        }
        if (latestServerTime != null) {
            estimate = maxOf(estimate, latestServerTime)
        }
        return estimate
    }

    /** This clock with [now] at [reading] remembered as the latest server time seen. */
    fun advanced(reading: ClockReading): ServerClock = copy(latestServerTime = now(reading))

    companion object {
        /** A sample older than this when it is recorded only updates the offset, not the uptime anchor. */
        val MAXIMUM_SAMPLE_AGE: Duration = 300.seconds
    }
}
