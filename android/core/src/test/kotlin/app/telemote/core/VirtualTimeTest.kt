package app.telemote.core

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * The twin of RemoteCoreTests/ClockTests.swift. iOS tests its own ManualClock and StateBroadcaster;
 * Android uses the coroutine test scheduler and StateFlow instead. These tests pin down what the
 * session tests rely on: the session manager's serial dispatcher runs on virtual time, time marks
 * follow it, and every subscriber of the state starts with the current value. Unlike
 * StateBroadcaster, StateFlow keeps only the newest value: a subscriber that falls behind skips the
 * states in between, so tests that need every state collect on an unconfined dispatcher.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VirtualTimeTest {
    @Test
    fun aDelayOnTheSerialDispatcherEndsOnlyAtItsDeadline() = runTest {
        val manager = SessionHarness(this).makeManager()
        var woke = false
        manager.scope.launch {
            delay(5.seconds)
            woke = true
        }
        advance(4.seconds)
        assertFalse(woke)
        advance(1.seconds)
        assertTrue(woke)
        assertEquals(5_000L, testScheduler.currentTime)
    }

    @Test
    fun delaysEndInDeadlineOrder() = runTest {
        val manager = SessionHarness(this).makeManager()
        val order = mutableListOf<Int>()
        manager.scope.launch {
            delay(2.seconds)
            order += 2
        }
        manager.scope.launch {
            delay(1.seconds)
            order += 1
        }
        advance(1.seconds)
        assertEquals(listOf(1), order)
        advance(1.seconds)
        assertEquals(listOf(1, 2), order)
    }

    @Test
    fun cancellingADelayEndsItAtOnce() = runTest {
        val manager = SessionHarness(this).makeManager()
        val job = manager.scope.launch { delay(1.seconds) }
        runCurrent()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(0L, testScheduler.currentTime)
    }

    /** Stopwatch on iOS: a mark measures virtual time, and a skewed source adds a frozen process's gap. */
    @Test
    fun marksFollowVirtualTime() = runTest {
        val mark = testScheduler.timeSource.markNow()
        advance(1_500.milliseconds)
        assertEquals(1_500.milliseconds, mark.elapsedNow())

        val skewed = SkewedTimeSource(testScheduler)
        val skewedMark = skewed.markNow()
        advance(1.seconds)
        skewed.skew = 10.minutes
        assertEquals(10.minutes + 1.seconds, skewedMark.elapsedNow())
        assertEquals(2_500.milliseconds, mark.elapsedNow())
    }

    @Test
    fun everySubscriberStartsWithTheCurrentState() = runTest {
        val (manager, _) = SessionHarness(this).connected()
        val first = manager.state.first()
        val second = manager.state.first()
        assertTrue(first.isConnected)
        assertEquals(first, second)
        assertEquals(manager.state.value, first)
    }
}
