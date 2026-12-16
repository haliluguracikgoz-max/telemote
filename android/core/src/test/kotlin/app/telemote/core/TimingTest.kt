package app.telemote.core

import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import org.junit.jupiter.api.Test

/** Ported from RemoteCoreTests/TimingTests.swift: exponential backoff. */
class TimingTest {
    private fun seconds(duration: Duration): Double = duration.toDouble(DurationUnit.SECONDS)

    @Test
    fun backoffGrowsAndCaps() {
        val backoff =
            ExponentialBackoff(initial = 250.milliseconds, maximum = 4.seconds, multiplier = 2.0, jitter = 0.0)
        assertEquals(0.25, seconds(backoff.delay(1, randomUnit = 0.5)), 1e-9)
        assertEquals(0.5, seconds(backoff.delay(2, randomUnit = 0.5)), 1e-9)
        assertEquals(4.0, seconds(backoff.delay(5, randomUnit = 0.5)), 1e-9)
        assertEquals(4.0, seconds(backoff.delay(10_000, randomUnit = 0.5)), 1e-9)
    }

    @Test
    fun jitterStaysInsideItsBand() {
        val backoff = ExponentialBackoff(initial = 1.seconds, maximum = 60.seconds, multiplier = 2.0, jitter = 0.2)
        assertEquals(0.8, seconds(backoff.delay(1, randomUnit = 0.0)), 1e-9)
        assertEquals(1.2, seconds(backoff.delay(1, randomUnit = 1.0)), 1e-9)
    }
}
