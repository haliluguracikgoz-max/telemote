// The open channel: reading it, TV events, liveness, teardown and sending. Everything here runs on
// the controller's serial dispatcher.
package app.telemote.protocols.samsung

import app.telemote.core.ConnectionState
import app.telemote.core.TVError
import app.telemote.protocols.support.toTVError
import app.telemote.transport.WebSocketConnection
import app.telemote.transport.WebSocketMessage
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// region Reading

/** The only consumer of `connection.messages`; it handles each message in order. */
internal fun SamsungTizenController.makeReader(connection: WebSocketConnection, generation: Int): Job = scope.launch {
    try {
        connection.messages.collect { message -> receive(message, generation) }
        channelEnded(generation, error = null)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        channelEnded(generation, error.toTVError())
    }
}

private fun SamsungTizenController.receive(message: WebSocketMessage, generation: Int) {
    val current = session?.takeIf { it.generation == generation } ?: return
    val handshake = current.handshake
    if (handshake == null) {
        handleEvent(message)
        return
    }
    val outcome = handshake.receive(message)
    handshake.touchEnabled?.let { current.isTouchEnabled = it }
    if (outcome is SamsungHandshake.Outcome.Connected) current.handshake = null
    if (outcome != null) handshakeSignals?.trySend(SamsungHandshakeSignal.Finished(outcome))
}

/** An event after `ms.channel.connect`. Malformed and oversized messages are dropped (docs §8). */
private fun SamsungTizenController.handleEvent(message: WebSocketMessage) {
    val text = (message as? WebSocketMessage.Text)?.text ?: return
    val event = try {
        SamsungEvent.decode(text)
    } catch (_: Exception) {
        return
    }
    when (event) {
        is SamsungEvent.Error -> {
            // A pre-Tizen set that slipped past the info check; other errors keep the session.
            if (event.message?.contains("ms.remote.control") == true) {
                endSession(ConnectionState.Failed(TVError.Unsupported))
            }
        }
        is SamsungEvent.InstalledApps -> {
            installedApps = event.apps
            replies.resolve(SamsungEvent.INSTALLED_APPS_EVENT, event)
            publishConnected()
        }
        SamsungEvent.InvalidInstalledApps -> replies.resolve(SamsungEvent.INSTALLED_APPS_EVENT, event)
        is SamsungEvent.LaunchResult -> replies.resolve(SamsungEvent.LAUNCH_EVENT, event)
        SamsungEvent.TextInputStarted, is SamsungEvent.TextInputUpdated, SamsungEvent.TextInputEnded ->
            handleTextEvent(event)
        SamsungEvent.TouchEnabled, SamsungEvent.TouchDisabled -> {
            session?.isTouchEnabled = event == SamsungEvent.TouchEnabled
            publishConnected()
        }
        SamsungEvent.AppsChanged -> {
            val generation = session?.generation ?: return
            scope.launch {
                try {
                    send(SamsungMessages.installedAppsRequest(), generation)
                } catch (_: TVError) {
                    // The session ends on its own when the socket is gone.
                }
            }
        }
        is SamsungEvent.Connected, SamsungEvent.Unauthorized, SamsungEvent.PairingTimedOut, SamsungEvent.Ignored -> Unit
    }
}

private fun SamsungTizenController.handleTextEvent(event: SamsungEvent) {
    val current = session ?: return
    when (event) {
        SamsungEvent.TextInputStarted -> {
            current.isTextFocused = true
            current.text = ""
            current.announcedText = false
        }
        is SamsungEvent.TextInputUpdated -> current.text = event.text
        else -> {
            current.isTextFocused = false
            current.text = ""
        }
    }
    publishConnected()
}

/** The socket closed ([error] null) or failed. */
internal fun SamsungTizenController.channelEnded(generation: Int, error: TVError?) {
    val current = session?.takeIf { it.generation == generation } ?: return
    if (!current.isConnected) {
        handshakeSignals?.trySend(SamsungHandshakeSignal.Closed(error))
        return
    }
    // After a power-off we sent, the TV is off: the session manager must not reconnect.
    endSession(if (current.expectsPowerOff) ConnectionState.Asleep else ConnectionState.Disconnected)
}

// endregion

// region Liveness

/**
 * There is no silence watchdog (the TV may send nothing for minutes, #21): a dead socket ends
 * through TCP keep-alive (about 25 s) or a failed send. A TV switched off with its own remote may
 * keep the socket open in network standby: sets that report `PowerState` are asked every
 * [SamsungTiming.STANDBY_POLL].
 */
internal fun SamsungTizenController.startStandbyWatch(generation: Int) {
    standbyJob?.cancel()
    standbyJob = null
    if (session?.info?.powerState == null) return
    standbyJob = scope.launch {
        while (true) {
            delay(SamsungTiming.STANDBY_POLL)
            if (!isAwake(generation)) return@launch
        }
    }
}

/**
 * False once the session ended, or when the TV reports standby (the session then ends as
 * [ConnectionState.Asleep]). An unanswered request proves nothing: the socket decides.
 */
private suspend fun SamsungTizenController.isAwake(generation: Int): Boolean {
    if (session?.generation != generation) return false
    val info = try {
        fetchDeviceInfo(attempts = 1)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        return true
    }
    val current = session?.takeIf { it.generation == generation } ?: return false
    // A session opened for power on starts in standby; only a switch to standby counts.
    if (info.powerState != SamsungDeviceInfo.PowerState.Standby ||
        current.info.powerState == SamsungDeviceInfo.PowerState.Standby
    ) {
        return true
    }
    current.expectsPowerOff = true
    channelEnded(generation, error = null)
    return false
}

// endregion

// region Teardown

/**
 * Forgets the current session and returns its socket for the caller to close. Late messages from
 * that socket no longer match a session and are dropped.
 */
internal fun SamsungTizenController.detachSession(): WebSocketConnection? {
    val current = session ?: return null
    session = null
    readerJob?.cancel()
    readerJob = null
    holdJob?.cancel()
    holdJob = null
    standbyJob?.cancel()
    standbyJob = null
    handshakeSignals?.close()
    handshakeSignals = null
    replies.failAll(TVError.Unreachable)
    return current.connection
}

internal fun SamsungTizenController.endSession(connection: ConnectionState) {
    val closing = detachSession()
    publishDisconnected(connection)
    if (closing != null) scope.launch { closing.close() }
}

// endregion

// region Sending

internal fun SamsungTizenController.connectedSession(): SamsungSession =
    session?.takeIf { it.isConnected } ?: throw TVError.Unreachable

internal suspend fun SamsungTizenController.send(frame: String, generation: Int) {
    val current = session?.takeIf { it.generation == generation } ?: throw TVError.Unreachable
    send(frame, current)
}

/** Sends one text frame. A failed send means the socket is gone: the session ends. */
internal suspend fun SamsungTizenController.send(frame: String, current: SamsungSession) {
    try {
        current.connection.send(WebSocketMessage.Text(frame))
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        val failure = error.toTVError()
        if (failure != TVError.Cancelled) channelEnded(current.generation, failure)
        throw failure
    }
}

/** Changes the session when it is still the one of [generation]. */
internal inline fun SamsungTizenController.mutateSession(generation: Int, change: (SamsungSession) -> Unit) {
    session?.takeIf { it.generation == generation }?.let(change)
}

// endregion
