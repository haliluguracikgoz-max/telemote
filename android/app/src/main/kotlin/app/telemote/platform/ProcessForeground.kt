package app.telemote.platform

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.eventFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map

/**
 * The app coming to the foreground: the first activity started after none was (the iOS scene
 * becoming active). The foreground reconnect hook (spec §1: within 2 seconds) and the launch work
 * hang on it.
 */
object ProcessForeground {
    /**
     * One element each time the app comes to the foreground, and one at once when collection starts
     * while it is there already. Collect it on the main thread.
     */
    fun events(): Flow<Unit> = ProcessLifecycleOwner.get().lifecycle.eventFlow
        .filter { it == Lifecycle.Event.ON_START }
        .map { }
}
