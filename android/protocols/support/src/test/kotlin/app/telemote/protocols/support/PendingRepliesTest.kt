package app.telemote.protocols.support

import app.telemote.core.TVError
import app.telemote.transport.TransportError
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test

/** Ported from the "Pending replies" suite of ProtocolSupportTests/ConnectionHelperTests.swift. */
@OptIn(ExperimentalCoroutinesApi::class)
class PendingRepliesTest {
    @Test
    fun aReplyThatArrivesDuringSendIsNotLost() = runTest {
        val replies = PendingReplies<String, Int>(backgroundScope, testScheduler.timeSource)
        val value = replies.request("1", timeout = 5.seconds) { replies.resolve("1", 42) }
        assertEquals(42, value)
        assertEquals(0, replies.pendingCount)
    }

    @Test
    fun laterRepliesReachTheWaiter() = runTest {
        val replies = PendingReplies<String, String>(backgroundScope, testScheduler.timeSource)
        val outcome = attempt { replies.request("abc", timeout = 30.seconds) {} }
        runCurrent()
        assertEquals(1, replies.pendingCount)
        assertTrue(replies.resolve("abc", "ok"))
        assertEquals("ok", outcome.await().getOrThrow())
        assertFalse(replies.resolve("abc", "late"))
    }

    @Test
    fun requestsTimeOut() = runTest {
        val replies = PendingReplies<Int, Int>(backgroundScope, testScheduler.timeSource)
        val outcome = attempt { replies.request(7, timeout = 10.seconds) {} }
        testScheduler.advanceTimeBy(10.seconds)
        runCurrent()
        assertEquals(TVError.TimedOut, outcome.await().exceptionOrNull())
        assertEquals(0, replies.pendingCount)
    }

    @Test
    fun failAllFailsEveryWaiter() = runTest {
        val replies = PendingReplies<Int, Int>(backgroundScope, testScheduler.timeSource)
        val first = attempt { replies.request(1, timeout = 60.seconds) {} }
        val second = attempt { replies.request(2, timeout = 60.seconds) {} }
        runCurrent()
        assertEquals(2, replies.pendingCount)
        replies.failAll(TVError.Unreachable)
        assertEquals(TVError.Unreachable, first.await().exceptionOrNull())
        assertEquals(TVError.Unreachable, second.await().exceptionOrNull())
        assertEquals(0, replies.pendingCount)
    }

    @Test
    fun aFailedSendDiscardsTheRequest() = runTest {
        val replies = PendingReplies<Int, Int>(backgroundScope, testScheduler.timeSource)
        val outcome = attempt { replies.request(1, timeout = 5.seconds) { throw TransportError.ConnectionRefused } }
        assertEquals(TVError.ConnectionRefused, outcome.await().exceptionOrNull())
        assertEquals(0, replies.pendingCount)
        assertFalse(replies.resolve(1, 1))
    }

    @Test
    fun aSendThatNeverReturnsTimesOutAtTheLimit() = runTest {
        val replies = PendingReplies<Int, Int>(backgroundScope, testScheduler.timeSource)
        // It ignores cancellation: only the test lets it return.
        val release = CompletableDeferred<Unit>()
        val outcome = attempt {
            replies.request(1, timeout = 10.seconds) { withContext(NonCancellable) { release.await() } }
        }
        runCurrent()
        testScheduler.advanceTimeBy(10.seconds - 1.milliseconds)
        runCurrent()
        assertFalse(outcome.isCompleted)
        testScheduler.advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(TVError.TimedOut, outcome.await().exceptionOrNull())
        assertEquals(0, replies.pendingCount)
        // The send that returns late changes nothing.
        release.complete(Unit)
        runCurrent()
        assertFalse(replies.resolve(1, 1))
        assertEquals(0, replies.pendingCount)
    }

    @Test
    fun aReplyDuringTheSendIsKeptUntilItReturns() = runTest {
        val replies = PendingReplies<Int, Int>(backgroundScope, testScheduler.timeSource)
        val release = CompletableDeferred<Unit>()
        val outcome = attempt {
            replies.request(1, timeout = 10.seconds) {
                replies.resolve(1, 42)
                release.await()
            }
        }
        runCurrent()
        // Nine seconds in, the send returns: the reply that came during it is the answer.
        testScheduler.advanceTimeBy(9.seconds)
        runCurrent()
        assertFalse(outcome.isCompleted)
        release.complete(Unit)
        assertEquals(42, outcome.await().getOrThrow())
        assertEquals(0, replies.pendingCount)
    }

    /**
     * LG decides in its send whether a prompt may be shown at all: that error must win over the
     * TV's answer that came in the meantime.
     */
    @Test
    fun aSendErrorWinsOverAnEarlierReply() = runTest {
        val replies = PendingReplies<Int, Int>(backgroundScope, testScheduler.timeSource)
        val outcome = attempt {
            replies.request(1, timeout = 5.seconds) {
                replies.resolve(1, 42)
                throw TVError.PairingRequired
            }
        }
        assertEquals(TVError.PairingRequired, outcome.await().exceptionOrNull())
        assertEquals(0, replies.pendingCount)
    }

    @Test
    fun aSendThatFailsLaterEndsTheRequestAtOnce() = runTest {
        val replies = PendingReplies<Int, Int>(backgroundScope, testScheduler.timeSource)
        val failure = CompletableDeferred<Unit>()
        val outcome = attempt {
            replies.request(1, timeout = 10.seconds) {
                failure.await()
                throw TransportError.Closed
            }
        }
        runCurrent()
        failure.complete(Unit)
        runCurrent()
        assertEquals(TVError.Unreachable, outcome.await().exceptionOrNull())
        assertEquals(0, replies.pendingCount)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun failuresEndARequestWhoseSendHangs() = runTest {
        val replies = PendingReplies<Int, Int>(backgroundScope, testScheduler.timeSource)
        val release = CompletableDeferred<Unit>()
        var sends = 0
        val hangingSend: suspend () -> Unit = {
            sends += 1
            withContext(NonCancellable) { release.await() }
        }
        val first = attempt { replies.request(1, timeout = 10.seconds, send = hangingSend) }
        val second = attempt { replies.request(2, timeout = 10.seconds, send = hangingSend) }
        runCurrent()
        assertEquals(2, sends)
        assertTrue(replies.fail(1, TVError.Unauthorized))
        assertEquals(TVError.Unauthorized, first.await().exceptionOrNull())
        // The socket closed: the receive loop fails every waiter.
        replies.failAll(TVError.Unreachable)
        assertEquals(TVError.Unreachable, second.await().exceptionOrNull())
        assertEquals(0, replies.pendingCount)
        release.complete(Unit)
    }

    @Test
    fun eventsReachEveryWaiter() = runTest {
        val replies = PendingReplies<String, Int>(backgroundScope, testScheduler.timeSource)
        val first = attempt { replies.next("ms.channel.connect", timeout = 30.seconds) }
        val second = attempt { replies.next("ms.channel.connect", timeout = 30.seconds) }
        runCurrent()
        assertEquals(2, replies.pendingCount)
        assertFalse(replies.fail("other", TVError.Unauthorized))
        assertTrue(replies.resolve("ms.channel.connect", 1))
        assertEquals(1, first.await().getOrThrow())
        assertEquals(1, second.await().getOrThrow())
    }

    /** Kotlin cancellation stays a CancellationException (iOS throws `TVError.cancelled` here). */
    @Test
    fun cancellingTheCallerEndsTheWait() = runTest {
        val replies = PendingReplies<Int, Int>(backgroundScope, testScheduler.timeSource)
        var sendCancelled = false
        val caller = launch {
            replies.request(3, timeout = 60.seconds) {
                try {
                    CompletableDeferred<Unit>().await()
                } finally {
                    sendCancelled = true
                }
            }
        }
        runCurrent()
        assertEquals(1, replies.pendingCount)
        caller.cancel()
        runCurrent()
        assertTrue(caller.isCancelled)
        assertTrue(sendCancelled)
        assertEquals(0, replies.pendingCount)
    }

    @Test
    fun aCallerCancelledBeforehandNeverSends() = runTest {
        val replies = PendingReplies<Int, Int>(backgroundScope, testScheduler.timeSource)
        var sent = false
        val caller = launch {
            cancel()
            replies.request(4, timeout = 60.seconds) { sent = true }
        }
        caller.join()
        assertTrue(caller.isCancelled)
        assertFalse(sent)
        assertEquals(0, replies.pendingCount)
    }

    /** Runs [block] in its own coroutine; its outcome, success or failure, is the result. */
    private fun <T> TestScope.attempt(block: suspend () -> T): Deferred<Result<T>> = async {
        try {
            Result.success(block())
        } catch (error: TVError) {
            Result.failure(error)
        }
    }
}
