package app.telemote.protocols.demotv

import app.telemote.core.Capability
import app.telemote.core.Command
import app.telemote.core.ControllerState
import app.telemote.core.DeviceId
import app.telemote.core.PairingInteraction
import app.telemote.core.RemoteKey
import app.telemote.core.TVApp
import app.telemote.core.TVChannel
import app.telemote.core.TVController
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVInput
import app.telemote.core.TVProtocol
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The virtual TV behind Demo TV mode (spec 8.4). It needs no network and reacts to every command
 * the way a TV does: power, volume and mute, channels and typed channel numbers, inputs, apps on a
 * home grid, playback, a quick settings menu and a search field the phone's keyboard types into.
 * The app draws its screen from [screen].
 *
 * Make one per demo device and keep it ([DemoTvStation] does): the session drives it as a
 * [TVController], and the Demo TV screen follows the same instance.
 *
 * @param scope runs the digit and display timers: the app's lifetime in production, a test's
 *   background scope in tests (virtual time).
 * @param timeSource measures playback positions; the screen reads positions with its marks.
 */
class DemoTvController(
    override val device: TVDevice,
    names: DemoTvNames,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) : TVController {
    private val lock = Mutex()
    private val machine = DemoTvMachine(DemoTvState(names))
    private var isConnected = false
    private val controllerStates = MutableStateFlow(machine.state.controllerState(isConnected = false))
    private val screens = MutableStateFlow(machine.state)
    private var digitTimer: Job? = null
    private var digitGeneration = 0
    private var hudTimer: Job? = null

    override val state: StateFlow<ControllerState> = controllerStates.asStateFlow()

    /** What the Demo TV shows, with every change. */
    val screen: StateFlow<DemoTvState> = screens.asStateFlow()

    /** The Demo TV needs no pairing: it connects at once, unless the caller was cancelled. */
    override suspend fun connect(pairing: PairingInteraction?) {
        currentCoroutineContext().ensureActive()
        lock.withLock {
            isConnected = true
            publish()
        }
    }

    /** Closes the connection; the TV keeps what it shows. */
    override suspend fun disconnect() {
        lock.withLock {
            isConnected = false
            publish()
        }
    }

    override suspend fun perform(command: Command) {
        lock.withLock {
            if (!isConnected) throw TVError.Unreachable
            val before = machine.state
            try {
                machine.perform(command, timeSource.markNow())
            } finally {
                didChange(before)
            }
        }
    }

    override suspend fun apps(): List<TVApp> = lock.withLock {
        if (!isConnected) throw TVError.Unreachable
        val names = machine.state.names
        DemoApp.entries.map { TVApp(id = it.id, name = names.name(it)) }
    }

    override suspend fun inputs(): List<TVInput> = lock.withLock {
        if (!isConnected) throw TVError.Unreachable
        val names = machine.state.names
        DemoInput.entries.map { TVInput(id = it.id, name = names.name(it)) }
    }

    override suspend fun channels(): List<TVChannel> = lock.withLock {
        if (!isConnected) throw TVError.Unreachable
        val names = machine.state.names
        DemoChannel.lineup.map { TVChannel(id = it.id, number = it.number.toString(), name = names.name(it.genre)) }
    }

    /** Uses [names] from now on: the app passes them in the user's language. */
    suspend fun setNames(names: DemoTvNames) {
        lock.withLock {
            if (names == machine.state.names) return
            machine.state = machine.state.copy(names = names)
            publish()
        }
    }

    // Timers

    /** Starts or stops the digit timer and the display timer after a change, then publishes it. */
    private fun didChange(before: DemoTvState) {
        val now = machine.state
        if (now.enteredDigits.isEmpty()) {
            digitTimer?.cancel()
            digitTimer = null
        } else if (now.enteredDigits != before.enteredDigits) {
            restartDigitTimer()
        }
        val hud = now.hud
        if (hud == null) {
            hudTimer?.cancel()
            hudTimer = null
        } else if (hud != before.hud) {
            restartHudTimer(hud.sequence)
        }
        publish()
    }

    private fun restartDigitTimer() {
        digitTimer?.cancel()
        digitGeneration += 1
        val generation = digitGeneration
        digitTimer = scope.launch {
            delay(DIGIT_TIMEOUT)
            lock.withLock { digitTimeoutElapsed(generation) }
        }
    }

    private fun digitTimeoutElapsed(generation: Int) {
        if (generation != digitGeneration || machine.state.enteredDigits.isEmpty()) return
        val before = machine.state
        machine.commitDigits()
        didChange(before)
    }

    private fun restartHudTimer(sequence: Int) {
        hudTimer?.cancel()
        hudTimer = scope.launch {
            delay(HUD_DURATION)
            lock.withLock { hudTimeElapsed(sequence) }
        }
    }

    private fun hudTimeElapsed(sequence: Int) {
        val before = machine.state
        machine.hideHud(sequence)
        if (machine.state != before) didChange(before)
    }

    private fun publish() {
        controllerStates.value = machine.state.controllerState(isConnected)
        screens.value = machine.state
    }

    companion object {
        /** The fixed identifier of the Demo TV. */
        val DEVICE_ID: DeviceId = DeviceId("demo-tv")

        /** What the Demo TV supports. */
        val CAPABILITIES: Set<Capability> = setOf(
            Capability.Dpad,
            Capability.Volume,
            Capability.AbsoluteVolume,
            Capability.Mute,
            Capability.Channel,
            Capability.Power,
            Capability.PowerOn,
            Capability.NumberPad,
            Capability.MediaTransport,
            Capability.Keyboard,
            Capability.Touchpad,
            Capability.AppList,
            Capability.AppLaunch,
            Capability.ChannelList,
            Capability.InputList,
            Capability.InputSwitch,
            Capability.ScreenOff,
        )

        /**
         * The keys the Demo TV accepts. None has a native press-and-hold, so the command engine
         * repeats arrows, volume and channel keys while they are held.
         */
        val SUPPORTED_KEYS: Set<RemoteKey> = setOf(
            RemoteKey.Up, RemoteKey.Down, RemoteKey.Left, RemoteKey.Right, RemoteKey.Select, RemoteKey.Back,
            RemoteKey.Home, RemoteKey.Menu, RemoteKey.Exit, RemoteKey.Info,
            RemoteKey.VolumeUp, RemoteKey.VolumeDown, RemoteKey.Mute,
            RemoteKey.ChannelUp, RemoteKey.ChannelDown, RemoteKey.PreviousChannel,
            RemoteKey.Power, RemoteKey.PowerOff, RemoteKey.PowerOn, RemoteKey.Input, RemoteKey.Search,
            RemoteKey.Play, RemoteKey.Pause, RemoteKey.PlayPause, RemoteKey.Stop, RemoteKey.Rewind,
            RemoteKey.FastForward, RemoteKey.SkipBackward, RemoteKey.SkipForward,
        ) + (0..9).mapNotNull { RemoteKey.digit(it) }

        /** How long the TV waits for another digit before it tunes a typed channel number. */
        val DIGIT_TIMEOUT: Duration = 2.seconds

        /** How long the volume, channel, input and playback displays stay on screen. */
        val HUD_DURATION: Duration = 3.seconds

        /** The Demo TV's device record for the TV list. [name] is shown to the user: pass it localized. */
        fun makeDevice(name: String): TVDevice =
            TVDevice(
                id = DEVICE_ID,
                tvProtocol = TVProtocol.Demo,
                name = name,
                host = "demo.invalid",
                capabilities = CAPABILITIES,
            )
    }
}
