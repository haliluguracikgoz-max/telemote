package app.telemote.core

import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job

/** Where a session's connection stands. */
internal sealed interface Phase {
    /** The first connection to this TV in this session (pairing allowed). */
    data object Connecting : Phase

    data object Connected : Phase

    data class Reconnecting(val attempt: Int) : Phase

    data object Asleep : Phase

    /** Closed after the background timeout, lost in the background, or pairing cancelled. */
    data object Suspended : Phase

    data class Failed(val error: TVError) : Phase
}

/** What started a connection run (see [SessionManager.startRun]). */
internal sealed interface Run {
    /** `connect`: pairing allowed on the first attempt. */
    data class Initial(val pairing: PairingInteraction?) : Run

    /** Foreground, "Try again", or a kill switch lifted: first attempt at once. */
    data object Resume : Run

    /**
     * The connection dropped, or a TV that did not answer is starting up: backoff before every
     * attempt, never a wake.
     */
    data object Reconnect : Run

    /** `wake()` or power on while asleep. */
    data object Wake : Run

    /**
     * `adopt`: the controller arrives connected (a pairing flow connected it); when it is not
     * connected any more, it is connected again without pairing and without a wake.
     */
    data object Adopt : Run

    /**
     * A run gave up on a TV that does not answer (asleep, or failed for a reason that may pass):
     * keeps trying while the app is in the foreground, the delay growing to the backoff's maximum,
     * and leaves the phase as it is until the TV answers. Nobody waits for it, and it never wakes
     * the TV.
     */
    data object Probe : Run
}

/** The active TV's session. Confined to the session manager's serial dispatcher. */
internal class Session(
    val id: Int,
    var device: TVDevice,
    val controller: TVController,
    val engine: CommandEngine,
    val gate: ConnectionGate,
) {
    var phase: Phase = Phase.Connecting

    /** The latest snapshot from the controller. */
    var latest: ControllerState = ControllerState()

    /** The snapshot from the last time the session was connected. */
    var lastConnected: ControllerState? = null
    var observer: Job? = null
    var run: Deferred<Unit>? = null
    var runId: Int = 0

    /** What started the run in progress (or the last one). */
    var runKind: Run? = null

    /** The run whose connect attempt is in progress. */
    var attemptingRun: Int? = null

    /**
     * The prompt the TV showed during that attempt (Allow during an automatic reconnect): what the UI
     * sees until the attempt ends, even once the TV moves on to connecting.
     */
    var attemptPrompt: PairingPrompt? = null

    /** Closing the controller after the session was parked. */
    var teardown: Job? = null

    /**
     * When the user last switched the TV off from the app: a drop soon after is expected, so the
     * session shows the TV asleep instead of reconnecting.
     */
    var poweredOffAt: ComparableTimeMark? = null

    /** The question to [TVPresence] whose answer the session has not used yet. */
    var presenceQuestion: PresenceQuestion? = null

    /** What the TV's announcements said while it did not answer. */
    var announcements: Announcements = Announcements.Unknown

    /** The TV refuses connections, as one that starts up does; null when it does not. */
    var startup: Startup? = null

    val wasPoweredOffRecently: Boolean
        get() = poweredOffAt?.let { it.elapsedNow() < POWER_OFF_WINDOW } == true

    /**
     * The session reconnects by itself after a drop, or while the TV starts up (nobody waits for that
     * run), so the foreground or a network change may try again at once instead of waiting out the
     * backoff.
     */
    val isReconnectingAfterDrop: Boolean
        get() = phase is Phase.Reconnecting && run != null && runKind == Run.Reconnect

    /**
     * A run connects to the TV, and no pairing screen belongs to it (the screen would end with it).
     * Someone may wait for this run, so the foreground lets it go on, except after a long time away.
     */
    val isConnectingWithoutPairing: Boolean
        get() = phase.isConnecting && runKind?.pairing == null

    /**
     * A connect attempt of the current run waits for the user's answer on the TV (Allow): starting
     * over would take the prompt away.
     */
    val isWaitingForAnswerOnTV: Boolean
        get() = attemptingRun == runId && attemptPrompt != null

    /** The controller state the UI sees in the current phase. */
    val snapshot: ControllerState
        get() = when (val phase = phase) {
            Phase.Connecting -> when (latest.connection) {
                ConnectionState.Connecting, is ConnectionState.Pairing -> latest
                else -> latest.copy(connection = ConnectionState.Connecting)
            }
            Phase.Connected -> latest.copy(connection = ConnectionState.Connected)
            is Phase.Reconnecting -> keeping(promptOr(ConnectionState.Reconnecting(phase.attempt)))
            Phase.Asleep -> keeping(promptOr(ConnectionState.Asleep))
            Phase.Suspended -> keeping(ConnectionState.Disconnected)
            is Phase.Failed -> keeping(promptOr(ConnectionState.Failed(phase.error)))
        }

    /**
     * The prompt the TV shows while an attempt waits for the user's answer there (Allow during an
     * automatic reconnect), so the UI can ask for it; otherwise [connection].
     */
    private fun promptOr(connection: ConnectionState): ConnectionState {
        val prompt = attemptPrompt
        return if (isWaitingForAnswerOnTV && prompt != null) ConnectionState.Pairing(prompt) else connection
    }

    private fun keeping(connection: ConnectionState): ControllerState =
        (lastConnected ?: latest).copy(connection = connection)

    companion object {
        /** How long after a power-off command a drop counts as the TV switching off. */
        val POWER_OFF_WINDOW: Duration = 30.seconds
    }
}

internal val Run.pairing: PairingInteraction?
    get() = (this as? Run.Initial)?.pairing

/** The phase a run starts in; null keeps the current one. */
internal val Run.initialPhase: Phase?
    get() = when (this) {
        is Run.Initial, Run.Adopt -> Phase.Connecting
        Run.Resume, Run.Reconnect, Run.Wake -> Phase.Reconnecting(attempt = 1)
        // What the screen shows stays until the TV answers.
        Run.Probe -> null
    }

internal fun Run.phaseFor(attempt: Int): Phase =
    if (this is Run.Initial && attempt == 1) Phase.Connecting else Phase.Reconnecting(attempt)

/** The pause before [attempt]: none before the first attempt of a run someone is waiting for. */
internal fun Run.delayBefore(attempt: Int, backoff: ExponentialBackoff): Duration? = when (this) {
    Run.Reconnect, Run.Probe -> backoff.delay(attempt)
    is Run.Initial, Run.Resume, Run.Wake, Run.Adopt -> if (attempt == 1) null else backoff.delay(attempt - 1)
}

internal val Phase.isConnecting: Boolean
    get() = this == Phase.Connecting || this is Phase.Reconnecting

/**
 * A TV that does not answer, or failed for a reason that may pass: the session keeps trying it by
 * itself, and it never needs pairing again.
 */
internal val Phase.isWorthRetrying: Boolean
    get() = when (this) {
        Phase.Asleep -> true
        is Phase.Failed -> error.isTransient
        else -> false
    }

/** Whether coming back to the foreground should try to connect again. */
internal val Phase.resumesOnForeground: Boolean
    get() = when (this) {
        Phase.Suspended, Phase.Asleep -> true
        is Phase.Failed -> error.isTransient || error == TVError.LimitedMode || error == TVError.DisabledRemotely
        else -> false
    }

internal val Phase.gateStatus: ConnectionGate.Status
    get() = when (this) {
        Phase.Connected -> ConnectionGate.Status.Open
        Phase.Connecting, is Phase.Reconnecting -> ConnectionGate.Status.Waiting
        Phase.Asleep, Phase.Suspended -> ConnectionGate.Status.Closed(TVError.Unreachable)
        is Phase.Failed -> ConnectionGate.Status.Closed(error)
    }

/** Whether a power command should wake (or retry) the TV instead of going to the controller. */
internal fun Phase.wantsWake(intent: PowerIntent): Boolean = when (this) {
    Phase.Connected -> false
    Phase.Connecting, is Phase.Reconnecting -> intent == PowerIntent.On
    Phase.Asleep, Phase.Suspended, is Phase.Failed -> intent != PowerIntent.Off
}

/** The error a command gets while the session is in this phase. */
internal val Phase.commandError: TVError
    get() = (this as? Phase.Failed)?.error ?: TVError.Unreachable
