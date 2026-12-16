package app.telemote.features.pairing

import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.DeviceId
import app.telemote.core.PairingInteraction
import app.telemote.core.TVController
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestScope

/** A controller whose `connect` runs a script, so tests play the adapter's side of pairing. */
class FakeTVController(
    override val device: TVDevice = fixtureDevice(),
    private val script: suspend (attempt: Int, pairing: PairingInteraction) -> Unit,
) : TVController {
    private val mutableState = MutableStateFlow(ControllerState())
    override val state: StateFlow<ControllerState> = mutableState.asStateFlow()

    @Volatile
    var connectCount = 0
        private set

    @Volatile
    var disconnectCount = 0
        private set

    override suspend fun connect(pairing: PairingInteraction?) {
        connectCount += 1
        val attempt = connectCount
        if (pairing == null) throw TVError.PairingRequired
        mutableState.update { it.copy(connection = ConnectionState.Connecting) }
        script(attempt, pairing)
        mutableState.update { it.copy(connection = ConnectionState.Connected) }
    }

    override suspend fun disconnect() {
        disconnectCount += 1
        mutableState.update { it.copy(connection = ConnectionState.Disconnected) }
    }

    override suspend fun perform(command: Command) = throw TVError.Unsupported
}

fun fixtureDevice(tvProtocol: TVProtocol = TVProtocol.AndroidTvRemote): TVDevice = TVDevice(
    id = DeviceId("living-room"),
    tvProtocol = tvProtocol,
    name = "Living Room TV",
    host = "192.168.1.20",
)

/** A one-shot signal a fake waits on; the test opens or fails it. Waiting is cancellable. */
class Gate {
    private val signal = CompletableDeferred<Unit>()

    suspend fun await() = signal.await()

    fun open() {
        signal.complete(Unit)
    }

    fun fail(error: Throwable) {
        signal.completeExceptionally(error)
    }
}

/** Collects values from fakes running in other coroutines. */
class Recorder<T> {
    private val list = mutableListOf<T>()

    fun append(value: T) {
        synchronized(list) { list.add(value) }
    }

    val values: List<T> get() = synchronized(list) { list.toList() }
}

/** A scope for the ViewModel under test: the test's virtual time, cancelled with the test. */
fun TestScope.screenScope(): CoroutineScope =
    CoroutineScope(backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext[Job]))

val PairingPhase.failure: PairingFailure? get() = (this as? PairingPhase.Failed)?.failure

val PairingPhase.codeRequest: CodeRequest? get() = (this as? PairingPhase.EnteringCode)?.request

val PairingPhase.countdown: AcceptanceCountdown? get() = (this as? PairingPhase.AwaitingAcceptance)?.countdown
