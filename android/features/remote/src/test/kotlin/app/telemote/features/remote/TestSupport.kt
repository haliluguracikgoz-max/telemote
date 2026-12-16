package app.telemote.features.remote

import app.telemote.core.Capability
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.DeviceId
import app.telemote.core.MacAddress
import app.telemote.core.RemoteKey
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVInput
import app.telemote.core.TVProtocol
import kotlin.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent

/** Records what the view model sends, and fails the calls it is told to fail. */
class RecordingSink : RemoteCommandSink {
    sealed interface Call {
        data class Tap(val key: RemoteKey) : Call
        data class Hold(val key: RemoteKey) : Call
        data class Release(val key: RemoteKey) : Call
        data object Wake : Call
        data object Reconnect : Call
        data object Inputs : Call
        data class SwitchInput(val id: String) : Call
    }

    private val recorded = mutableListOf<Call>()
    private val failures = HashMap<Call, TVError>()

    /** The calls so far, in order. */
    val calls: List<Call> get() = recorded.toList()

    /** What [inputs] returns. */
    var tvInputs: List<TVInput> = emptyList()

    fun fail(call: Call, error: TVError) {
        failures[call] = error
    }

    /** Lets [call] work again after [fail]. */
    fun succeed(call: Call) {
        failures.remove(call)
    }

    override suspend fun tap(key: RemoteKey) = record(Call.Tap(key))

    override suspend fun hold(key: RemoteKey) = record(Call.Hold(key))

    override suspend fun release(key: RemoteKey) = record(Call.Release(key))

    override suspend fun wake() = record(Call.Wake)

    override suspend fun reconnect() = record(Call.Reconnect)

    override suspend fun inputs(): List<TVInput> {
        record(Call.Inputs)
        return tvInputs
    }

    override suspend fun switchInput(id: String) = record(Call.SwitchInput(id))

    private fun record(call: Call) {
        recorded += call
        failures[call]?.let { throw it }
    }
}

fun tap(key: RemoteKey) = RecordingSink.Call.Tap(key)

fun hold(key: RemoteKey) = RecordingSink.Call.Hold(key)

fun release(key: RemoteKey) = RecordingSink.Call.Release(key)

/** Collects the routes the view model asks for. */
class RouteRecorder {
    val routes = mutableListOf<RemoteRoute>()

    fun attach(model: RemoteViewModel) {
        model.onRoute = { routes += it }
    }
}

/** A view model on the test's virtual time, sending to [sink]. */
fun TestScope.makeModel(
    sink: RecordingSink,
    keys: Set<RemoteKey> = Fixtures.typicalKeys,
    holdableKeys: Set<RemoteKey> = emptySet(),
    connection: ConnectionState = ConnectionState.Connected,
    device: TVDevice = Fixtures.device,
    capabilities: Set<Capability> = emptySet(),
): RemoteViewModel = RemoteViewModel(
    device = device,
    controller = ControllerState(
        connection = connection,
        capabilities = capabilities,
        supportedKeys = keys,
        holdableKeys = holdableKeys,
    ),
    sink = sink,
    scope = backgroundScope,
)

/** What the screen shows now. */
val RemoteViewModel.screen: RemoteScreenState get() = state.value

/** Runs what is due now: the queued commands, the last wake or reconnect, the Source list's request. */
@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.settle() = runCurrent()

/** Moves virtual time forward by [duration] and runs what falls due, including what is due at its end. */
@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.advance(duration: Duration) {
    advanceTimeBy(duration)
    runCurrent()
}

object Fixtures {
    val device = TVDevice(
        id = DeviceId("living-room"),
        tvProtocol = TVProtocol.RokuEcp,
        name = "Living Room TV",
        host = "192.168.1.40",
    )

    /** A TV that can be woken: it supports power on and its MAC address is known. */
    val wakeableDevice = TVDevice(
        id = DeviceId("bedroom"),
        tvProtocol = TVProtocol.LgWebOs,
        name = "Bedroom TV",
        host = "192.168.1.41",
        macAddress = MacAddress.parse("A0:B1:C2:D3:E4:F5"),
        capabilities = setOf(Capability.Dpad, Capability.Volume, Capability.PowerOn),
    )

    /** The keys of a typical TV: everything the remote shows. */
    val typicalKeys: Set<RemoteKey> = setOf(
        RemoteKey.Up, RemoteKey.Down, RemoteKey.Left, RemoteKey.Right, RemoteKey.Select, RemoteKey.Back,
        RemoteKey.Home, RemoteKey.Menu, RemoteKey.VolumeUp, RemoteKey.VolumeDown, RemoteKey.Mute,
        RemoteKey.ChannelUp, RemoteKey.ChannelDown, RemoteKey.PreviousChannel, RemoteKey.Power,
        RemoteKey.Rewind, RemoteKey.PlayPause, RemoteKey.FastForward, RemoteKey.SkipBackward, RemoteKey.Stop,
        RemoteKey.SkipForward,
    ) + (0..9).mapNotNull { RemoteKey.digit(it) }
}
