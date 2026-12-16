// Ported from ios/Packages/Discovery/Sources/Discovery/Engine/Concurrency.swift.
package app.telemote.discovery

import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs [operation] and returns its result, or null when it throws or does not finish within
 * [timeout]. Returns at the deadline even if the operation ignores cancellation (it runs detached and
 * is cancelled then); a cancelled caller is cancelled as usual.
 */
internal suspend fun <T : Any> withDeadline(timeout: Duration, operation: suspend () -> T?): T? {
    val context = currentCoroutineContext()
    val work = CoroutineScope(context.minusKey(Job)).async {
        try {
            operation()
        } catch (error: Exception) {
            // A failed or cancelled operation has no result: an expected outcome on a network.
            null
        }
    }
    try {
        return withTimeoutOrNull(timeout) { work.await() }
    } finally {
        work.cancel()
    }
}

/** Runs [body] for every element, at most [maximum] at once, and returns when all are done. */
internal suspend fun <T> forEachConcurrently(elements: List<T>, maximum: Int, body: suspend (T) -> Unit) {
    val permits = Semaphore(maxOf(maximum, 1))
    coroutineScope {
        for (element in elements) {
            permits.acquire()
            launch {
                try {
                    body(element)
                } finally {
                    permits.release()
                }
            }
        }
    }
}
