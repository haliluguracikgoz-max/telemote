package app.telemote.core

import kotlin.math.max
import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Connection runs: one coroutine per sequence of attempts, superseded by the next run, with every
// phase change guarded by the session id and run id so a stale run can never touch the state. All
// of it runs on the manager's serial dispatcher.
//
// Drops: the controller's own state says when a connection ends. An update that is not
// `Connected` while the session is connected is checked against the controller's current state,
// because the flow can still deliver an update from before the connection was confirmed.

/**
 * Starts a connection run for the session, after stopping the run in progress, and returns it. Null
 * when the session is gone or another run took over meanwhile. Once it has changed the session it
 * finishes even when the caller is cancelled, as the iOS actor does.
 */
@OptIn(DelicateCoroutinesApi::class)
internal suspend fun SessionManager.startRun(kind: Run, id: Int): Deferred<Unit>? {
    val current = session?.takeIf { it.id == id } ?: return null
    // The previous run stays recorded until the new one exists, so a run started meanwhile waits
    // for it too.
    val previous = current.run
    current.runId += 1
    val runId = current.runId
    current.runKind = kind
    kind.initialPhase?.let { current.phase = it }
    publish()
    withContext(NonCancellable) {
        if (previous != null) {
            previous.cancel()
            current.controller.close()
            previous.join()
        }
        // A connection being closed must be closed before this run connects again.
        session?.teardown?.join()
    }
    val latest = session
    if (latest == null || latest.id != id || latest.runId != runId) return null
    // Atomic start: a run cancelled before it starts still ends properly (runEnded).
    val run = scope.async(start = CoroutineStart.ATOMIC) {
        try {
            runConnection(kind, id, runId)
        } finally {
            withContext(NonCancellable) { runEnded(id, runId) }
        }
    }
    latest.run = run
    return run
}

/**
 * Closes the connection and parks the session in [phase] (suspended, failed...), stopping any run in
 * progress.
 */
internal suspend fun SessionManager.stopConnection(id: Int, phase: Phase) {
    val current = session?.takeIf { it.id == id } ?: return
    // The cancelled run stays recorded, so the next run waits until it has finished.
    current.run?.cancel()
    current.runId += 1
    current.phase = phase
    publish()
    tearDown(id)
}

/**
 * Stops a [Run.Probe] run: no attempts in the background, where Android may freeze the process. The
 * phase stays, so the foreground tries again at once.
 */
internal fun SessionManager.stopKeepingTrying() {
    val current = session ?: return
    if (current.run == null || current.runKind != Run.Probe) return
    // The cancelled run stays recorded, so the next run waits until it has finished.
    current.run?.cancel()
    current.runId += 1
    // A prompt the TV showed for the stopped attempt is over.
    publish()
}

/** Follows the controller's own state: keeps the snapshot fresh and notices drops. */
internal fun SessionManager.observe(controller: TVController, id: Int): Job = scope.launch {
    controller.state.collect { state ->
        // Like the iOS actor, a change that started is handled to the end.
        withContext(NonCancellable) { controllerDidChange(state, id) }
    }
}

/**
 * Releases held keys and closes the controller of a parked session. The next run waits for it, so a
 * late close never cuts the new connection.
 */
@OptIn(DelicateCoroutinesApi::class)
private suspend fun SessionManager.tearDown(id: Int) {
    val current = session?.takeIf { it.id == id } ?: return
    val controller = current.controller
    val engine = current.engine
    val previous = current.teardown
    // Atomic start: the controller is closed even when the scope is cancelled before this starts.
    val teardown = scope.launch(start = CoroutineStart.ATOMIC) {
        withContext(NonCancellable) {
            previous?.join()
            engine.cancelHolds()
            controller.close()
        }
    }
    current.teardown = teardown
    withContext(NonCancellable) { teardown.join() }
}

// Runs

private suspend fun SessionManager.runConnection(kind: Run, id: Int, runId: Int) {
    val device = current(id, runId).device
    if (isSwitchedOff(device.tvProtocol)) {
        setPhase(Phase.Failed(TVError.DisabledRemotely), id, runId)
        if (kind == Run.Adopt) {
            // The adopted controller arrived connected.
            tearDown(id)
        }
        throw TVError.DisabledRemotely
    }
    ensureCurrent(id, runId)
    when (kind) {
        Run.Wake -> return wakeAndRetry(id, runId)
        Run.Probe -> return keepTrying(id, runId)
        Run.Adopt -> if (takeOverConnection(id, runId)) return
        else -> Unit
    }
    try {
        connectWithRetries(kind, id, runId)
    } catch (failure: TVError) {
        if (failure != TVError.Unreachable || !shouldWakeAutomatically(kind, id)) throw failure
        wakeAndRetry(id, runId)
    }
}

private suspend fun SessionManager.connectWithRetries(kind: Run, id: Int, runId: Int) {
    val pairing = kind.pairing
    val attempts = if (pairing == null) max(1, configuration.maximumReconnectAttempts) else 1
    var lastError: TVError = TVError.Unreachable
    for (attempt in 1..attempts) {
        kind.delayBefore(attempt, configuration.backoff)?.let { pause(it, id, runId) }
        setPhase(kind.phaseFor(attempt), id, runId)
        try {
            attemptConnect(id, runId, if (attempt == 1) pairing else null)
            return
        } catch (failure: TVError) {
            lastError = failure
            stopUnlessTransient(failure, id, runId)
        }
    }
    if (lastError.suggestsAsleep) {
        setPhase(Phase.Asleep, id, runId)
        throw TVError.Unreachable
    }
    setPhase(Phase.Failed(lastError), id, runId)
    throw lastError
}

private suspend fun SessionManager.wakeAndRetry(id: Int, runId: Int) {
    val device = current(id, runId).device
    val waker = waker
    if (waker == null || device.macAddress == null) {
        setPhase(Phase.Asleep, id, runId)
        throw TVError.Unsupported
    }
    setPhase(Phase.Reconnecting(attempt = 1), id, runId)
    sendWake(waker, device)
    val started = timeSource.markNow()
    var attempt = 1
    while (started.elapsedNow() < configuration.wakeRetryWindow) {
        pause(configuration.wakeRetryInterval, id, runId)
        attempt += 1
        setPhase(Phase.Reconnecting(attempt), id, runId)
        try {
            attemptConnect(id, runId, null)
            return
        } catch (failure: TVError) {
            stopUnlessTransient(failure, id, runId)
            // The TV may have missed the packet while its network was asleep.
            sendWake(waker, device)
        }
    }
    setPhase(Phase.Asleep, id, runId)
    throw TVError.Unreachable
}

/**
 * Keeps trying a TV that does not answer, after the run that gave up: the delay grows from where
 * that run stopped to the backoff's maximum. The phase (asleep, or a failure that may pass) stays
 * until the TV answers; a refusal of the stored pairing ends the run.
 */
private suspend fun SessionManager.keepTrying(id: Int, runId: Int) {
    var attempt = max(1, configuration.maximumReconnectAttempts)
    while (true) {
        attempt += 1
        pause(configuration.backoff.delay(attempt), id, runId)
        try {
            attemptConnect(id, runId, null)
            return
        } catch (failure: TVError) {
            stopUnlessTransient(failure, id, runId)
            setPhase(if (failure.suggestsAsleep) Phase.Asleep else Phase.Failed(failure), id, runId)
        }
    }
}

private suspend fun SessionManager.attemptConnect(id: Int, runId: Int, pairing: PairingInteraction?) {
    val session = current(id, runId)
    val controller = session.controller
    session.attemptingRun = runId
    session.attemptPrompt = null
    try {
        tvErrors { controller.connect(pairing) }
    } catch (error: Throwable) {
        attemptEnded(id, runId)
        throw error
    }
    if (!isSameRun(id, runId)) {
        // The session moved on while this attempt was connecting: undo it.
        controller.close()
        throw TVError.Cancelled
    }
    // Still attempting until connected, so the UI goes from the TV's prompt to connected.
    val isConnected = takeOverConnection(id, runId)
    attemptEnded(id, runId)
    if (!isConnected) throw TVError.Unreachable
}

/** The connect attempt is over: a prompt the TV showed for it is not what the UI sees any more. */
private fun SessionManager.attemptEnded(id: Int, runId: Int) {
    if (!isSameRun(id, runId)) return
    session?.attemptingRun = null
    session?.attemptPrompt = null
    publish()
}

/** Marks the session connected when its controller is connected, and returns whether it is. */
private suspend fun SessionManager.takeOverConnection(id: Int, runId: Int): Boolean {
    val before = current(id, runId)
    val phaseBefore = before.phase
    if (before.controller.state.value.connection != ConnectionState.Connected) return false
    // From here on the observer checks every update that is not `Connected`; the second read
    // catches a drop it passed over while the session was still connecting.
    before.phase = Phase.Connected
    val snapshot = before.controller.state.value
    val current = session
    if (snapshot.connection != ConnectionState.Connected || current == null || !isSameRun(id, runId)) {
        session?.takeIf { it.id == id }?.phase = phaseBefore
        publish()
        return false
    }
    current.latest = snapshot
    current.lastConnected = snapshot
    current.poweredOffAt = null
    current.engine.setHoldableKeys(snapshot.holdableKeys)
    publish()
    recordReport(before.controller, snapshot.supportedKeys, id, runId)
    return true
}

/**
 * After a failed attempt: parks the session and rethrows a permanent error so the run stops;
 * returns for an error worth another attempt.
 */
private suspend fun SessionManager.stopUnlessTransient(failure: TVError, id: Int, runId: Int) {
    ensureCurrent(id, runId)
    if (failure.isTransient) return
    // The user closing the pairing screen only disconnects.
    setPhase(if (failure == TVError.Cancelled) Phase.Suspended else Phase.Failed(failure), id, runId)
    throw failure
}

private suspend fun SessionManager.runEnded(id: Int, runId: Int) {
    val current = session?.takeIf { it.id == id && it.runId == runId } ?: return
    current.run = null
    val isUnsettled = current.phase.isConnecting
    if (isUnsettled) {
        // Cancelled by the caller (the pairing screen closed): stop trying.
        current.phase = Phase.Suspended
        publish()
        tearDown(id)
    } else if (current.runKind?.pairing == null) {
        // A run with a pairing screen ends with it: the TV may not be paired at all.
        keepTryingIfUnanswered(id)
    }
}

/**
 * Starts the [Run.Probe] run for a TV that does not answer (asleep, or failed for a reason that may
 * pass), in the foreground and when the configuration keeps trying.
 */
private suspend fun SessionManager.keepTryingIfUnanswered(id: Int) {
    // In a cancelled scope the new run would end at once, and start the next one, forever.
    if (!configuration.keepsTrying || isInBackground || !scope.isActive) return
    val current = session ?: return
    if (current.id != id || !current.phase.isWorthRetrying) return
    startRun(Run.Probe, id)
}

// Drops

private suspend fun SessionManager.controllerDidChange(state: ControllerState, id: Int) {
    val current = session?.takeIf { it.id == id } ?: return
    if (current.phase != Phase.Connected) {
        current.latest = state
        val connection = state.connection
        if (current.attemptingRun == current.runId && connection is ConnectionState.Pairing) {
            current.attemptPrompt = connection.prompt
        }
        publish()
        return
    }
    if (state.connection != ConnectionState.Connected) {
        confirmDrop(id, current.runId)
        return
    }
    current.latest = state
    current.lastConnected = state
    current.engine.setHoldableKeys(state.holdableKeys)
    publish()
}

/**
 * An update that is not `Connected` while the session is connected: a drop, or an update from
 * before the connection was confirmed that arrives late. The controller knows which.
 */
private suspend fun SessionManager.confirmDrop(id: Int, runId: Int) {
    val current = session ?: return
    val now = current.controller.state.value
    if (now.connection == ConnectionState.Connected || !isSameRun(id, runId) || current.phase != Phase.Connected) {
        return
    }
    current.latest = now
    connectionDropped(id, (now.connection as? ConnectionState.Failed)?.error)
}

/**
 * Saves what the TV reported while connecting: its description of itself
 * ([TVController.refreshedDevice]) and the keys it supports ([keys]; an empty set keeps the saved
 * ones). They go into the session's device at once, so Wake TV can use a MAC address the TV
 * reported, and into the repository in the background, so the connection never waits for a write.
 * A description of another TV is ignored.
 */
private fun SessionManager.recordReport(controller: TVController, keys: Set<RemoteKey>, id: Int, runId: Int) {
    val described = try {
        controller.refreshedDevice()
    } catch (_: Exception) {
        null
    }
    val current = session
    if (!isSameRun(id, runId) || current == null || current.phase != Phase.Connected) return
    val deviceId = current.device.id
    var report = described?.takeIf { it.id == deviceId }
    var refreshed = current.device
    if (keys.isNotEmpty()) {
        report = report?.copy(supportedKeys = keys)
        refreshed = refreshed.copy(supportedKeys = keys)
    }
    report?.let { refreshed = DeviceMatching.refreshed(refreshed, it) }
    if (refreshed != current.device) {
        current.device = refreshed
        publish()
    }
    val devices = devices ?: return
    if (report == null && keys.isEmpty()) return
    val saved = report
    scope.launch {
        try {
            if (saved != null) devices.refresh(saved) else devices.saveSupportedKeys(keys, deviceId)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Saved again at the next connection.
        }
    }
}

private suspend fun SessionManager.connectionDropped(id: Int, error: TVError?) {
    val current = session?.takeIf { it.id == id && it.phase == Phase.Connected } ?: return
    when {
        error != null && !error.isTransient -> stopConnection(id, Phase.Failed(error))
        current.wasPoweredOffRecently -> {
            stopConnection(id, Phase.Asleep)
            // Switched off from the app; it may come back on with its own remote.
            keepTryingIfUnanswered(id)
        }
        isInBackground -> stopConnection(id, Phase.Suspended)
        else -> {
            startRun(Run.Reconnect, id)
            current.engine.cancelHolds()
        }
    }
}

// Helpers

private fun SessionManager.shouldWakeAutomatically(kind: Run, id: Int): Boolean {
    val current = session
    if (!configuration.wakesOnConnect || waker == null || current == null || current.id != id ||
        current.device.macAddress == null || current.wasPoweredOffRecently
    ) {
        return false
    }
    // An adopted controller was connected moments ago: the TV is awake. A probe never switches a TV
    // on by surprise.
    return kind is Run.Initial || kind == Run.Resume
}

private suspend fun sendWake(waker: TVWaker, device: TVDevice) {
    try {
        waker.wake(device)
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        // The retries find out whether the TV woke up.
    }
}

private suspend fun SessionManager.pause(duration: Duration, id: Int, runId: Int) {
    delay(duration)
    ensureCurrent(id, runId)
}

/** The session and run are still the ones this code works for (cancelled or not). */
private fun SessionManager.isSameRun(id: Int, runId: Int): Boolean {
    val current = session ?: return false
    return current.id == id && current.runId == runId
}

private suspend fun SessionManager.isCurrent(id: Int, runId: Int): Boolean =
    isSameRun(id, runId) && currentCoroutineContext().isActive

private suspend fun SessionManager.current(id: Int, runId: Int): Session {
    val current = session
    if (current == null || !isCurrent(id, runId)) throw TVError.Cancelled
    return current
}

private suspend fun SessionManager.ensureCurrent(id: Int, runId: Int) {
    if (!isCurrent(id, runId)) throw TVError.Cancelled
}

/** Moves the session to [phase] while the run is still the current one. */
private suspend fun SessionManager.setPhase(phase: Phase, id: Int, runId: Int) {
    ensureCurrent(id, runId)
    session?.phase = phase
    publish()
}
