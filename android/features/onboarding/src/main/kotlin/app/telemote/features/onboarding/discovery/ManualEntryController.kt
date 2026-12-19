package app.telemote.features.onboarding.discovery

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** How a manual address entry ended. */
sealed interface ManualEntryOutcome {
    /** A supported TV answered: pair it. */
    data class Found(val device: TVDevice) : ManualEntryOutcome

    /** The user asked for help after a failed check. */
    data class NeedsHelp(val request: DiscoveryHelpRequest) : ManualEntryOutcome
}

/** Where a manual address check stands. */
sealed interface ManualEntryStatus {
    /** Typing; nothing checked yet. */
    data object Editing : ManualEntryStatus

    /** The text is not a usable address. */
    data class Invalid(val error: ManualHostError) : ManualEntryStatus

    /** Asking the address which TV it is. */
    data class Checking(val address: String) : ManualEntryStatus

    /** A supported TV answered; the sheet closes and pairing starts. */
    data class Found(val address: String) : ManualEntryStatus

    /** Nothing answered, or the check timed out. */
    data class NotFound(val address: String) : ManualEntryStatus

    /** Nothing answered, but [tv] announces itself from the address: it needs a restart. */
    data class NotResponding(val address: String, val tv: UnresponsiveTV) : ManualEntryStatus

    /** A device answered, but this build cannot control it. */
    data class Unsupported(val address: String, val tvProtocol: TVProtocol) : ManualEntryStatus
}

/** The result of the last check, and the text it belongs to. */
data class ManualEntryCheck(
    val status: ManualEntryStatus = ManualEntryStatus.Editing,
    /** The text [status] belongs to: a result for older text is not shown ([visibleStatus]). */
    val checkedText: String? = null,
) {
    val isChecking: Boolean get() = status is ManualEntryStatus.Checking

    /**
     * The status for [text], what is typed now. A check in progress always shows; an older result
     * is hidden as soon as the text changes.
     */
    fun visibleStatus(text: String): ManualEntryStatus = when (status) {
        is ManualEntryStatus.Checking, is ManualEntryStatus.Found -> status
        else -> if (text == checkedText) status else ManualEntryStatus.Editing
    }
}

/**
 * Manual IP entry: the user types the TV's address, the controller validates it and asks the
 * address which TV it is (unicast probe), so the user never has to pick a brand. Owned by
 * [DiscoveryListViewModel], which shows it as a sheet.
 */
class ManualEntryController internal constructor(
    private val scope: CoroutineScope,
    private val discovery: TVDiscovering,
    private val supportedProtocols: Set<TVProtocol>,
    private val allowsLoopback: Boolean,
    private val timeout: Duration,
    private val onOutcome: (ManualEntryOutcome) -> Unit,
) {
    /**
     * What the user typed. Compose state rather than a flow, so the text field never lags behind
     * the keyboard.
     */
    var text: String by mutableStateOf("")

    private val mutableCheck = MutableStateFlow(ManualEntryCheck())

    /** The last check and its result. */
    val check: StateFlow<ManualEntryCheck> = mutableCheck.asStateFlow()

    /**
     * The TVs that are on the network but do not respond, kept up to date by the discovery list. It takes
     * discovery a few seconds to tell, so one can come after its address was checked.
     */
    internal var unresponsiveTVs: List<UnresponsiveTV> = emptyList()
        set(value) {
            field = value
            val current = mutableCheck.value
            if (current.status is ManualEntryStatus.NotFound) {
                mutableCheck.value = current.copy(status = withoutAnAnswer(current.status.address))
            }
        }

    private var attempt = 0
    private var probeJob: Job? = null
    private var timeoutJob: Job? = null

    /** The result of the last check (for the text it belongs to; the screen shows [visibleStatus]). */
    val status: ManualEntryStatus get() = mutableCheck.value.status

    /** The status for what is typed now. */
    val visibleStatus: ManualEntryStatus get() = mutableCheck.value.visibleStatus(text)

    val isChecking: Boolean get() = mutableCheck.value.isChecking

    /** Whether Connect is enabled. */
    val canSubmit: Boolean get() = !isChecking && ManualHostParser.normalized(text).isNotEmpty()

    /**
     * Validates the text, then asks that address which TV it is. Returns the check's job (tests wait
     * for it); null when nothing started.
     */
    fun submit(): Job? {
        if (isChecking) return null
        val typed = text
        return when (val parsed = ManualHostParser.parse(typed, allowsLoopback)) {
            is ManualHostParseResult.Invalid -> {
                mutableCheck.value = ManualEntryCheck(ManualEntryStatus.Invalid(parsed.error), typed)
                null
            }
            is ManualHostParseResult.Valid -> startCheck(parsed.host.address, typed)
        }
    }

    /** The user asked for help after a failed check. */
    fun needHelpTapped() {
        val request = when (val status = mutableCheck.value.status) {
            is ManualEntryStatus.Unsupported ->
                DiscoveryHelpRequest(DiscoveryHelpRequest.Reason.DeviceNotSupported, status.tvProtocol)
            is ManualEntryStatus.NotResponding -> DiscoveryHelpRequest(status.tv)
            else -> DiscoveryHelpRequest(DiscoveryHelpRequest.Reason.AddressNotAnswering)
        }
        onOutcome(ManualEntryOutcome.NeedsHelp(request))
    }

    /** Stops a running check (Cancel, or the sheet closed). */
    fun cancel() {
        attempt += 1
        stopJobs()
        if (isChecking) {
            mutableCheck.value = mutableCheck.value.copy(status = ManualEntryStatus.Editing)
        }
    }

    /**
     * Prepares the sheet for a new entry: the last address stays (handy after a failed pairing), old
     * results go.
     */
    internal fun prepareForPresentation() {
        cancel()
        mutableCheck.value = ManualEntryCheck()
    }

    private fun startCheck(address: String, typed: String): Job {
        attempt += 1
        val current = attempt
        mutableCheck.value = ManualEntryCheck(ManualEntryStatus.Checking(address), typed)
        timeoutJob = scope.launch {
            delay(timeout)
            finishCheck(ProbeResult.NotFound, current)
        }
        val job = scope.launch {
            val result = try {
                discovery.probe(address)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                ProbeResult.NotFound
            }
            finishCheck(result, current)
        }
        probeJob = job
        return job
    }

    /** [result] is [ProbeResult.NotFound] when nothing answered, the check failed or it timed out. */
    private fun finishCheck(result: ProbeResult, finished: Int) {
        val status = mutableCheck.value.status
        if (finished != attempt || status !is ManualEntryStatus.Checking) return
        attempt += 1
        stopJobs()
        val address = status.address
        val next = when (result) {
            ProbeResult.NotFound -> withoutAnAnswer(address)
            is ProbeResult.Unsupported -> ManualEntryStatus.Unsupported(address, result.device.tvProtocol)
            is ProbeResult.Found ->
                if (result.device.tvProtocol in supportedProtocols) {
                    ManualEntryStatus.Found(address)
                } else {
                    ManualEntryStatus.Unsupported(address, result.device.tvProtocol)
                }
        }
        mutableCheck.value = mutableCheck.value.copy(status = next)
        if (result is ProbeResult.Found && next is ManualEntryStatus.Found) {
            onOutcome(ManualEntryOutcome.Found(result.device))
        }
    }

    /** Nothing answered at [address]: a TV that announces itself from there explains it. */
    private fun withoutAnAnswer(address: String): ManualEntryStatus {
        val tv = unresponsiveTVs.firstOrNull { DiscoveryMerge.isSameHost(it.host, address) }
        return if (tv != null) ManualEntryStatus.NotResponding(address, tv) else ManualEntryStatus.NotFound(address)
    }

    private fun stopJobs() {
        probeJob?.cancel()
        timeoutJob?.cancel()
        probeJob = null
        timeoutJob = null
    }
}
