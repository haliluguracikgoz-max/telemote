// Ported from the "Concurrency helpers" suite of ios/Packages/Discovery/Tests/DiscoveryTests/PlatformTests.swift.
package app.telemote.discovery

import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.suspendCoroutine
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConcurrencyTest {
    @Test
    fun returnsTheValueInTime() = runTest {
        assertEquals(42, withDeadline(5.seconds) { 42 })
    }

    @Test
    fun aThrowingOperationGivesNull() = runTest {
        assertNull(withDeadline<Int>(5.seconds) { throw CancellationException("gone") })
        assertNull(withDeadline<Int>(5.seconds) { throw IllegalStateException("broken") })
    }

    /** The deadline holds even for work that never checks for cancellation. */
    @Test
    fun returnsAtTheDeadlineForUncancellableWork() = runTest {
        val value = withDeadline(100.milliseconds) {
            // Never resumes and ignores cancellation, like a callback that never comes.
            suspendCoroutine<Int> { }
        }
        assertNull(value)
        assertEquals(100L, testScheduler.currentTime)
    }

    @Test
    fun returnsAtOnceWhenTheCallerIsCancelled() = runTest {
        val caller = async {
            withDeadline(30.seconds) {
                delay(30.seconds)
                1
            }
        }
        delay(50.milliseconds)
        caller.cancel()
        caller.join()
        assertTrue(caller.isCancelled)
        assertTrue(testScheduler.currentTime < 5_000L)
    }

    @Test
    fun runsEveryElementWithinTheLimit() = runTest {
        var running = 0
        var peak = 0
        val finished = ArrayList<Int>()
        forEachConcurrently((0 until 40).toList(), maximum = 4) { element ->
            running += 1
            peak = maxOf(peak, running)
            finished += element
            delay(5.milliseconds)
            running -= 1
        }
        assertEquals((0 until 40).toList(), finished.sorted())
        assertTrue(peak in 1..4)
        assertEquals(0, running)
    }
}
