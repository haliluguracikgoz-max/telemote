package app.telemote.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * How a held key repeats on a TV without native press-and-hold ([ControllerState.holdableKeys]).
 * Only keys whose [RemoteKey.repeatsWhileHeld] is true repeat.
 */
data class KeyRepeatTiming(
    /** Pause between the first tap and the first repeat. */
    val initialDelay: Duration = 400.milliseconds,
    /** Pause between repeats. */
    val interval: Duration = 120.milliseconds,
    /**
     * Repeating stops after this long even without a release, so a lost touch-up cannot keep raising
     * the volume.
     */
    val maximumHold: Duration = 30.seconds,
)

/**
 * Runs one session's commands strictly in the order they arrive, one at a time, and turns held keys
 * into native press-and-hold or repeated taps. Safe to call from any coroutine.
 *
 * The tap path runs in the caller's coroutine: a fair lock for the turn and the controller's
 * `perform`, with no extra coroutine, queue or channel in between, so a tap reaches the adapter's
 * socket write well inside the 30 ms budget. Repeats run in [scope], whose dispatcher also gives
 * their timing (virtual time in tests).
 */
class CommandEngine internal constructor(
    private val controller: TVController,
    private val gate: ConnectionGate,
    private val scope: CoroutineScope,
    private val timeSource: TimeSource,
    private val timing: KeyRepeatTiming,
    private val gracePeriod: Duration,
) {
    /**
     * An engine for a controller that is already connected (for example a widget's short-lived
     * connection). Commands go straight to the controller; repeats run in [scope].
     */
    constructor(
        controller: TVController,
        scope: CoroutineScope,
        timeSource: TimeSource = TimeSource.Monotonic,
        keyRepeat: KeyRepeatTiming = KeyRepeatTiming(),
    ) : this(controller, ConnectionGate(ConnectionGate.Status.Open), scope, timeSource, keyRepeat, Duration.ZERO)

    private class Hold(val id: Int, val isNative: Boolean) {
        var job: Job? = null
        var failure: TVError? = null
    }

    private val turns = Mutex()
    private val lock = Any()

    @Volatile
    private var holdableKeys: Set<RemoteKey> = emptySet()
    private val holds = HashMap<RemoteKey, Hold>()
    private var nextHoldId = 0
    private var waiting = 0

    /** The keys the TV holds natively ([ControllerState.holdableKeys]). Others repeat by taps. */
    fun setHoldableKeys(keys: Set<RemoteKey>) {
        holdableKeys = keys
    }

    /**
     * Sends [command] after every command accepted before it. Failures come back as [TVError]; the
     * caller's own cancellation as a [CancellationException].
     */
    suspend fun send(command: Command) {
        // A command may wait for a reconnect up to the grace period from now. Time it only when it
        // may wait at all, so the common tap path does no extra work.
        val waitingSince = if (turns.isLocked || !gate.isOpen) timeSource.markNow() else null
        takeTurn { write(command, waitingSince) }
    }

    /**
     * Starts pressing [key]: [KeyAction.Down] on a TV that holds it natively; otherwise one tap now
     * and, for keys that repeat while held, more taps (after the initial delay, every interval) until
     * [keyUp]. Throws when the first write fails.
     */
    suspend fun keyDown(key: RemoteKey) {
        val stale = synchronized(lock) { holds.remove(key) }
        if (stale != null) {
            endStaleHold(key, stale)
        }
        val isNative = key in holdableKeys
        if (!isNative && !key.repeatsWhileHeld) {
            send(Command.Key(key, KeyAction.Tap))
            return
        }
        val hold = synchronized(lock) {
            nextHoldId += 1
            Hold(nextHoldId, isNative).also { holds[key] = it }
        }
        try {
            send(Command.Key(key, if (isNative) KeyAction.Down else KeyAction.Tap))
        } catch (error: Throwable) {
            synchronized(lock) {
                if (holds[key] === hold) holds.remove(key)
            }
            throw error
        }
        if (isNative) return
        val job = scope.launch(start = CoroutineStart.LAZY) { repeatWhileHeld(key, hold) }
        val isStillHeld = synchronized(lock) {
            (holds[key] === hold).also { if (it) hold.job = job }
        }
        if (isStillHeld) job.start() else job.cancel()
    }

    /**
     * Stops pressing [key]: [KeyAction.Up] on a TV that holds it natively, otherwise stops the
     * repeats. Throws the failure that stopped a repeat early, so the UI can still show it.
     */
    suspend fun keyUp(key: RemoteKey) {
        val hold = synchronized(lock) { holds.remove(key) } ?: return
        if (hold.isNative) {
            send(Command.Key(key, KeyAction.Up))
        } else {
            hold.job?.cancel()
        }
        synchronized(lock) { hold.failure }?.let { throw it }
    }

    /** Stops every held key without sending anything: the connection dropped or the session ended. */
    fun cancelHolds() {
        val jobs = synchronized(lock) {
            holds.values.mapNotNull { it.job }.also { holds.clear() }
        }
        for (job in jobs) {
            job.cancel()
        }
    }

    /** Commands waiting for their turn (for tests). */
    internal val waitingCount: Int get() = synchronized(lock) { waiting }

    /** The keys being held (for tests). */
    internal val heldKeys: Set<RemoteKey> get() = synchronized(lock) { holds.keys.toSet() }

    /** The failure that stopped [key]'s repeat, while it is still held (for tests). */
    internal fun holdFailure(key: RemoteKey): TVError? = synchronized(lock) { holds[key]?.failure }

    private suspend fun <T> takeTurn(body: suspend () -> T): T {
        synchronized(lock) { waiting += 1 }
        try {
            turns.lock()
        } finally {
            synchronized(lock) { waiting -= 1 }
        }
        try {
            return body()
        } finally {
            turns.unlock()
        }
    }

    private suspend fun write(command: Command, waitingSince: TimeMark?) {
        if (!gate.isOpen) {
            val since = waitingSince ?: timeSource.markNow()
            gate.waitUntilOpen(gracePeriod - since.elapsedNow())
            // The wait stands still while the phone sleeps. Nobody expects the TV to do this any more.
            if (since.elapsedNow() > gracePeriod) throw TVError.TimedOut
        }
        tvErrors { controller.perform(command) }
    }

    private fun isHolding(key: RemoteKey, hold: Hold): Boolean = synchronized(lock) { holds[key] === hold }

    /** A second [keyDown] without [keyUp] (a lost touch-up): finish the old press first. */
    private suspend fun endStaleHold(key: RemoteKey, hold: Hold) {
        if (hold.isNative) {
            try {
                send(Command.Key(key, KeyAction.Up))
            } catch (_: TVError) {
                // The new press goes ahead anyway.
            }
        } else {
            hold.job?.cancel()
        }
    }

    private suspend fun repeatWhileHeld(key: RemoteKey, hold: Hold) {
        // By the clock, which goes on while the phone sleeps: the pauses do not.
        val started = timeSource.markNow()
        try {
            delay(timing.initialDelay)
            while (isHolding(key, hold) && started.elapsedNow() <= timing.maximumHold) {
                repeatTap(key, hold)
                delay(timing.interval)
            }
        } catch (error: TVError) {
            synchronized(lock) {
                if (holds[key] === hold) hold.failure = error
            }
            return
        }
        synchronized(lock) {
            if (holds[key] === hold) holds.remove(key)
        }
    }

    private suspend fun repeatTap(key: RemoteKey, hold: Hold) {
        takeTurn {
            if (!isHolding(key, hold) || !currentCoroutineContext().isActive) return@takeTurn
            when (val status = gate.status) {
                ConnectionGate.Status.Open -> Unit
                ConnectionGate.Status.Waiting -> throw TVError.Unreachable
                is ConnectionGate.Status.Closed -> throw status.error
            }
            write(Command.Key(key, KeyAction.Tap), null)
        }
    }
}
