package app.telemote.approot

import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs [block]; null when it throws, except a cancellation, which goes on. For work whose failure the
 * screen already shows (the session state says why a TV did not connect) or that may fail without
 * harm (marking a TV as used last).
 */
internal inline fun <T> orNullOnFailure(block: () -> T): T? = try {
    block()
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (_: Exception) {
    null
}
