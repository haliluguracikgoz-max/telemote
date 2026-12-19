package app.telemote.core

import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.ContinuationInterceptor
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns the single foreground session: the active TV, its controller and its command engine.
 *
 * - Connects through the [TVControllerFactory], after checking the [KillSwitchProvider].
 * - Reconnects with [ExponentialBackoff] when the connection drops (not right after the user
 *   switched the TV off), and shows the TV as asleep when it stops answering.
 * - A paired TV stays paired (#21): in the foreground the session keeps trying a TV that does not
 *   answer, the delay growing to the backoff's maximum, until it answers. Only a refusal of the
 *   stored pairing stops it ([SessionState.needsPairing]). It never deletes stored secrets.
 * - A TV that does not answer but still announces itself ([TVPresence]) is on and cannot be reached:
 *   it shows as [ConnectionState.Failed] with [TVError.Unreachable] instead of asleep, and the session
 *   tries again every [Configuration.awakeRetryInterval] (#28).
 * - A TV that refuses the connection is starting up, unless it was just switched off: it shows as
 *   reconnecting and is tried as often, for up to [Configuration.startupWindow]. Only then it shows as
 *   failed with [TVError.ConnectionRefused].
 * - A prompt the TV shows during an automatic reconnect (Allow) is published as
 *   [ConnectionState.Pairing], and the session waits for the answer. It never asks again by itself:
 *   when nobody answers ([TVError.PairingTimedOut]), it stops until the user tries again.
 * - Closes the connection after [Configuration.backgroundTimeout] in the background, tries nothing
 *   there, and reconnects at once on foreground or after [networkDidChange]: stored credentials, no
 *   backoff before the first attempt.
 * - Wakes a sleeping TV through the [TVWaker] ([wake], or power on while asleep), then retries for a
 *   bounded time.
 * - Sends commands in order through a [CommandEngine]; a command sent while a reconnect is in
 *   progress waits up to [Configuration.commandGracePeriod].
 * - After each connect, saves what the TV reported about itself ([TVController.refreshedDevice]: MAC
 *   address, model...) into the session's device, so Wake TV can use it, and into [devices].
 *
 * The app calls [enterBackground] and [enterForeground] from the process lifecycle, and
 * [networkDidChange] from its network callback.
 *
 * Like the iOS actor, the manager runs its work one piece at a time on a serial view of [scope]'s
 * dispatcher, interleaving only where it suspends. Its connection runs, timers and observers live
 * in [scope] (with a supervisor job), which also gives them their timing. In the app, pass a scope
 * that lives as long as the process, on `Dispatchers.Default`; in tests, the test's `backgroundScope`
 * and `testScheduler.timeSource` for virtual time. [send], [keyDown] and [keyUp] stay in the caller's
 * coroutine, so a tap goes straight to the command engine.
 */
class SessionManager(
    internal val factory: TVControllerFactory,
    internal val killSwitches: KillSwitchProvider,
    scope: CoroutineScope,
    internal val waker: TVWaker? = null,
    /** Where reports of the TVs about themselves are saved. */
    internal val devices: DeviceRepository? = null,
    /** Without it every TV that does not answer looks asleep. */
    internal val presence: TVPresence? = null,
    /**
     * Tells how long ago something was. In the app it goes on while the phone is in deep sleep
     * (`BootTimeSource` in `:core-android`); every delay stands still then.
     */
    internal val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
    internal val configuration: Configuration = Configuration(),
) {
    data class Configuration(
        val backoff: ExponentialBackoff = ExponentialBackoff(),
        /** Connection attempts before the TV is shown as asleep (or failed). */
        val maximumReconnectAttempts: Int = 6,
        /**
         * After those attempts, keep trying a TV that does not answer while the app is in the
         * foreground, the delay growing to the backoff's maximum, until it answers: a paired TV stays
         * paired and reconnects by itself (#21). A refusal of the stored pairing stops it.
         */
        val keepsTrying: Boolean = true,
        /**
         * A TV that does not answer but announces itself ([TVPresence]) is on. It is shown as
         * unreachable not sooner than this after the connection was lost or the connect began: until
         * then it may be a hiccup.
         */
        val unreachableDelay: Duration = 8.seconds,
        /**
         * A TV that refuses the connection is starting up: it is on the network before the service
         * that accepts connections. It is shown as reconnecting for this long, and only then as failed
         * with [TVError.ConnectionRefused].
         */
        val startupWindow: Duration = 120.seconds,
        /**
         * The longest pause between attempts while the TV is on, because it announces itself or starts
         * up, instead of the growing backoff: the next attempt should come soon after the moment when
         * the TV can be reached.
         */
        val awakeRetryInterval: Duration = 3.seconds,
        /** How long the connection stays open in the background. */
        val backgroundTimeout: Duration = 300.seconds,
        /** After a wake signal, how long to keep trying to connect, and how often. */
        val wakeRetryWindow: Duration = 25.seconds,
        val wakeRetryInterval: Duration = 2.seconds,
        /** How long a command waits for a reconnect in progress before it fails. */
        val commandGracePeriod: Duration = 2.seconds,
        /**
         * Also wake the TV when [connect] or a foreground reconnect finds it asleep. Off by default:
         * the UI offers "Wake TV" instead of switching a TV on by surprise.
         */
        val wakesOnConnect: Boolean = false,
        val keyRepeat: KeyRepeatTiming = KeyRepeatTiming(),
    )

    /** The serial view of the scope's dispatcher that every piece of the manager's work runs on. */
    internal val serial: CoroutineDispatcher =
        ((scope.coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher) ?: Dispatchers.Default)
            .limitedParallelism(1)

    internal val scope: CoroutineScope =
        CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]) + serial)

    private val mutableState = MutableStateFlow(SessionState.IDLE)
    private val activeEngine = AtomicReference<CommandEngine?>(null)

    internal var session: Session? = null
    private var generation = 0
    private var nextSessionId = 0
    internal var isInBackground = false
    private var backgroundSince: ComparableTimeMark? = null
    private var backgroundTimer: Job? = null

    // State

    /** The session state for the UI: collect it for every change. */
    val state: StateFlow<SessionState> = mutableState.asStateFlow()

    // Choosing a TV

    /**
     * Makes [device] the active TV and connects to it, pairing through [pairing] when the TV asks.
     * The previous TV's session is closed first. Returns once connected; otherwise throws why
     * ([TVError.DisabledRemotely], [TVError.PairingRequired], [TVError.Unreachable] when the TV does
     * not answer...), and the state shows it too. Without [pairing] this can take a while: several
     * attempts, and up to [Configuration.startupWindow] for a TV that starts up. Cancelling the caller
     * (the pairing screen closed) stops the attempt.
     */
    suspend fun connect(device: TVDevice, pairing: PairingInteraction? = null) {
        startAndAwait {
            generation += 1
            val request = generation
            val current = session
            val id: Int
            if (current != null && current.device.id == device.id && current.device.hasSameEndpoint(device)) {
                if (current.phase == Phase.Connected) return@startAndAwait null
                current.device = DeviceMatching.filling(device, current.device)
                id = current.id
            } else {
                endSession()
                if (generation != request) throw TVError.Cancelled
                id = beginSession(device, request)
            }
            session?.poweredOffAt = null
            startRun(Run.Initial(pairing), id) ?: throw TVError.Cancelled
        }
    }

    /**
     * A new controller for a pairing flow, not connected yet. Hand it to the pairing screen, and to
     * [adopt] once paired. Throws [TVError.DisabledRemotely] when the TV's protocol is switched off
     * and [TVError.Unsupported] when no adapter knows the TV.
     */
    suspend fun makePairingController(device: TVDevice): TVController {
        if (isSwitchedOff(device.tvProtocol)) throw TVError.DisabledRemotely
        return makeController(device)
    }

    /**
     * Makes the TV of [controller], which a pairing flow connected, the active TV and keeps that
     * connection: the controller is not connected again, so the TV shows no second prompt. The
     * previous TV's session is closed first. A controller that lost its connection meanwhile is
     * connected again, without pairing. Returns once connected; otherwise throws like [connect]. When
     * the protocol is switched off remotely, the controller is disconnected and this throws
     * [TVError.DisabledRemotely]. The state shows the TV as saved in [devices] (custom name, room)
     * when it is saved there; otherwise `controller.device`, and then pass the saved copy to
     * [update].
     */
    suspend fun adopt(controller: TVController) {
        startAndAwait {
            generation += 1
            val request = generation
            val current = session
            val id: Int
            if (current != null && current.controller === controller) {
                if (current.phase == Phase.Connected) return@startAndAwait null
                id = current.id
            } else {
                endSession()
                if (generation != request) {
                    controller.close()
                    throw TVError.Cancelled
                }
                id = makeSession(controller, savedCopy(controller.device))
            }
            startRun(Run.Adopt, id) ?: throw TVError.Cancelled
        }
    }

    /** Ends the session: closes the connection and clears the active TV. */
    suspend fun disconnect() {
        isolated {
            generation += 1
            endSession()
        }
    }

    /**
     * Keeps the active TV's details (name, room) fresh after an edit. What the TV reported about
     * itself (MAC address, model...) stays when [device] lacks it.
     */
    suspend fun update(device: TVDevice) {
        isolated {
            val current = session ?: return@isolated
            if (current.device.id != device.id || !current.device.hasSameEndpoint(device)) return@isolated
            current.device = DeviceMatching.filling(device, current.device)
            publish()
        }
    }

    // App lifecycle

    /**
     * The app moved to the background. The connection stays open for
     * [Configuration.backgroundTimeout]; a TV that does not answer is not tried until the foreground.
     */
    suspend fun enterBackground() {
        isolated {
            if (isInBackground) return@isolated
            isInBackground = true
            stopKeepingTrying()
            forgetPresence()
            backgroundSince = timeSource.markNow()
            backgroundTimer?.cancel()
            val timeout = configuration.backgroundTimeout
            backgroundTimer = scope.launch {
                delay(timeout)
                withContext(NonCancellable) { backgroundTimeoutElapsed() }
            }
        }
    }

    /**
     * The app is in the foreground again: reconnects at once when the connection was closed or lost,
     * re-checks a TV that looked asleep, and cuts the backoff of a reconnect short, but never takes
     * away a prompt the TV shows (Allow). After [Configuration.backgroundTimeout] or longer, a connection
     * or an attempt that is still there starts over too: the phone slept, and every timer with it.
     * Returns once the reconnect has started.
     */
    suspend fun enterForeground() {
        isolated {
            val wasAwayLong = backgroundSince?.let { it.elapsedNow() >= configuration.backgroundTimeout } == true
            isInBackground = false
            backgroundSince = null
            backgroundTimer?.cancel()
            backgroundTimer = null
            val before = session
            // The time away says nothing about how long the TV takes to start up.
            before?.startup = null
            if (before != null && wasAwayLong) {
                // A TV switched off from the app before that may be on again.
                before.announcements = Announcements.Unknown
                if (before.phase == Phase.Connected) {
                    // The app was frozen before the timer could close the connection, which is most
                    // likely dead by now: start over.
                    stopConnection(before.id, Phase.Suspended)
                }
            }
            val current = session ?: return@isolated
            val startsOver = current.phase.resumesOnForeground || current.isReconnectingAfterDrop ||
                (wasAwayLong && current.isConnectingWithoutPairing)
            if (isInBackground || current.isWaitingForAnswerOnTV || !startsOver) return@isolated
            startRun(Run.Resume, current.id)
        }
    }

    /**
     * The device's network changed (a Wi-Fi network joined or switched, a network back after a
     * loss): a TV that does not answer, or that is reconnecting after a drop, is tried again at once.
     * A connected TV is left alone (its adapter notices a dead connection), and so is a prompt the TV
     * shows; nothing happens in the background. Returns once the reconnect has started.
     */
    suspend fun networkDidChange() {
        isolated {
            val current = session ?: return@isolated
            if (isInBackground || current.isWaitingForAnswerOnTV ||
                !(current.phase.isWorthRetrying || current.isReconnectingAfterDrop)
            ) {
                return@isolated
            }
            startRun(Run.Resume, current.id)
        }
    }

    // Retrying, waking and kill switches

    /**
     * Tries the active TV again now (a "Try again" button). Returns once connected. When the caller
     * stops waiting, the session goes on by itself: a screen that closes never leaves the TV
     * disconnected (#21).
     */
    suspend fun reconnect() {
        startAndAwait(endsWithCaller = false) {
            val current = session ?: throw TVError.Unreachable
            if (current.phase == Phase.Connected) return@startAndAwait null
            startRun(Run.Resume, current.id) ?: throw TVError.Cancelled
        }
    }

    /**
     * Wakes the active TV through the [TVWaker] and reconnects, retrying for
     * [Configuration.wakeRetryWindow], or longer while the TV starts up. Throws [TVError.Unsupported]
     * when the TV has no MAC address or there is no waker, [TVError.ConnectionRefused] when the TV
     * never finishes starting up, and [TVError.Unreachable] when it still does not answer: the state
     * then shows it asleep, or failed with [TVError.Unreachable] when it announces itself.
     */
    suspend fun wake() {
        startAndAwait {
            val current = session ?: throw TVError.Unreachable
            if (current.phase == Phase.Connected) return@startAndAwait null
            if (current.device.macAddress == null || waker == null) throw TVError.Unsupported
            current.poweredOffAt = null
            startRun(Run.Wake, current.id) ?: throw TVError.Cancelled
        }
    }

    /**
     * Re-checks the kill switches (after a config refresh): closes the session when its protocol is
     * now disabled, and reconnects when it is enabled again.
     */
    suspend fun killSwitchesDidChange() {
        isolated {
            val current = session ?: return@isolated
            val isDisabled = isSwitchedOff(current.device.tvProtocol)
            val latest = session?.takeIf { it.id == current.id } ?: return@isolated
            val isStoppedByKillSwitch = latest.phase == Phase.Failed(TVError.DisabledRemotely)
            if (isDisabled && !isStoppedByKillSwitch) {
                stopConnection(latest.id, Phase.Failed(TVError.DisabledRemotely))
            } else if (!isDisabled && isStoppedByKillSwitch && !isInBackground) {
                startRun(Run.Resume, latest.id)
            }
        }
    }

    // Commands

    /**
     * Sends one command to the active TV, in order with every other command. Power commands go
     * through the session: power on (or the power key) wakes a TV that is not connected.
     */
    suspend fun send(command: Command) {
        if (command.powerIntent != null) {
            sendPower(command)
            return
        }
        val engine = activeEngine.get() ?: throw TVError.Unreachable
        engine.send(command)
    }

    /** Starts pressing a key: native hold or repeated taps (see [CommandEngine.keyDown]). */
    suspend fun keyDown(key: RemoteKey) {
        val tap = Command.Key(key, KeyAction.Tap)
        if (tap.powerIntent != null) {
            sendPower(tap)
            return
        }
        val engine = activeEngine.get() ?: throw TVError.Unreachable
        engine.keyDown(key)
    }

    /** Stops pressing a key (see [CommandEngine.keyUp]). */
    suspend fun keyUp(key: RemoteKey) {
        if (Command.Key(key, KeyAction.Tap).powerIntent != null) return
        val engine = activeEngine.get() ?: return
        engine.keyUp(key)
    }

    /** Installed apps of the connected TV. */
    suspend fun apps(): List<TVApp> {
        val controller = connectedController()
        return tvErrors { controller.apps() }
    }

    /** Inputs of the connected TV. */
    suspend fun inputs(): List<TVInput> {
        val controller = connectedController()
        return tvErrors { controller.inputs() }
    }

    /** Channels of the connected TV. */
    suspend fun channels(): List<TVChannel> {
        val controller = connectedController()
        return tvErrors { controller.channels() }
    }

    // Internals shared with the connection runs

    /** Runs [block] on the serial dispatcher, like a call into the iOS actor. */
    internal suspend fun <T> isolated(block: suspend CoroutineScope.() -> T): T = withContext(serial, block)

    /**
     * Sends the session state to subscribers (when it changed) and opens or closes the command gate
     * to match.
     */
    internal fun publish() {
        val current = session
        if (current == null) {
            mutableState.value = SessionState.IDLE
            return
        }
        current.gate.set(current.phase.gateStatus)
        mutableState.value = SessionState(current.device, current.snapshot)
    }

    /**
     * Runs [start] on the serial dispatcher and waits for the run it returns (none: nothing to wait
     * for). A caller cancelled while [start] runs, even on its way back when [isolated] drops the
     * result, still cancels the run, as on iOS. Without [endsWithCaller] only the wait ends, and the
     * run goes on.
     */
    private suspend fun startAndAwait(
        endsWithCaller: Boolean = true,
        start: suspend CoroutineScope.() -> Deferred<Unit>?,
    ) {
        var started: Deferred<Unit>? = null
        try {
            isolated { start().also { started = it } }
        } catch (error: CancellationException) {
            if (endsWithCaller) started?.cancel()
            throw error
        }
        awaitRun(started ?: return, endsWithCaller)
    }

    /** Waits for a run. With [endsWithCaller], cancelling the caller cancels the run too. */
    private suspend fun awaitRun(run: Deferred<Unit>, endsWithCaller: Boolean) {
        try {
            run.await()
        } catch (error: CancellationException) {
            if (!currentCoroutineContext().isActive) {
                if (endsWithCaller) run.cancel()
                throw error
            }
            // The run was stopped by another one.
            throw TVError.Cancelled
        } catch (error: Exception) {
            throw error.asTVError()
        }
    }

    /** The kill switch for [tvProtocol]; a provider that fails leaves the protocol on. */
    internal suspend fun isSwitchedOff(tvProtocol: TVProtocol): Boolean = try {
        killSwitches.isDisabled(tvProtocol)
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        false
    }

    private suspend fun beginSession(device: TVDevice, request: Int): Int {
        val controller = makeController(device)
        if (generation != request) {
            controller.close()
            throw TVError.Cancelled
        }
        return makeSession(controller, device)
    }

    private suspend fun makeController(device: TVDevice): TVController = try {
        factory.makeController(device)
    } catch (error: TVError) {
        throw error
    } catch (error: CancellationException) {
        currentCoroutineContext().ensureActive()
        throw TVError.Cancelled
    } catch (_: Exception) {
        // No adapter knows this TV.
        throw TVError.Unsupported
    }

    /**
     * [device] as saved in [devices] (the user's name and room) when it is saved at the same
     * address, with what [device] knows filling the gaps; otherwise [device].
     */
    private fun savedCopy(device: TVDevice): TVDevice {
        val saved = devices?.saved?.value?.device(device.id)
        if (saved == null || !saved.hasSameEndpoint(device)) return device
        return DeviceMatching.filling(saved, device)
    }

    private fun makeSession(controller: TVController, device: TVDevice): Int {
        nextSessionId += 1
        val id = nextSessionId
        val gate = ConnectionGate(ConnectionGate.Status.Waiting)
        val engine = CommandEngine(
            controller = controller,
            gate = gate,
            scope = scope,
            timeSource = timeSource,
            timing = configuration.keyRepeat,
            gracePeriod = configuration.commandGracePeriod,
        )
        val created = Session(id, device, controller, engine, gate)
        session = created
        created.observer = observe(controller, id)
        activeEngine.set(engine)
        publish()
        return id
    }

    private suspend fun endSession() {
        val ending = session ?: return
        session = null
        activeEngine.set(null)
        ending.gate.set(ConnectionGate.Status.Closed(TVError.Cancelled))
        ending.observer?.cancel()
        ending.run?.cancel()
        ending.presenceQuestion?.cancel()
        publish()
        ending.engine.cancelHolds()
        ending.controller.close()
    }

    private suspend fun backgroundTimeoutElapsed() {
        backgroundTimer = null
        val current = session ?: return
        if (!isInBackground) return
        stopConnection(current.id, Phase.Suspended)
    }

    private sealed interface PowerAction {
        data object Wake : PowerAction

        data object Reconnect : PowerAction

        class Send(val session: Session) : PowerAction
    }

    private suspend fun sendPower(command: Command) {
        val intent = command.powerIntent ?: throw TVError.Unreachable
        val action = isolated {
            val current = session ?: throw TVError.Unreachable
            if (current.phase.wantsWake(intent)) {
                return@isolated if (current.device.macAddress != null && waker != null) {
                    PowerAction.Wake
                } else {
                    PowerAction.Reconnect
                }
            }
            if (current.phase != Phase.Connected && !current.phase.isConnecting) throw current.phase.commandError
            if (intent != PowerIntent.On) current.poweredOffAt = timeSource.markNow()
            PowerAction.Send(current)
        }
        when (action) {
            PowerAction.Wake -> wake()
            PowerAction.Reconnect -> reconnect()
            is PowerAction.Send -> try {
                action.session.engine.send(command)
            } catch (error: Throwable) {
                if (intent != PowerIntent.On) {
                    withContext(serial + NonCancellable) {
                        if (session?.id == action.session.id) session?.poweredOffAt = null
                    }
                }
                throw error
            }
        }
    }

    private suspend fun connectedController(): TVController = isolated {
        val current = session ?: throw TVError.Unreachable
        if (current.phase != Phase.Connected) throw current.phase.commandError
        current.controller
    }
}
