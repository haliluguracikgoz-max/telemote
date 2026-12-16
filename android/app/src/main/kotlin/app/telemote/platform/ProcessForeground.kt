package app.telemote.platform

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The app in the foreground: from the first activity started after none was (the iOS scene becoming
 * active) until a moment after the last one stopped, so a rotation is no trip to the background. The
 * launch work, the foreground refresh and the discovery scan hang on it; the TV session follows the
 * same lifecycle through core's `ProcessLifecycleHook`.
 */
object ProcessForeground {
    /**
     * True while the app is in the foreground, false while it is not: the current value at once, then
     * each change. Collect it on the main thread.
     */
    fun isInForeground(): Flow<Boolean> = ProcessLifecycleOwner.get().lifecycle.currentStateFlow
        .map { it.isAtLeast(Lifecycle.State.STARTED) }
        .distinctUntilChanged()
}
