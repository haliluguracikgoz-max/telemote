// Ported from ios/Packages/Protocols/Sources/LGWebOS/LGWebOSController.swift.
package app.telemote.protocols.lg

import app.telemote.core.Capability
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.PairingInteraction
import app.telemote.core.TVApp
import app.telemote.core.TVChannel
import app.telemote.core.TVController
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVInput
import app.telemote.core.VolumeState
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.protocols.support.mapTVErrors
import app.telemote.protocols.support.toTVError
import kotlin.time.ComparableTimeMark
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * One LG webOS TV over SSAP (docs/protocols/lg.md).
 *
 * - Connecting opens `wss://<tv>:3001` with the TV's self-signed certificate pinned on first use, or
 *   `ws://<tv>:3000` for firmware from before 2018 that never answered on 3001. `hello` and
 *   `register` follow: with a stored client key the TV accepts at once; without one it shows a
 *   prompt (`PairingPrompt.AcceptOnTV`) and sends a new key when the user accepts. The key and the
 *   pin go to the `CredentialStore`.
 * - Then it reads the service list, subscribes to power, the foreground app, volume, inputs and
 *   apps, opens the pointer input socket (buttons and the pointer) and learns the MAC addresses.
 *   Capabilities and keys follow what the TV answered.
 * - A request every 10 s keeps the socket alive; 15 s of silence closes it. A drop publishes
 *   `Disconnected` (the session manager reconnects).
 * - Pair once (issue #21): a reconnect without a pairing screen fails with a pairing error only when
 *   the TV refuses the stored key. After that such connects do not register until the user pairs
 *   again, so the TV shows no prompt because of the app. The key is never deleted: a new pairing
 *   replaces it.
 * - `perform` needs a connection: without one it throws [TVError.Unreachable].
 *
 * The Kotlin form of the iOS actor: the state is only touched on [confined], one coroutine at a time.
 * Public methods switch to it, and every coroutine the controller starts runs on it. There is no
 * deinit: call [disconnect] before dropping a controller, so its sockets close.
 */
internal class LgController(
    override val device: TVDevice,
    val dependencies: AdapterDependencies,
    val timing: LgTiming = LgTiming.STANDARD,
    /** Tests pass their background scope's job, so the test's end stops what still runs. */
    parent: Job? = null,
) : TVController {
    /** The controller's thread: [AdapterDependencies.dispatcher], one coroutine at a time. */
    val confined: CoroutineDispatcher = dependencies.dispatcher.limitedParallelism(1)

    /** Runs the receive loops, the pointer drains, the keep-alive and request sends. */
    val scope: CoroutineScope = CoroutineScope(SupervisorJob(parent) + confined)

    private val mutableState = MutableStateFlow(ControllerState())

    override val state: StateFlow<ControllerState> = mutableState.asStateFlow()

    /** The published state; equal values are not published again. */
    var currentState: ControllerState
        get() = mutableState.value
        set(value) {
            mutableState.value = value
        }

    /** The live connection; null while disconnected. [refreshedDevice] reads it from any thread. */
    @Volatile var link: LgLink? = null

    /** Bumped by every connect and disconnect: a connect that started earlier stops. */
    var epoch: Int = 0

    /** Numbers links, so callbacks from a closed socket are recognized. */
    var linkCounter: Int = 0

    /** Request ids are never reused: the TV ignores an id it has already seen (section 3.3). */
    var requestCounter: Int = 0

    /** Started when the TV showed the pairing prompt; null while it shows none. */
    var prompt: ComparableTimeMark? = null

    /**
     * Connects, pairing first through [pairing] when the TV has no key for us. Throws
     * [TVError.PairingRequired] instead of prompting on the TV when [pairing] is null.
     */
    override suspend fun connect(pairing: PairingInteraction?): Unit = withContext(confined) {
        if (currentState.connection == ConnectionState.Connected && link != null) {
            return@withContext
        }
        epoch += 1
        val ticket = epoch
        tearDown()
        currentState = ControllerState(connection = ConnectionState.Connecting)
        try {
            establish(pairing, ticket)
        } catch (cancellation: CancellationException) {
            // The caller stopped waiting: this attempt ends and leaves nothing open.
            if (ticket == epoch) {
                tearDown()
                currentState = ControllerState(connection = ConnectionState.Disconnected)
            }
            throw cancellation
        } catch (error: Exception) {
            if (ticket != epoch) {
                throw TVError.Cancelled
            }
            val failure = error.toTVError()
            tearDown()
            if (ticket == epoch) {
                val connection = if (failure == TVError.Cancelled) {
                    ConnectionState.Disconnected
                } else {
                    ConnectionState.Failed(failure)
                }
                currentState = ControllerState(connection = connection)
            }
            throw failure
        }
    }

    override suspend fun disconnect(): Unit = withContext(confined) {
        epoch += 1
        val ticket = epoch
        tearDown()
        if (ticket == epoch) {
            currentState = ControllerState(connection = ConnectionState.Disconnected)
        }
    }

    override suspend fun perform(command: Command): Unit = withContext(confined) {
        requireConnection()
        mapTVErrors { execute(command) }
    }

    /** The launch points, kept current by the subscription. */
    override suspend fun apps(): List<TVApp> = withContext(confined) {
        requireConnection()
        link?.apps?.let { return@withContext it }
        val payload = query(LgUri.LIST_LAUNCH_POINTS, timeout = timing.queryTimeout)
        val apps = LgLaunchPoints.apps(payload, device.host) ?: throw TVError.ProtocolViolation("No launch points")
        link?.apps = apps
        refresh()
        apps
    }

    /** The external inputs, kept current by the subscription. */
    override suspend fun inputs(): List<TVInput> = withContext(confined) {
        requireConnection()
        link?.inputs?.let { inputs -> return@withContext inputs.map { it.input } }
        val payload = query(LgUri.GET_EXTERNAL_INPUT_LIST, timeout = timing.queryTimeout)
        val inputs = LgInputs.devices(payload) ?: throw TVError.ProtocolViolation("No inputs")
        link?.inputs = inputs
        refresh()
        inputs.map { it.input }
    }

    /**
     * The channel list, only while Live TV is in front: on a TV without tuned channels the request
     * closes the socket (docs/protocols/lg.md section 7.3).
     */
    override suspend fun channels(): List<TVChannel> = withContext(confined) {
        requireConnection()
        if (Capability.ChannelList !in currentState.capabilities) {
            throw TVError.Unsupported
        }
        val payload = query(LgUri.GET_CHANNEL_LIST, timeout = timing.queryTimeout)
        LgChannels.channels(payload) ?: throw TVError.ProtocolViolation("No channel list")
    }

    /**
     * [device] with what the TV reported while connecting: its model, a Wake-on-LAN address and the
     * capabilities. The session manager wakes a TV that closed the socket with `device.macAddress`
     * alone, so one address is chosen: the wired one first, as `getinfo` lists them, and an address
     * chosen before stays while the TV still reports it.
     */
    override fun refreshedDevice(): TVDevice? {
        val current = link ?: return null
        val learned = current.macAddresses
        val chosen = device.macAddress?.takeIf { it in learned }
        val published = state.value
        var updated = device.copy(
            model = current.model ?: device.model,
            macAddress = chosen ?: learned.firstOrNull() ?: device.macAddress,
        )
        if (published.connection == ConnectionState.Connected) {
            updated = updated.copy(capabilities = published.capabilities)
        }
        return if (updated == device) null else updated
    }

    fun requireConnection() {
        if (link == null || currentState.connection != ConnectionState.Connected) {
            throw TVError.Unreachable
        }
    }

    fun checkTicket(ticket: Int) {
        if (ticket != epoch) {
            throw TVError.Cancelled
        }
    }

    /** A new request id. */
    fun nextRequestId(): String {
        requestCounter += 1
        return requestCounter.toString()
    }

    /**
     * Closes the sockets of the current link and fails every request still waiting. The sockets
     * close even when the caller is being cancelled; the link's own coroutines are cancelled last,
     * so a receive loop or keep-alive that ends its link here still finishes its own steps.
     */
    suspend fun tearDown() {
        val current = link ?: return
        link = null
        current.keepAlive?.stop()
        current.replies.failAll(TVError.Unreachable)
        val pointer = current.pointer
        withContext(NonCancellable) {
            pointer?.close()
            current.connection.close()
        }
        current.pointerJob?.cancel()
        current.receiveJob?.cancel()
    }

    /** The state the current link describes. */
    fun snapshot(connection: ConnectionState): ControllerState {
        val current = link ?: return ControllerState(connection = connection)
        val capabilities = LgCapabilities.capabilities(current, device)
        return ControllerState(
            connection = connection,
            capabilities = capabilities,
            supportedKeys = LgCapabilities.keys(current, capabilities),
            holdableKeys = emptySet(),
            volume = current.volume?.let { VolumeState(level = it.level, isMuted = it.isMuted) },
            foregroundAppId = current.foregroundAppId,
            currentInputId = LgInputs.current(current.inputs, current.foregroundAppId),
            isTextInputFocused = current.isTextInputFocused,
        )
    }

    /** Publishes what the TV reported, once connected; while connecting it waits in the link. */
    fun refresh() {
        if (currentState.connection != ConnectionState.Connected) return
        currentState = snapshot(ConnectionState.Connected)
    }
}
