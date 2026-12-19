package app.telemote.features.onboarding.discovery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The live discovery list (spec §5, §8.1): TVs appear as they are found; after a few seconds
 * without one, manual entry and help move up while the search goes on, for up to 5 minutes of
 * foreground time ([DiscoveryTimings.emptyAfter]) before the empty state; a refused local network
 * permission shows the recovery screen, and coming back from Settings checks again. Used in
 * onboarding and whenever the user adds a TV.
 *
 * The screen calls [screenShown] when it appears and [screenHidden] when it goes away (not for a
 * configuration change): the scan runs only in between, and only while the app is in the
 * foreground ([DiscoveryDependencies.isInForeground]). Clearing the view model stops it too.
 */
class DiscoveryListViewModel(private val dependencies: DiscoveryDependencies) : ViewModel() {
    private val mutableState = MutableStateFlow(DiscoveryListState(dependencies.supportedProtocols))

    /** Everything the screen shows. */
    val state: StateFlow<DiscoveryListState> = mutableState.asStateFlow()

    private val mutableManualEntryPresented = MutableStateFlow(false)

    /**
     * Whether the manual entry sheet shows. When it turns false while the sheet is up, the screen
     * hides the sheet and then calls [manualEntryDismissed].
     */
    val isManualEntryPresented: StateFlow<Boolean> = mutableManualEntryPresented.asStateFlow()

    /** Whether to offer the Demo TV. */
    val isDemoAvailable: Boolean = dependencies.isDemoAvailable

    private val routeChannel = Channel<DiscoveryRoute>(Channel.UNLIMITED)

    /** Where the screen hands off, each route delivered once. The screen collects it while shown. */
    val routes: Flow<DiscoveryRoute> = routeChannel.receiveAsFlow()

    /** The manual IP entry sheet. */
    val manualEntry = ManualEntryController(
        scope = viewModelScope,
        discovery = dependencies.discovery,
        supportedProtocols = dependencies.supportedProtocols,
        allowsLoopback = dependencies.allowsLoopbackAddresses,
        timeout = dependencies.timings.probeTimeout,
        onOutcome = ::manualEntryEnded,
    )

    private val timings = dependencies.timings
    private var isShown = false
    private var foregroundWatcher: Job? = null
    private var scanJob: Job? = null
    private var scanGeneration = 0
    private var pendingRoute: DiscoveryRoute? = null

    /** Foreground time the search window used before the app last went to the background. */
    private var windowElapsed = Duration.ZERO

    /** When the search window started or went on, in foreground time. */
    private var windowMark: TimeMark? = null

    /** The TVs that do not respond and fell silent, by id. */
    private val silentTVs = mutableMapOf<String, SilentTV>()

    private class SilentTV(val since: TimeMark, val timer: Job)

    // Lifecycle

    /** The screen appeared: scanning starts. Calling it again while the screen shows does nothing. */
    fun screenShown() {
        if (isShown) return
        isShown = true
        catchUpWithRestarts()
        requestScan(clearingList = false)
        foregroundWatcher = viewModelScope.launch { watchForeground() }
    }

    /** The screen went away: the scan stops. It starts again, with a new search window, when the screen comes back. */
    fun screenHidden() {
        if (!isShown) return
        isShown = false
        foregroundWatcher?.cancel()
        foregroundWatcher = null
        stopScan()
        windowMark = null
        apply(DiscoveryEvent.ScanStopped)
    }

    /** "Search Again": clears the list and starts a new scan, with a new search window. */
    fun searchAgain() {
        requestScan(clearingList = true)
    }

    /** The user tapped "Open Settings" on the recovery screen. */
    fun openSettingsTapped() {
        apply(DiscoveryEvent.OpenSettingsTapped)
    }

    /** The user tapped "Check Again" on the recovery screen (after any permission request it made). */
    fun checkAgainTapped() {
        if (apply(DiscoveryEvent.CheckAgainTapped) == DiscoveryEffect.RestartScan) {
            requestScan(clearingList = false)
        }
    }

    // Hand-offs

    fun select(tv: DiscoveredTV) {
        routeChannel.trySend(DiscoveryRoute.SelectTV(tv.device))
    }

    fun showManualEntry() {
        manualEntry.prepareForPresentation()
        pendingRoute = null
        mutableManualEntryPresented.value = true
    }

    /**
     * Call once the manual entry sheet is gone: the hand-off the sheet asked for runs then, so
     * pairing or troubleshooting never fights its dismissal.
     */
    fun manualEntryDismissed() {
        manualEntry.cancel()
        mutableManualEntryPresented.value = false
        val route = pendingRoute ?: return
        pendingRoute = null
        routeChannel.trySend(route)
    }

    fun needHelpTapped() {
        val current = mutableState.value
        val request = when (current.phase) {
            DiscoveryPhase.PermissionDenied -> DiscoveryHelpRequest(DiscoveryHelpRequest.Reason.LocalNetworkDenied)
            DiscoveryPhase.NoNetwork -> DiscoveryHelpRequest(DiscoveryHelpRequest.Reason.NoNetwork)
            // The screen is about the first of them.
            DiscoveryPhase.NotResponding -> DiscoveryHelpRequest(current.unresponsiveTVs.first())
            DiscoveryPhase.Idle,
            DiscoveryPhase.Searching,
            DiscoveryPhase.Slow,
            DiscoveryPhase.Empty,
            DiscoveryPhase.Found,
            -> DiscoveryHelpRequest(DiscoveryHelpRequest.Reason.TvNotFound)
        }
        routeChannel.trySend(DiscoveryRoute.NeedHelp(request))
    }

    /** Help with [tv], a TV that does not respond, from its own card. */
    fun needHelpTapped(tv: UnresponsiveTV) {
        routeChannel.trySend(DiscoveryRoute.NeedHelp(DiscoveryHelpRequest(tv)))
    }

    fun tryDemoTapped() {
        if (!isDemoAvailable) return
        routeChannel.trySend(DiscoveryRoute.TryDemo)
    }

    // Foreground and background

    private suspend fun watchForeground() {
        var last: Boolean? = null
        dependencies.isInForeground.collect { isInForeground ->
            val previous = last
            last = isInForeground
            when {
                previous == isInForeground -> Unit
                !isInForeground -> appWentToBackground()
                previous != null -> appBecameActive()
            }
        }
    }

    /**
     * The scan stops: a search in progress waits for the app to come back, and a search that is over
     * starts again then.
     */
    internal fun appWentToBackground() {
        when (apply(DiscoveryEvent.AppWentToBackground)) {
            DiscoveryEffect.PauseScan -> pauseScan()
            DiscoveryEffect.StopScan -> stopScan()
            DiscoveryEffect.RestartScan, DiscoveryEffect.ResumeScan, DiscoveryEffect.RestartWindow, null -> Unit
        }
    }

    /**
     * Checks access again after the user visited Settings, goes on with a search that waited in the
     * background, and starts a new search when the last one is over.
     */
    internal fun appBecameActive() {
        catchUpWithRestarts()
        when (apply(DiscoveryEvent.AppBecameActive)) {
            DiscoveryEffect.RestartScan -> requestScan(clearingList = false)
            DiscoveryEffect.ResumeScan -> resumeScan()
            DiscoveryEffect.PauseScan, DiscoveryEffect.StopScan, DiscoveryEffect.RestartWindow, null -> Unit
        }
    }

    // Scanning

    /** Starts a scan with a new search window. */
    private fun requestScan(clearingList: Boolean) {
        if (!isShown) return
        windowElapsed = Duration.ZERO
        windowMark = dependencies.timeSource.markNow()
        apply(DiscoveryEvent.ScanStarted(clearingList))
        launchScan()
    }

    /** Stops the scan and keeps the foreground time the search window used. */
    private fun pauseScan() {
        windowElapsed += windowMark?.elapsedNow() ?: Duration.ZERO
        windowMark = null
        stopScan()
    }

    /** Scans again for the rest of the search window. */
    private fun resumeScan() {
        if (!isShown) return
        windowMark = dependencies.timeSource.markNow()
        apply(DiscoveryEvent.ScanResumed)
        launchScan()
    }

    private fun stopScan() {
        scanGeneration += 1
        scanJob?.cancel()
        scanJob = null
    }

    /** One scan at a time: the previous one has ended before the next starts. */
    private fun launchScan() {
        scanGeneration += 1
        val generation = scanGeneration
        val previous = scanJob
        previous?.cancel()
        scanJob = viewModelScope.launch {
            previous?.join()
            if (generation == scanGeneration) {
                scan(generation)
            }
        }
    }

    private suspend fun scan(generation: Int) = coroutineScope {
        val isRechecking = mutableState.value.permission.status == LocalNetworkPermission.Status.Rechecking
        var timers = launchWindowTimers(windowElapsed, generation)
        val grace = if (isRechecking) {
            launch {
                delay(timings.recheckGrace)
                timerFired(DiscoveryEvent.RecheckGracePassed, generation)
            }
        } else {
            null
        }
        dependencies.discovery.scan()
            // A scanner that fails has ended its scan.
            .catch { }
            .takeWhile { generation == scanGeneration }
            .collect { update ->
                if (apply(DiscoveryEvent.Received(update)) == DiscoveryEffect.RestartWindow) {
                    // Access came back during the scan: the search starts now.
                    timers.cancel()
                    windowElapsed = Duration.ZERO
                    windowMark = dependencies.timeSource.markNow()
                    timers = launchWindowTimers(Duration.ZERO, generation)
                }
            }
        if (generation == scanGeneration && isActive) {
            apply(DiscoveryEvent.ScanFinished)
        }
        timers.cancel()
        grace?.cancel()
    }

    /** The search window's timers, after the foreground time it already used ([elapsed]). */
    private fun CoroutineScope.launchWindowTimers(elapsed: Duration, generation: Int): Job = launch {
        if (elapsed < timings.slowAfter) {
            delay(timings.slowAfter - elapsed)
            timerFired(DiscoveryEvent.SlowThresholdPassed, generation)
        }
        delay(timings.emptyAfter - maxOf(elapsed, timings.slowAfter))
        timerFired(DiscoveryEvent.EmptyThresholdPassed, generation)
    }

    private fun timerFired(event: DiscoveryEvent, generation: Int) {
        if (generation == scanGeneration) {
            apply(event)
        }
    }

    private fun manualEntryEnded(outcome: ManualEntryOutcome) {
        pendingRoute = when (outcome) {
            is ManualEntryOutcome.Found -> DiscoveryRoute.SelectTV(outcome.device)
            is ManualEntryOutcome.NeedsHelp -> DiscoveryRoute.NeedHelp(outcome.request)
        }
        mutableManualEntryPresented.value = false
    }

    // State

    /**
     * Every event goes through here, so that what depends on the TVs that do not respond follows: the
     * timers of the silent ones, and what the manual entry says about their addresses.
     */
    private fun apply(event: DiscoveryEvent): DiscoveryEffect? {
        val transition = mutableState.value.reduce(event)
        mutableState.value = transition.state
        updateRestartTimers()
        manualEntry.unresponsiveTVs = transition.state.unresponsiveTVs
        return transition.effect
    }

    /**
     * Runs one timer for each silent TV, from the moment it fell silent. The time in the background
     * counts too: the advice must not outlive the restart.
     */
    private fun updateRestartTimers() {
        val silentIds = mutableState.value.silentTVIds
        for (id in silentTVs.keys - silentIds) {
            silentTVs.remove(id)?.timer?.cancel()
        }
        for (id in silentIds - silentTVs.keys) {
            startRestartTimer(id, since = dependencies.timeSource.markNow(), timeLeft = timings.restartGrace)
        }
    }

    private fun startRestartTimer(id: String, since: TimeMark, timeLeft: Duration) {
        val timer = viewModelScope.launch {
            delay(timeLeft)
            apply(DiscoveryEvent.RestartGracePassed(id))
        }
        silentTVs[id] = SilentTV(since, timer)
    }

    /**
     * Timers stand still while the phone sleeps, and a TV that restarts does not. Back on the screen,
     * the TVs whose time is over are forgotten, and the timers of the others run for the rest of it.
     */
    private fun catchUpWithRestarts() {
        for ((id, tv) in silentTVs.toMap()) {
            tv.timer.cancel()
            val timeLeft = timings.restartGrace - tv.since.elapsedNow()
            if (timeLeft > Duration.ZERO) {
                startRestartTimer(id, tv.since, timeLeft)
            } else {
                apply(DiscoveryEvent.RestartGracePassed(id))
            }
        }
    }
}
