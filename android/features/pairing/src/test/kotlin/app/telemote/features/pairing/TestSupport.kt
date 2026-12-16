package app.telemote.features.pairing

import app.telemote.core.DeviceId
import app.telemote.core.PairingInteraction
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.core.testing.ConnectStep
import app.telemote.core.testing.FakeTVController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.TestScope

/**
 * Core's shared fake controller, whose every `connect` runs [script] with the attempt number (1 for
 * the first `connect`) and the pairing screen's interaction: the test plays the adapter's side of
 * pairing. As with an adapter, `disconnect` ends a `connect` in progress.
 */
fun pairingController(
    device: TVDevice = fixtureDevice(),
    script: suspend (attempt: Int, pairing: PairingInteraction) -> Unit,
): FakeTVController = FakeTVController(device, otherwise = ConnectStep.Pair(script))

fun fixtureDevice(tvProtocol: TVProtocol = TVProtocol.AndroidTvRemote): TVDevice = TVDevice(
    id = DeviceId("living-room"),
    tvProtocol = tvProtocol,
    name = "Living Room TV",
    host = "192.168.1.20",
)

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
