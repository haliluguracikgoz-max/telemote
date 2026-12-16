package app.telemote.entitlements

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Port of the iOS suite `FreeTimeLeftTests` (in AccessCacheTests.swift): the free time the banner shows. */
class FreeTimeLeftTest {
    @Test
    fun shownValue() {
        // The iOS test's arguments: the time remaining and the value shown for it.
        val cases: List<Pair<Duration, FreeTimeLeft>> = listOf(
            86_400.seconds to FreeTimeLeft.Hours(24),
            86_399.seconds to FreeTimeLeft.Hours(23),
            7_200.seconds to FreeTimeLeft.Hours(2),
            7_199.seconds to FreeTimeLeft.Hours(1),
            3_600.seconds to FreeTimeLeft.Hours(1),
            3_599.5.seconds to FreeTimeLeft.Hours(1),
            3_540.seconds to FreeTimeLeft.Minutes(59),
            61.seconds to FreeTimeLeft.Minutes(2),
            60.seconds to FreeTimeLeft.Minutes(1),
            0.5.seconds to FreeTimeLeft.Minutes(1),
        )
        for ((remaining, shown) in cases) {
            assertEquals("remaining $remaining", shown, FreeTimeLeft.of(remaining))
        }
    }

    @Test
    fun noTimeLeft() {
        assertNull(FreeTimeLeft.of(Duration.ZERO))
        assertNull(FreeTimeLeft.of(-(5.seconds)))
        // iOS also checks NaN, which a Kotlin Duration cannot hold; the infinite durations take its place.
        assertNull(FreeTimeLeft.of(Duration.INFINITE))
        assertNull(FreeTimeLeft.of(-Duration.INFINITE))
        assertNull(FreeTimeLeft.timeUntilChange(Duration.ZERO))
    }

    @Test
    fun nextChangeIsJustPastTheBoundary() {
        // Durations are exact, so the tolerances of the iOS test (seconds as doubles) are not needed.
        // 24 hours: "24 hours" turns into "23 hours" right away.
        assertEquals(1.milliseconds, FreeTimeLeft.timeUntilChange(86_400.seconds))
        // 23 h 30 min: "23 hours" until 23 hours remain.
        assertEquals(1_800.seconds + 1.milliseconds, FreeTimeLeft.timeUntilChange(84_600.seconds))
        // 1 h 30 min: "1 hour" until 59 minutes remain.
        assertEquals(1_860.seconds + 1.milliseconds, FreeTimeLeft.timeUntilChange(5_400.seconds))
        // 90 s: "2 minutes" until one minute remains.
        assertEquals(30.seconds + 1.milliseconds, FreeTimeLeft.timeUntilChange(90.seconds))
        // 30 s: "1 minute" until the end.
        assertEquals(30.seconds + 1.milliseconds, FreeTimeLeft.timeUntilChange(30.seconds))
    }
}
