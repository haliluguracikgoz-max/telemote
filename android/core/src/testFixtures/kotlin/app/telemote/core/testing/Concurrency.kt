package app.telemote.core.testing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.updateAndGet

/** A counter a test can wait on. Safe to use from any thread. */
class AsyncCounter {
    private val count = MutableStateFlow(0)

    val value: Int get() = count.value

    /** Adds one and returns the new value. */
    fun increment(): Int = count.updateAndGet { it + 1 }

    /** Returns once the counter reaches [target]. */
    suspend fun waitFor(target: Int) {
        count.first { it >= target }
    }
}

/**
 * A wait that the test ends with [resume], or that ends when the waiting coroutine is cancelled.
 * Only the first [resume] counts.
 */
class Suspension {
    private val outcome = CompletableDeferred<Unit>()

    /** Whether [resume] was called. */
    val isResumed: Boolean get() = outcome.isCompleted

    /** Returns once resumed, or throws the failure it was resumed with. */
    suspend fun await() {
        outcome.await()
    }

    /** Ends the wait with [result]; only the first call counts. */
    fun resume(result: Result<Unit> = Result.success(Unit)) {
        result.fold(onSuccess = { outcome.complete(Unit) }, onFailure = { outcome.completeExceptionally(it) })
    }
}
