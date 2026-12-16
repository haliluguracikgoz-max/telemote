package app.telemote.core.android

import androidx.annotation.MainThread
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.telemote.core.SessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Tells the session manager when the app comes to the foreground and goes to the background, from
 * the process lifecycle ([ProcessLifecycleOwner]): it starts when the first activity starts, and
 * stops, a moment after the last one stops, so a rotation is not a trip to the background. The
 * manager gets the events one at a time, in order; a failure of one never stops the next.
 */
class ProcessLifecycleHook internal constructor(
    scope: CoroutineScope,
    private val onForeground: suspend () -> Unit,
    private val onBackground: suspend () -> Unit,
) : DefaultLifecycleObserver {
    private val events = Channel<Boolean>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (isForeground in events) deliver(isForeground)
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        events.trySend(true)
    }

    override fun onStop(owner: LifecycleOwner) {
        events.trySend(false)
    }

    private suspend fun deliver(isForeground: Boolean) {
        try {
            if (isForeground) onForeground() else onBackground()
        } catch (_: CancellationException) {
            // Only the end of the hook's own scope ends the hook.
            currentCoroutineContext().ensureActive()
        } catch (_: Exception) {
            // That event is over; the next one still goes through.
        }
    }

    companion object {
        /**
         * Wires [manager] to the process lifecycle: call once, from the composition root, on the main
         * thread. [scope] lives as long as the process (the session manager's scope will do).
         */
        @MainThread
        fun attach(
            manager: SessionManager,
            scope: CoroutineScope,
            lifecycle: Lifecycle = ProcessLifecycleOwner.get().lifecycle,
        ): ProcessLifecycleHook {
            val hook = ProcessLifecycleHook(scope, manager::enterForeground, manager::enterBackground)
            lifecycle.addObserver(hook)
            return hook
        }
    }
}
