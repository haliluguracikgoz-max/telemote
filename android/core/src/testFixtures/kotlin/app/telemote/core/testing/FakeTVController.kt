package app.telemote.core.testing

import app.telemote.core.Capability
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.PairingInteraction
import app.telemote.core.RemoteKey
import app.telemote.core.TVController
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.selects.select

/** What [FakeTVController] does on a `connect` call. */
sealed interface ConnectStep {
    data object Succeed : ConnectStep

    data class Fail(val error: TVError) : ConnectStep

    /**
     * Waits until [FakeTVController.finishConnect], [FakeTVController.failConnect],
     * [FakeTVController.disconnect] or cancellation of the caller.
     */
    data object Hang : ConnectStep

    /**
     * Plays the adapter's side of pairing: runs [script] with the attempt number (1 for the first
     * `connect`) and the pairing UI, then connects unless it throws. Without a pairing UI `connect`
     * throws [TVError.PairingRequired], as an adapter does. [FakeTVController.finishConnect],
     * [FakeTVController.failConnect] and [FakeTVController.disconnect] end the script early (it is
     * cancelled), like [Hang].
     */
    class Pair(val script: suspend (attempt: Int, pairing: PairingInteraction) -> Unit) : ConnectStep
}

/**
 * A controller that records what it is asked to do and follows a script for `connect`, for tests of
 * code that drives a [TVController]. It keeps the adapter rules: `connect` returns only when
 * connected, [disconnect] ends a `connect` in progress, and [perform] throws [TVError.Unreachable]
 * while not connected. Safe to call from any thread.
 *
 * @param steps What the next `connect` calls do, in order.
 * @param otherwise What `connect` does once [steps] ran out.
 * @param initialState The state before the first `connect`; pass a connected state for a TV that is
 *   ready without connecting.
 * @param connectedState The state a successful `connect` publishes.
 */
class FakeTVController(
    override val device: TVDevice,
    steps: List<ConnectStep> = emptyList(),
    private val otherwise: ConnectStep = ConnectStep.Succeed,
    initialState: ControllerState = ControllerState(),
    private val connectedState: ControllerState = CONNECTED,
) : TVController {
    /** Counts `connect` calls as they start. */
    val connects: AsyncCounter = AsyncCounter()

    /** Counts `perform` calls as they start. */
    val performCalls: AsyncCounter = AsyncCounter()

    /** Counts commands as they are recorded in [performed]. */
    val performs: AsyncCounter = AsyncCounter()

    val disconnects: AsyncCounter = AsyncCounter()

    private val lock = Any()
    private val mutableState = MutableStateFlow(initialState)
    private val remainingSteps = ArrayDeque(steps)
    private val performedCommands = mutableListOf<Command>()
    private val pairingFlagList = mutableListOf<Boolean>()
    private var pendingConnect: Suspension? = null
    private var pendingPerform: Suspension? = null
    private var performFailure: TVError? = null
    private var reportedDevice: TVDevice? = null

    /** Published between `Connecting` and the connected state, like the late updates of a real adapter. */
    private var noise: List<ControllerState> = emptyList()

    override val state: StateFlow<ControllerState> = mutableState.asStateFlow()

    /** The commands performed, in order. */
    val performed: List<Command> get() = synchronized(lock) { performedCommands.toList() }

    /** Whether each `connect` call got a pairing UI. */
    val pairingFlags: List<Boolean> get() = synchronized(lock) { pairingFlagList.toList() }

    override suspend fun connect(pairing: PairingInteraction?) {
        val wait = Suspension()
        val step = synchronized(lock) {
            pairingFlagList.add(pairing != null)
            pendingConnect = wait
            remainingSteps.removeFirstOrNull() ?: otherwise
        }
        publish(ConnectionState.Connecting)
        val attempt = connects.increment()
        try {
            when (step) {
                ConnectStep.Succeed -> Unit
                is ConnectStep.Fail -> throw step.error
                ConnectStep.Hang -> wait.await()
                is ConnectStep.Pair -> {
                    if (pairing == null) throw TVError.PairingRequired
                    runScript(step.script, attempt, pairing, wait)
                }
            }
        } catch (error: Throwable) {
            endConnect(wait)
            publish(ConnectionState.Disconnected)
            throw error
        }
        endConnect(wait)
        val updates = synchronized(lock) { noise }
        for (update in updates) {
            mutableState.value = update
        }
        mutableState.value = connectedState
    }

    override suspend fun disconnect() {
        val pending = synchronized(lock) { pendingConnect.also { pendingConnect = null } }
        pending?.resume(Result.failure(TVError.Cancelled))
        if (mutableState.value.connection != ConnectionState.Disconnected) {
            publish(ConnectionState.Disconnected)
        }
        disconnects.increment()
    }

    override suspend fun perform(command: Command) {
        performCalls.increment()
        val wait = synchronized(lock) { pendingPerform.also { pendingPerform = null } }
        wait?.await()
        if (mutableState.value.connection != ConnectionState.Connected) throw TVError.Unreachable
        synchronized(lock) {
            performFailure?.let { throw it }
            performedCommands.add(command)
        }
        performs.increment()
    }

    override fun refreshedDevice(): TVDevice? = synchronized(lock) { reportedDevice }

    // Test controls

    /** What [refreshedDevice] returns: the device as the TV described itself. */
    fun setRefreshedDevice(device: TVDevice?) {
        synchronized(lock) { reportedDevice = device }
    }

    /** Replaces what the next `connect` calls do. */
    fun script(steps: List<ConnectStep>) {
        synchronized(lock) {
            remainingSteps.clear()
            remainingSteps.addAll(steps)
        }
    }

    /** Lets a `connect` waiting in [ConnectStep.Hang] or [ConnectStep.Pair] succeed now. */
    fun finishConnect() {
        val pending = synchronized(lock) { pendingConnect.also { pendingConnect = null } }
        pending?.resume()
    }

    /** Makes a `connect` waiting in [ConnectStep.Hang] or [ConnectStep.Pair] fail now, like one that timed out. */
    fun failConnect(error: TVError) {
        val pending = synchronized(lock) { pendingConnect.also { pendingConnect = null } }
        pending?.resume(Result.failure(error))
    }

    /** Updates published after `Connecting`, before the connected state. */
    fun setNoise(updates: List<ControllerState>) {
        synchronized(lock) { noise = updates }
    }

    /** Makes every [perform] throw [error]; null performs again. */
    fun failPerform(error: TVError?) {
        synchronized(lock) { performFailure = error }
    }

    /** The next [perform] waits until the returned suspension is resumed. */
    fun holdNextPerform(): Suspension {
        val wait = Suspension()
        synchronized(lock) { pendingPerform = wait }
        return wait
    }

    /** The connection ends on the TV's side. */
    fun simulateDrop(connection: ConnectionState = ConnectionState.Disconnected) {
        publish(connection)
    }

    /** Publishes any state, such as a volume change or new capabilities. */
    fun publishState(update: ControllerState) {
        mutableState.value = update
    }

    private fun publish(connection: ConnectionState) {
        mutableState.value = ControllerState(connection = connection)
    }

    private fun endConnect(wait: Suspension) {
        synchronized(lock) {
            if (pendingConnect === wait) pendingConnect = null
        }
    }

    /** Runs a pairing script until it ends or [wait] is resumed, whichever comes first, and cancels the other. */
    private suspend fun runScript(
        script: suspend (Int, PairingInteraction) -> Unit,
        attempt: Int,
        pairing: PairingInteraction,
        wait: Suspension,
    ) = coroutineScope {
        val scripted = async { script(attempt, pairing) }
        val waited = async { wait.await() }
        try {
            select {
                scripted.onAwait {}
                waited.onAwait {}
            }
        } finally {
            scripted.cancel()
            waited.cancel()
        }
    }

    companion object {
        /** A connected TV with a d-pad, volume and power: what [FakeTVController] publishes by default. */
        val CONNECTED: ControllerState = ControllerState(
            connection = ConnectionState.Connected,
            capabilities = setOf(Capability.Dpad, Capability.Volume, Capability.Power),
            supportedKeys = setOf(
                RemoteKey.Up,
                RemoteKey.Down,
                RemoteKey.Left,
                RemoteKey.Right,
                RemoteKey.Select,
                RemoteKey.VolumeUp,
                RemoteKey.VolumeDown,
                RemoteKey.Power,
            ),
        )
    }
}
