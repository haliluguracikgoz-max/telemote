// Ported from ios/Packages/Features/Sources/RemoteFeature/RemoteScreenModel.swift and its Presses,
// Panel and Source extensions. The App Store rating prompt (ReviewPrompter) has no twin: the Android
// app never asks for a rating until the owner approves Play In-App Review (ADR 0005).
package app.telemote.features.remote

import androidx.lifecycle.ViewModel
import app.telemote.core.Capability
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.RemoteKey
import app.telemote.core.SessionState
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVInput
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The remote screen: which controls to show, what each press sends, the connection chip and the error
 * toast. What it shows comes from the TV's [ControllerState].
 *
 * Wire each key's button to [press] (finger down and up) and [activate] (the button's action, which
 * TalkBack, Switch Access and hardware keys trigger too). Call [releaseAll] when the screen goes away
 * or the app leaves the foreground. Commands reach the [RemoteCommandSink] one at a time, in the order
 * they were pressed. Call everything from the main thread.
 *
 * ```kotlin
 * val remote = RemoteViewModel(device, sink = SessionCommandSink(sessions))
 * LaunchedEffect(remote) { remote.followSession(sessions.state) }
 * RemoteScreen(remote)
 * ```
 *
 * @param controller the TV's current snapshot; later ones come through [apply], [follow] or
 *   [followSession].
 * @param scope where commands, timers and the Source list's request run; tests pass a scope on virtual
 *   time. It is cancelled when the view model is cleared.
 */
class RemoteViewModel(
    device: TVDevice,
    controller: ControllerState = ControllerState(),
    private val sink: RemoteCommandSink,
    val timing: RemoteTiming = RemoteTiming(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ViewModel(scope) {
    private val mutableState = MutableStateFlow(
        RemoteScreenState(
            device = device,
            controller = controller,
            controls = makeControls(device, controller.supportedKeys, controller.capabilities),
            reportedCapabilities = controller.capabilities,
        ),
    )

    /** What the screen shows. */
    val state: StateFlow<RemoteScreenState> = mutableState.asStateFlow()

    /** Called when the user picks something that leaves the remote: troubleshooting or pairing. */
    var onRoute: ((RemoteRoute) -> Unit)? = null

    private val current: RemoteScreenState get() = mutableState.value
    private var reportedKeys: Set<RemoteKey> = controller.supportedKeys
    private val cycles = HashMap<RemoteKey, PressCycle>()
    private var nextCycleId = 0
    private val pending = ArrayDeque<QueuedCommand>()
    private var drainJob: Job? = null
    private var activityJob: Job? = null
    private var inputsJob: Job? = null
    private var toastTimeout: Job? = null
    private var nextToastId = 1

    /** Presses whose finger is down or whose activation may still arrive (tests). */
    internal val pressesInProgress: Int get() = cycles.size

    // Following the TV

    /** Applies a new snapshot from the TV. */
    fun apply(newState: ControllerState) {
        // A toast the panel kept hidden must not turn up once the panel is gone.
        val wasToastHidden = current.toast != current.visibleToast
        if (newState.supportedKeys.isNotEmpty()) {
            reportedKeys = newState.supportedKeys
        }
        mutableState.update { state ->
            val capabilities = newState.capabilities.takeIf { it.isNotEmpty() } ?: state.reportedCapabilities
            state.copy(controller = newState, reportedCapabilities = capabilities)
        }
        refreshControls()
        val saysUnreachable = current.toast?.issue == RemoteIssue.Unreachable
        if (wasToastHidden || (saysUnreachable && newState.connection == ConnectionState.Connected)) {
            dismissToast()
        }
        if (current.availability != RemoteAvailability.Ready) {
            releaseAll()
        }
    }

    /** Keeps the TV's details current (name, room, saved capabilities and keys). Ignores other TVs. */
    fun update(newDevice: TVDevice) {
        if (newDevice.id != current.device.id || newDevice == current.device) return
        mutableState.update { it.copy(device = newDevice) }
        refreshControls()
    }

    /** Applies every snapshot until [states] completes (run it in the screen's effect). */
    suspend fun follow(states: Flow<ControllerState>) {
        states.collect { apply(it) }
    }

    /** Follows the app's session (the session manager's state), for this TV only. */
    suspend fun followSession(sessions: Flow<SessionState>) {
        sessions.collect { session ->
            val sessionDevice = session.device ?: return@collect
            if (sessionDevice.id != current.device.id) return@collect
            update(sessionDevice)
            apply(session.controller)
        }
    }

    // Keys

    /**
     * The finger landed on (`true`) or left (`false`) a key. Repeating keys start at once; keys the TV
     * holds natively become a long press after [RemoteTiming.longPressDelay].
     */
    fun press(key: RemoteKey, isPressed: Boolean) {
        if (isPressed) pressBegan(key) else pressEnded(key)
    }

    /**
     * The key's button was activated: the finger lifted on it, or TalkBack, Switch Access or a hardware
     * key pressed it. Sends a tap, unless the press itself already sent the key.
     */
    fun activate(key: RemoteKey) {
        if (!current.canPress(key)) return
        val cycle = cycles[key]
        if (cycle == null || cycle.isActivated) {
            enqueue(QueuedCommand.Tap(key))
            return
        }
        cycle.isActivated = true
        if (cycle.behavior == PressBehavior.LongPress && !cycle.isHeld) {
            cycle.longPressTimer?.cancel()
            cycle.longPressTimer = null
            enqueue(QueuedCommand.Tap(key))
        }
        if (!cycle.isFingerDown) {
            cycle.graceTimer?.cancel()
            cycles.remove(key)
        }
    }

    /**
     * Ends every press in progress, so no key stays held: call it when the screen goes away or the app
     * leaves the foreground.
     */
    fun releaseAll() {
        for (key in cycles.keys.toList()) {
            endCycle(key)
        }
    }

    // Buttons other than keys

    /** The power button's action: the key, or waking the TV. */
    fun activatePowerButton() {
        when (val power = current.powerButton) {
            is PowerButton.Key -> activate(power.key)
            PowerButton.Wake -> wakeTv()
            null -> Unit
        }
    }

    /** The connection chip's button. */
    fun performChipAction() {
        when (current.chip.action) {
            ConnectionChip.Action.Wake -> wakeTv()
            ConnectionChip.Action.Reconnect -> reconnect()
            ConnectionChip.Action.PairAgain -> onRoute?.invoke(RemoteRoute.PairAgain(current.device.id))
            ConnectionChip.Action.Troubleshoot -> troubleshoot()
            null -> Unit
        }
    }

    /** The toast's button: troubleshooting or pairing, then the toast goes away. */
    fun performToastAction() {
        val toast = current.toast ?: return
        val action = toast.action ?: return
        dismissToast()
        when (action) {
            RemoteIssueAction.Troubleshoot ->
                onRoute?.invoke(RemoteRoute.Troubleshooting(current.device.tvProtocol, toast.error))
            RemoteIssueAction.PairAgain -> onRoute?.invoke(RemoteRoute.PairAgain(current.device.id))
        }
    }

    fun dismissToast() {
        toastTimeout?.cancel()
        toastTimeout = null
        mutableState.update { it.copy(toast = null) }
    }

    /** Keeps toasts until they are dismissed: pass true while TalkBack is running. */
    fun setKeepsToastsVisible(keeps: Boolean) {
        if (keeps == current.keepsToastsVisible) return
        mutableState.update { it.copy(keepsToastsVisible = keeps) }
        scheduleToastTimeout()
    }

    /** Shows or hides the number pad in place of the D-pad. */
    fun toggleNumberPad() {
        if (!current.controls.hasNumberPad) return
        mutableState.update { it.copy(isNumberPadShown = !it.isNumberPadShown) }
    }

    /** Wakes the TV (Wake-on-LAN, then reconnect). Does nothing when it cannot be woken. */
    fun wakeTv() {
        if (!current.canWake || current.isWaking) return
        mutableState.update { it.copy(isWaking = true) }
        runActivity({ it.wake() }) { state -> state.copy(isWaking = false) }
    }

    /** Tries to connect again now. */
    fun reconnect() {
        if (current.isReconnecting) return
        mutableState.update { it.copy(isReconnecting = true) }
        runActivity({ it.reconnect() }) { state -> state.copy(isReconnecting = false) }
    }

    /**
     * The panel's main button: wake, reconnect, pair again or troubleshoot. While the TV prompts, there
     * is none: the user answers on the TV.
     */
    fun performPanelAction() {
        when (current.panel?.action) {
            ConnectionChip.Action.Wake -> wakeTv()
            ConnectionChip.Action.Reconnect -> reconnect()
            ConnectionChip.Action.PairAgain -> onRoute?.invoke(RemoteRoute.PairAgain(current.device.id))
            ConnectionChip.Action.Troubleshoot -> troubleshoot()
            null -> Unit
        }
    }

    /** Opens the troubleshooting center for this TV and its current failure. */
    fun troubleshoot() {
        onRoute?.invoke(RemoteRoute.Troubleshooting(current.device.tvProtocol, current.controller.connection.failure))
    }

    // The Source key (#27): the TV's own Source key, or the list of the TV's inputs.

    /**
     * The Source key was pressed. It sends the TV's own Source key and stays on the remote, or it shows
     * the TV's inputs ([RemoteScreenState.inputPicker]).
     */
    fun activateSourceButton() {
        when (val source = current.sourceButton) {
            SourceButton.Key -> pressSourceKey()
            is SourceButton.InputList -> {
                mutableState.update {
                    it.copy(inputPicker = InputPicker(InputPicker.Content.Loading, offersSourceKey = source.hasSourceKey))
                }
                loadInputs()
            }
            null -> Unit
        }
    }

    /** Asks the TV for its inputs again: the list's Try Again. */
    fun reloadInputs() {
        val picker = current.inputPicker ?: return
        mutableState.update { it.copy(inputPicker = picker.copy(content = InputPicker.Content.Loading)) }
        loadInputs()
    }

    /** Closes the list and switches the TV to [input]. A failure gives the error haptic and a toast, like a key press. */
    fun chooseInput(input: TVInput) {
        if (current.inputPicker == null) return
        closeSourceList()
        if (current.availability != RemoteAvailability.Ready) return
        enqueue(QueuedCommand.SwitchInput(input.id))
    }

    /** Closes the list and presses the TV's own Source key instead. */
    fun useTvSourceKey() {
        if (current.inputPicker?.offersSourceKey != true) return
        closeSourceList()
        pressSourceKey()
    }

    /** Closes the list: the user dismissed it, or the TV can no longer be reached. */
    fun closeSourceList() {
        inputsJob?.cancel()
        inputsJob = null
        if (current.inputPicker != null) {
            mutableState.update { it.copy(inputPicker = null) }
        }
    }

    /**
     * Sends the TV's Source key like any key (press haptic, failure toast) and changes nothing else on
     * the remote, except that the D-pad replaces the number pad: whatever the TV shows (its source list,
     * its connected devices, the next input), the user answers it on the TV with the D-pad and OK.
     */
    private fun pressSourceKey() {
        if (current.isNumberPadShown) {
            toggleNumberPad()
        }
        activate(RemoteKey.Input)
    }

    private fun loadInputs() {
        inputsJob?.cancel()
        inputsJob = scope.launch {
            val result = try {
                Result.success(sink.inputs())
            } catch (error: Throwable) {
                Result.failure(sinkError(error))
            }
            if (!isActive) return@launch
            inputsLoaded(result)
        }
    }

    /**
     * A failure shows in the list, with Try Again, and plays the error haptic (through
     * [RemoteScreenState.failureCount]): a toast would be hidden behind the list.
     */
    private fun inputsLoaded(result: Result<List<TVInput>>) {
        inputsJob = null
        val picker = current.inputPicker ?: return
        val content = result.fold(
            onSuccess = { InputPicker.Content.Inputs(InputPicker.listing(it)) },
            // The list is still waiting, so even a cancellation the TV reports is a failure here.
            onFailure = { error ->
                val issue = (error as? TVError)?.let { RemoteIssue.of(it) }
                InputPicker.Content.Failed(issue ?: RemoteIssue.Unreachable)
            },
        )
        mutableState.update { state ->
            state.copy(
                inputPicker = picker.copy(content = content),
                failureCount = if (content is InputPicker.Content.Failed) state.failureCount + 1 else state.failureCount,
            )
        }
    }

    // Presses

    private fun pressBegan(key: RemoteKey) {
        if (!current.canPress(key)) return
        // A second press without a touch-up for the first: finish the first.
        endCycle(key)
        val behavior = current.behavior(key)
        if (behavior == PressBehavior.Tap) return
        nextCycleId += 1
        val cycle = PressCycle(nextCycleId, behavior)
        if (behavior == PressBehavior.Repeating) {
            cycle.isHeld = true
            enqueue(QueuedCommand.Hold(key))
        } else {
            val id = cycle.id
            cycle.longPressTimer = schedule(timing.longPressDelay) { longPressElapsed(key, id) }
        }
        cycles[key] = cycle
    }

    private fun pressEnded(key: RemoteKey) {
        val cycle = cycles[key] ?: return
        if (!cycle.isFingerDown) return
        cycle.isFingerDown = false
        cycle.longPressTimer?.cancel()
        cycle.longPressTimer = null
        if (cycle.isHeld) {
            enqueue(QueuedCommand.Release(key))
        }
        if (cycle.isActivated) {
            cycles.remove(key)
            return
        }
        // The button's action may still arrive (the finger lifted on the key): it sends the tap of a
        // short press and is ignored after a hold. If it never comes, the press was cancelled.
        val id = cycle.id
        cycle.graceTimer = schedule(timing.activationGrace) { activationGraceElapsed(key, id) }
    }

    private fun longPressElapsed(key: RemoteKey, id: Int) {
        val cycle = cycles[key] ?: return
        if (cycle.id != id || !cycle.isFingerDown || cycle.isHeld || cycle.isActivated) return
        cycle.isHeld = true
        cycle.longPressTimer = null
        mutableState.update { it.copy(longPressCount = it.longPressCount + 1) }
        enqueue(QueuedCommand.Hold(key))
    }

    private fun activationGraceElapsed(key: RemoteKey, id: Int) {
        if (cycles[key]?.id == id) {
            cycles.remove(key)
        }
    }

    private fun endCycle(key: RemoteKey) {
        val cycle = cycles.remove(key) ?: return
        cycle.longPressTimer?.cancel()
        cycle.graceTimer?.cancel()
        if (cycle.isHeld && cycle.isFingerDown) {
            enqueue(QueuedCommand.Release(key))
        }
    }

    // Sending

    /** Queues [command] behind every earlier one. */
    private fun enqueue(command: QueuedCommand) {
        if (!command.isRelease && pending.size >= timing.maximumBacklog) return
        pending.addLast(command)
        // On the main thread the drain may run to its end inside `launch`: check the job, not a flag.
        if (drainJob?.isActive == true) return
        drainJob = scope.launch { drain() }
    }

    private suspend fun drain() {
        while (pending.isNotEmpty()) {
            val command = pending.removeFirst()
            val failure = try {
                command.send(sink)
                null
            } catch (error: Throwable) {
                sinkError(error)
            }
            if (failure != null) {
                report(failure, command.toastOrigin)
            }
        }
    }

    private fun runActivity(
        operation: suspend (RemoteCommandSink) -> Unit,
        finish: (RemoteScreenState) -> RemoteScreenState,
    ) {
        activityJob = scope.launch {
            val failure = try {
                operation(sink)
                null
            } catch (error: Throwable) {
                sinkError(error)
            }
            mutableState.update(finish)
            if (failure != null) {
                report(failure)
            }
        }
    }

    /** A failed command: an error haptic (through [RemoteScreenState.failureCount]) and a toast. */
    private fun report(error: TVError, origin: RemoteToast.Origin = RemoteToast.Origin.Command) {
        val issue = RemoteIssue.of(error) ?: return
        if (issue.dropsQueuedCommands) {
            pending.removeAll { !it.isRelease }
        }
        val next = RemoteToast(nextToastId, issue, error, origin)
        val shown = current.toast
        val toast = if (shown != null && shown.message == next.message) {
            RemoteToast(shown.id, issue, error, origin)
        } else {
            nextToastId += 1
            next
        }
        mutableState.update { it.copy(toast = toast, failureCount = it.failureCount + 1) }
        scheduleToastTimeout()
    }

    private fun scheduleToastTimeout() {
        toastTimeout?.cancel()
        toastTimeout = null
        val toast = current.toast ?: return
        if (current.keepsToastsVisible) return
        val delay = if (toast.action == null) timing.toastDuration else timing.actionableToastDuration
        toastTimeout = schedule(delay) {
            if (current.toast?.id == toast.id) {
                toastTimeout = null
                mutableState.update { it.copy(toast = null) }
            }
        }
    }

    /** Runs [work] once after [delay], unless the returned job is cancelled first. */
    private fun schedule(delay: Duration, work: () -> Unit): Job =
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            delay(delay)
            work()
        }

    // Controls

    private fun refreshControls() {
        val controls = makeControls(current.device, reportedKeys, current.reportedCapabilities)
        mutableState.update { state ->
            state.copy(controls = controls, isNumberPadShown = state.isNumberPadShown && controls.hasNumberPad)
        }
        if (current.inputPicker != null && current.sourceButton?.listsInputs != true) {
            // The TV went to sleep, was lost, or no longer lists its inputs.
            closeSourceList()
        }
    }

    private companion object {
        /**
         * The live keys win. Until the TV reports them, the keys saved at its last connection; for a TV
         * never connected, the keys its capabilities imply. With none, the connecting panel shows. The
         * live capabilities win over the saved ones in the same way (they decide the Source key).
         */
        fun makeControls(device: TVDevice, reportedKeys: Set<RemoteKey>, reportedCapabilities: Set<Capability>): RemoteControls {
            val capabilities = reportedCapabilities.ifEmpty { device.capabilities }
            return when {
                reportedKeys.isNotEmpty() -> RemoteControls(reportedKeys, capabilities)
                device.supportedKeys.isNotEmpty() -> RemoteControls(device.supportedKeys, capabilities)
                else -> RemoteControls(RemoteControls.impliedKeys(device.capabilities), capabilities)
            }
        }
    }
}

/** One press of one key, from finger down until its button's activation is settled. */
private class PressCycle(val id: Int, val behavior: PressBehavior) {
    /** `hold` was sent: a `release` must follow. */
    var isHeld = false
    var isFingerDown = true

    /** The button's action for this press has arrived. */
    var isActivated = false
    var longPressTimer: Job? = null
    var graceTimer: Job? = null
}

/** A press, or an input switch from the Source list, waiting for the sink. */
private sealed interface QueuedCommand {
    data class Tap(val key: RemoteKey) : QueuedCommand
    data class Hold(val key: RemoteKey) : QueuedCommand
    data class Release(val key: RemoteKey) : QueuedCommand
    data class SwitchInput(val id: String) : QueuedCommand

    val isRelease: Boolean get() = this is Release

    /** What a toast about this command's failure speaks of. */
    val toastOrigin: RemoteToast.Origin
        get() = if (this is SwitchInput) RemoteToast.Origin.InputSwitch else RemoteToast.Origin.Command

    suspend fun send(sink: RemoteCommandSink) {
        when (this) {
            is Tap -> sink.tap(key)
            is Hold -> sink.hold(key)
            is Release -> sink.release(key)
            is SwitchInput -> sink.switchInput(id)
        }
    }
}
