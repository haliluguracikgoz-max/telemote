// CEO contract (ADR 0005), ported from ios/Packages/RemoteCore/Sources/RemoteCore/Timing.swift.
// Propose changes through the CEO session.
package app.telemote.core

import kotlin.math.max
import kotlin.math.pow
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

/** Reconnect delays: exponential growth with jitter, capped. */
data class ExponentialBackoff(
    val initial: Duration = 250.milliseconds,
    val maximum: Duration = 30.seconds,
    val multiplier: Double = 2.0,
    /** 0..1: each delay is scaled by a random factor in [1 - jitter, 1 + jitter], then capped. */
    val jitter: Double = 0.2,
) {
    /** The delay before attempt [attempt] (1-based). [randomUnit] in 0..1 picks the jitter. */
    fun delay(attempt: Int, randomUnit: Double = Random.nextDouble()): Duration {
        val cap = maximum.toDouble(DurationUnit.SECONDS)
        var seconds = initial.toDouble(DurationUnit.SECONDS) * multiplier.pow(max(0, attempt - 1).toDouble())
        if (!seconds.isFinite() || seconds > cap) {
            seconds = cap
        }
        val clampedJitter = if (jitter.isNaN()) 0.0 else jitter.coerceIn(0.0, 1.0)
        val unit = if (randomUnit.isNaN()) 0.5 else randomUnit.coerceIn(0.0, 1.0)
        seconds *= 1 - clampedJitter + 2 * clampedJitter * unit
        return if (seconds.isNaN()) cap.seconds else seconds.coerceIn(0.0, cap).seconds
    }
}
