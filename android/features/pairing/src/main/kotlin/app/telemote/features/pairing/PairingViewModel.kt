package app.telemote.features.pairing

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.telemote.core.CodeFormat
import app.telemote.core.CredentialStore
import app.telemote.core.PairingInteraction
import app.telemote.core.PairingPrompt
import app.telemote.core.TVController
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.features.pairing.troubleshooting.TroubleshootingContext
import app.telemote.features.pairing.troubleshooting.TroubleshootingModel
import app.telemote.features.pairing.troubleshooting.TroubleshootingTestResult
import app.telemote.features.pairing.troubleshooting.TroubleshootingTopic
import kotlin.coroutines.ContinuationInterceptor
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Everything the pairing screen shows. */
data class PairingState(
    /** Where the screen is. [PairingPhase.Paired] hands the controller to the remote. */
    val phase: PairingPhase = PairingPhase.Idle,
    /** The code typed so far, while the TV shows one. */
    val codeEntry: CodeEntry? = null,
    /** Attempts started on this screen: 1 after [PairingViewModel.start], one more per retry. */
    val attemptCount: Int = 0,
)

/**
 * Drives the pairing screen for one TV.
 *
 * It runs the connection attempt, implements [PairingInteraction] for the adapter (accept on the TV,
 * enter a code) and turns those calls into [PairingState.phase], counts down a prompt the user never
 * answers, and maps every [TVError] to a next step ([PairingFailure]).
 *
 * ```kotlin
 * val viewModel: PairingViewModel = viewModel(factory = PairingViewModel.factory(controller, credentialStore))
 * // PairingScreen(viewModel, ...) starts pairing when it appears.
 * // phase == Paired: `controller` is connected; hand it to the remote.
 * ```
 *
 * Each attempt gets its own [PairingInteraction]; calls from an attempt that was cancelled, timed out
 * or replaced by a retry are ignored (a late `requestCode` throws [TVError.Cancelled]).
 *
 * A paired TV stays paired (decision 10, issue #21): nothing here asks the TV for approval again on
 * its own, and nothing deletes the TV's stored token or key. Call the actions from the main thread.
 *
 * @param timing null picks [PairingTiming.standard] for the TV's protocol.
 * @param scope where attempts and timers run; tests inject a scope with a test dispatcher (virtual
 *   time). It is cancelled when the ViewModel is cleared.
 */
class PairingViewModel(
    /** The TV being paired. */
    val device: TVDevice,
    private val connection: PairingConnection,
    timing: PairingTiming? = null,
    private val scope: CoroutineScope = Platform.mainScope(),
) : ViewModel(scope) {
    /** Pairs through [controller]; [credentials] is the store its adapter uses (for "Pair again"). */
    constructor(
        controller: TVController,
        credentials: CredentialStore? = null,
        timing: PairingTiming? = null,
        scope: CoroutineScope = Platform.mainScope(),
    ) : this(controller.device, PairingConnection.controller(controller, credentials), timing, scope)

    val timing: PairingTiming = timing ?: PairingTiming.standard(device.tvProtocol)

    private val mutableState = MutableStateFlow(PairingState())
    val state: StateFlow<PairingState> = mutableState.asStateFlow()

    val phase: PairingPhase get() = mutableState.value.phase
    val codeEntry: CodeEntry? get() = mutableState.value.codeEntry
    val attemptCount: Int get() = mutableState.value.attemptCount

    private val mutableTroubleshooting = MutableStateFlow<TroubleshootingModel?>(null)

    /** The troubleshooting center opened from a failure, while it is open. */
    val troubleshooting: StateFlow<TroubleshootingModel?> = mutableTroubleshooting.asStateFlow()

    private val dispatcher: CoroutineDispatcher =
        scope.coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher ?: Dispatchers.Main.immediate
    private var attemptId = 0
    private var attemptJob: Job? = null
    private var timerJob: Job? = null
    private var disconnectJob: Job? = null
    private var troubleshootingJob: Job? = null
    private var pendingCode: PendingCode? = null
    private var codeRequestCount = 0
    private var hasHandedOff = false

    /** Which brand instructions and illustration to show. */
    val brand: TVBrandFamily get() = TVBrandFamily.of(device.tvProtocol)

    /** Opens the troubleshooting center for this TV and the current failure. */
    val troubleshootingContext: TroubleshootingContext
        get() = TroubleshootingContext(
            entryPoint = TroubleshootingContext.EntryPoint.Pairing,
            tvProtocol = device.tvProtocol,
            issue = (phase as? PairingPhase.Failed)?.failure?.error,
        )

    // User actions

    /** Starts the first attempt. Does nothing once started. */
    fun start() {
        if (phase != PairingPhase.Idle) return
        beginAttempt()
    }

    /** Starts a new attempt after a failure or a cancellation. */
    fun retry() {
        when (phase) {
            is PairingPhase.Failed, PairingPhase.Cancelled -> {
                tearDown()
                beginAttempt()
            }
            else -> Unit
        }
    }

    /**
     * Pairs again after [TVError.Unauthorized] or [TVError.CertificateChanged], keeping the TV's
     * stored secrets: a TV that still accepts them connects without a prompt, and the adapter
     * replaces them only when a new pairing succeeds (issue #21). After a changed certificate the tap
     * is the user's confirmation that this is their TV, so the old certificate pin is forgotten first
     * and the certificate the TV presents now is trusted.
     */
    fun pairAgain() {
        val failure = (phase as? PairingPhase.Failed)?.failure ?: return
        tearDown()
        if (failure.reason != PairingFailure.Reason.CertificateChanged) {
            beginAttempt()
            return
        }
        val forget = connection.forgetCredentials
        beginAttempt {
            try {
                forget()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                // The pin stays; the attempt reports what the TV says.
            }
        }
    }

    /**
     * Stops the running attempt and closes its connection. Does nothing when no attempt runs, so it is
     * safe to call when the screen goes away (a paired TV stays connected).
     */
    fun cancel() {
        if (!phase.isInProgress) return
        tearDown()
        mutableState.update { it.copy(phase = PairingPhase.Cancelled) }
    }

    /** Takes the text field's new content (typed or pasted). A complete code is sent at once. */
    fun updateCode(input: String) {
        val entry = codeEntry ?: return
        if (phase !is PairingPhase.EnteringCode) return
        val updated = entry.updated(input)
        mutableState.update { it.copy(codeEntry = updated) }
        if (updated.isComplete && !entry.isComplete) {
            submitCode()
        }
    }

    /** Sends the typed code once it is complete and the TV asked for it. */
    fun submitCode() {
        if (phase !is PairingPhase.EnteringCode) return
        val code = codeEntry?.code ?: return
        val pending = pendingCode ?: return
        pendingCode = null
        mutableState.update { it.copy(phase = PairingPhase.CheckingCode) }
        startTimeout(timing.codeCheckTimeout, TVError.TimedOut)
        pending.answer.complete(code)
    }

    /**
     * The app returned to the foreground: after a fix made outside the app (Roku Limited mode), test
     * again by itself.
     */
    fun appDidBecomeActive() {
        val failure = (phase as? PairingPhase.Failed)?.failure ?: return
        if (failure.retestsOnForeground) {
            retry()
        }
    }

    /**
     * True the first time it is called after pairing succeeded: the screen hands the connected TV to
     * the remote once, even when it is recreated (a rotation during the success pause).
     */
    fun takeHandOff(): Boolean {
        if (phase != PairingPhase.Paired || hasHandedOff) return false
        hasHandedOff = true
        return true
    }

    /**
     * Opens the troubleshooting center for the current failure ("Get help").
     *
     * @param test runs "Test again" for a topic, for example a fresh probe of this TV.
     * @param hasLocalNetworkPermission the device's Android version has the local network permission.
     */
    fun openTroubleshooting(
        test: suspend (TroubleshootingTopic) -> TroubleshootingTestResult,
        hasLocalNetworkPermission: Boolean = Platform.hasLocalNetworkPermission,
    ) {
        if (mutableTroubleshooting.value != null || phase !is PairingPhase.Failed) return
        val job = SupervisorJob(scope.coroutineContext[Job])
        troubleshootingJob = job
        mutableTroubleshooting.value =
            TroubleshootingModel(troubleshootingContext, test, CoroutineScope(scope.coroutineContext + job), hasLocalNetworkPermission)
    }

    /**
     * Closes the troubleshooting center. Pairs again when the user asked for it there ([pairAgain]),
     * or tries again at once when one of its checks passed.
     */
    fun closeTroubleshooting(pairAgain: Boolean = false) {
        val center = mutableTroubleshooting.value ?: return
        val isResolved = center.isResolved
        center.cancel()
        troubleshootingJob?.cancel()
        troubleshootingJob = null
        mutableTroubleshooting.value = null
        if (pairAgain) {
            pairAgain()
        } else if (isResolved) {
            retry()
        }
    }

    override fun onCleared() {
        mutableTroubleshooting.value?.cancel()
        cancel()
    }

    // Adapter callbacks (from any thread; they run on the screen's dispatcher)

    internal suspend fun dispatchShow(prompt: PairingPrompt, attempt: Int) = onMain { handleShow(prompt, attempt) }

    internal suspend fun dispatchFinish(attempt: Int) = onMain { handleFinish(attempt) }

    internal suspend fun handleCodeRequest(format: CodeFormat, codeAttempt: Int, attempt: Int): String {
        val pending = onMain { beginCodeRequest(format, codeAttempt, attempt) } ?: throw TVError.Cancelled
        try {
            return pending.answer.await()
        } catch (cancellation: CancellationException) {
            // The adapter stopped waiting: forget its request.
            withContext(NonCancellable) { onMain { resumePendingCode(TVError.Cancelled, pending.id) } }
            throw cancellation
        }
    }

    private fun handleShow(prompt: PairingPrompt, attempt: Int) {
        if (attempt != attemptId || !phase.isInProgress) return
        when (prompt) {
            PairingPrompt.AcceptOnTV -> startAcceptanceCountdown()
            is PairingPrompt.EnterCode -> {
                val current = phase
                if (current is PairingPhase.EnteringCode && current.request.format == prompt.format) return
                resumePendingCode(TVError.Cancelled)
                mutableState.update {
                    it.copy(
                        phase = PairingPhase.EnteringCode(CodeRequest(prompt.format, attempt = 1)),
                        codeEntry = CodeEntry(prompt.format),
                    )
                }
                // The user types at their own pace; the adapter times out the TV's code dialog.
                cancelTimer()
            }
        }
    }

    private fun beginCodeRequest(format: CodeFormat, codeAttempt: Int, attempt: Int): PendingCode? {
        if (attempt != attemptId || !phase.isInProgress) return null
        resumePendingCode(TVError.Cancelled)
        val entry = codeEntry?.takeIf { canKeepTypedCode(format, codeAttempt) } ?: CodeEntry(format)
        mutableState.update {
            it.copy(phase = PairingPhase.EnteringCode(CodeRequest(format, codeAttempt)), codeEntry = entry)
        }
        cancelTimer()
        codeRequestCount += 1
        val pending = PendingCode(codeRequestCount, CompletableDeferred())
        pendingCode = pending
        // The user may have typed the code before the adapter asked for it.
        if (entry.isComplete) {
            submitCode()
        }
        return pending
    }

    private fun handleFinish(attempt: Int) {
        if (attempt != attemptId || !phase.isInProgress || phase == PairingPhase.Connecting) return
        resumePendingCode(TVError.Cancelled)
        mutableState.update { it.copy(phase = PairingPhase.Connecting, codeEntry = null) }
        startTimeout(timing.connectTimeout, TVError.TimedOut)
    }

    private suspend fun <T> onMain(block: () -> T): T = withContext(dispatcher) { block() }

    // Attempts and timers

    private fun beginAttempt(prepare: (suspend () -> Unit)? = null) {
        attemptId += 1
        val attempt = attemptId
        mutableState.update {
            it.copy(phase = PairingPhase.Connecting, codeEntry = null, attemptCount = it.attemptCount + 1)
        }
        startTimeout(timing.connectTimeout, TVError.TimedOut)
        val previousDisconnect = disconnectJob
        val interaction = AttemptInteraction(this, attempt)
        attemptJob = scope.launch {
            previousDisconnect?.join()
            prepare?.invoke()
            val error: Throwable? = try {
                connection.connect(interaction)
                null
            } catch (cancellation: CancellationException) {
                // This attempt was cancelled: stop here. Otherwise the adapter's own timeout escaped it.
                ensureActive()
                cancellation
            } catch (failure: Exception) {
                failure
            }
            attemptEnded(attempt, error)
        }
    }

    private fun attemptEnded(attempt: Int, error: Throwable?) {
        if (attempt != attemptId) return
        attemptJob = null
        cancelTimer()
        resumePendingCode(TVError.Cancelled)
        if (!phase.isInProgress) return
        val next = if (error == null) {
            PairingPhase.Paired
        } else {
            PairingFailure.from(error)?.let { PairingPhase.Failed(it) } ?: PairingPhase.Cancelled
        }
        mutableState.update { it.copy(phase = next, codeEntry = null) }
    }

    /**
     * Ends the current attempt: late callbacks are ignored from now on, and the connection is closed
     * before the next attempt connects. The close runs to the end even when the screen's scope is
     * cancelled (the screen went away).
     */
    private fun tearDown() {
        attemptId += 1
        cancelTimer()
        resumePendingCode(TVError.Cancelled)
        attemptJob?.cancel()
        attemptJob = null
        mutableState.update { it.copy(codeEntry = null) }
        val previousDisconnect = disconnectJob
        val connection = connection
        disconnectJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                previousDisconnect?.join()
                try {
                    connection.disconnect()
                } catch (_: Exception) {
                    // Closing is best effort; the next attempt opens a new connection.
                }
            }
        }
    }

    private fun canKeepTypedCode(format: CodeFormat, codeAttempt: Int): Boolean {
        if (codeAttempt > 1) return false
        val current = phase as? PairingPhase.EnteringCode ?: return false
        return current.request.format == format && codeEntry?.format == format
    }

    private fun resumePendingCode(error: TVError, id: Int? = null) {
        val pending = pendingCode ?: return
        if (id != null && pending.id != id) return
        pendingCode = null
        pending.answer.completeExceptionally(error)
    }

    private fun startTimeout(duration: Duration, error: TVError) {
        cancelTimer()
        val attempt = attemptId
        timerJob = scope.launch {
            delay(duration)
            timeoutFired(attempt, error)
        }
    }

    private fun startAcceptanceCountdown() {
        resumePendingCode(TVError.Cancelled)
        val total = timing.acceptWindow
        val grace = timing.acceptGrace
        mutableState.update {
            it.copy(phase = PairingPhase.AwaitingAcceptance(AcceptanceCountdown(total, total)), codeEntry = null)
        }
        cancelTimer()
        val attempt = attemptId
        timerJob = scope.launch {
            var remaining = total
            while (remaining > Duration.ZERO) {
                val step = minOf(1.seconds, remaining)
                delay(step)
                remaining -= step
                if (!updateCountdown(attempt, remaining)) return@launch
            }
            delay(grace)
            timeoutFired(attempt, TVError.PairingTimedOut)
        }
    }

    private fun updateCountdown(attempt: Int, remaining: Duration): Boolean {
        if (attempt != attemptId) return false
        val current = phase as? PairingPhase.AwaitingAcceptance ?: return false
        mutableState.update {
            it.copy(phase = PairingPhase.AwaitingAcceptance(current.countdown.copy(remaining = remaining)))
        }
        return true
    }

    private fun timeoutFired(attempt: Int, error: TVError) {
        if (attempt != attemptId || !phase.isInProgress) return
        tearDown()
        mutableState.update { it.copy(phase = PairingPhase.Failed(PairingFailure.of(error))) }
    }

    private fun cancelTimer() {
        timerJob?.cancel()
        timerJob = null
    }

    companion object {
        /** Creates the ViewModel for [controller]; [credentials] is the store its adapter uses. */
        fun factory(
            controller: TVController,
            credentials: CredentialStore? = null,
            timing: PairingTiming? = null,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { PairingViewModel(controller, credentials, timing) }
        }
    }
}

/** A code request the screen has not answered yet. */
private class PendingCode(val id: Int, val answer: CompletableDeferred<String>)

/**
 * The [PairingInteraction] one attempt hands to the adapter. It forwards to the ViewModel, which
 * ignores calls from attempts that already ended.
 */
private class AttemptInteraction(private val model: PairingViewModel, private val attempt: Int) : PairingInteraction {
    override suspend fun show(prompt: PairingPrompt) = model.dispatchShow(prompt, attempt)

    override suspend fun requestCode(format: CodeFormat, attempt: Int): String =
        model.handleCodeRequest(format, codeAttempt = attempt, attempt = this.attempt)

    override suspend fun finish() = model.dispatchFinish(attempt)
}
