package app.telemote.features.onboarding.discovery

import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import java.util.Locale

/** What the discovery screen shows. */
enum class DiscoveryPhase {
    /** Not scanning yet. */
    Idle,

    /** Scanning; nothing found yet. */
    Searching,

    /**
     * Still nothing after [DiscoveryTimings.slowAfter]: manual entry and help move up. The search
     * goes on.
     */
    Slow,

    /** Nothing within the search window ([DiscoveryTimings.emptyAfter]), or the scan ended without a TV. */
    Empty,

    /** At least one supported TV is listed; scanning may go on. */
    Found,

    /**
     * No TV is listed, but one is on the network and does not respond: the steps to restart it. They
     * stay while it restarts, and the search goes on.
     */
    NotResponding,

    /** Local network access was refused: the recovery screen. */
    PermissionDenied,

    /** No local network (Wi-Fi is off or not joined). */
    NoNetwork,
}

/** Inputs of the discovery state machine. */
sealed interface DiscoveryEvent {
    /** A scan starts a new search window. [clearsList] is true when the user asked to search again. */
    data class ScanStarted(val clearsList: Boolean) : DiscoveryEvent

    /** The app came back during a search: the scan starts again, and the search window goes on. */
    data object ScanResumed : DiscoveryEvent

    data class Received(val update: DiscoveryUpdate) : DiscoveryEvent

    data object SlowThresholdPassed : DiscoveryEvent

    /** The search window ended without a TV. */
    data object EmptyThresholdPassed : DiscoveryEvent

    /** The scanner ended on its own. */
    data object ScanFinished : DiscoveryEvent

    /** The screen went away, so scanning stopped. */
    data object ScanStopped : DiscoveryEvent

    /** The app went to the background. */
    data object AppWentToBackground : DiscoveryEvent

    data object OpenSettingsTapped : DiscoveryEvent

    data object AppBecameActive : DiscoveryEvent

    data object CheckAgainTapped : DiscoveryEvent

    data object RecheckGracePassed : DiscoveryEvent

    /** The TV [id], which does not respond, was silent for [DiscoveryTimings.restartGrace]. */
    data class RestartGracePassed(val id: String) : DiscoveryEvent
}

/** Work the state machine asks its owner to do. */
enum class DiscoveryEffect {
    /** Start a new search (to check local network access again, or after a search ended). */
    RestartScan,

    /** Stop the scan while the app is in the background; the search window waits. */
    PauseScan,

    /** Scan again, and let the search window go on. */
    ResumeScan,

    /**
     * Keep the scan and start the search window over: local network access came back while the scan
     * ran. Android checks the permission again during a scan and only searches once it is granted.
     */
    RestartWindow,

    /**
     * Stop the scan, with nothing waiting: the app went to the background after the search was over.
     * Android keeps an app running there, so a scan still watching for TVs would go on.
     */
    StopScan,
}

enum class ScanStatus {
    Idle,

    /** Searching, within the search window. */
    Scanning,

    /** The app is in the background: the scan is stopped, and the search window waits. */
    Paused,

    /**
     * The search is over: its window ended, or the scanner stopped. A scan may still watch while the
     * app is in the foreground, so TVs can still appear.
     */
    Finished,
}

/** How far the current search has gone, in foreground time. */
enum class WaitStage { Brief, Slow, Long }

/**
 * The discovery list as a value: everything the screen shows, changed only by [reduce], so it is
 * tested without timers or coroutines.
 *
 * [protocols] are the protocols this build can control; the Demo TV and DLNA renderers never count
 * as controllable TVs ([supportedProtocols]). Other TVs are counted, not listed.
 */
data class DiscoveryListState(
    private val protocols: Set<TVProtocol>,
    /** Supported TVs, in the order they were first found. */
    val tvs: List<DiscoveredTV> = emptyList(),
    val status: ScanStatus = ScanStatus.Idle,
    val waitStage: WaitStage = WaitStage.Brief,
    val permission: LocalNetworkPermission = LocalNetworkPermission(),
    val isNetworkAvailable: Boolean = true,
    /**
     * The list still shows TVs from an earlier scan; they stay until this scan reports TVs, so the
     * list does not flash empty when scanning restarts.
     */
    val isListFromEarlierScan: Boolean = false,
    /**
     * Supported TVs that are on the network but do not respond, in the order they were first reported.
     * They are never in [tvs] at the same time. A TV does not announce itself while it restarts, which
     * takes up to two minutes, so one that fell silent stays: until it responds, the user searches
     * again, or [DiscoveryTimings.restartGrace] has passed.
     */
    val unresponsiveTVs: List<UnresponsiveTV> = emptyList(),
    /** The ids of those that fell silent: [DiscoveryEvent.RestartGracePassed] ends their wait. */
    internal val silentTVIds: Set<String> = emptySet(),
    private val unsupportedProtocolCount: Int = 0,
    private val reportedUnsupportedCount: Int = 0,
) {
    /** The result of an event: the new state and the work it asks for, if any. */
    data class Transition(val state: DiscoveryListState, val effect: DiscoveryEffect? = null)

    /** Protocols this build can control, without the Demo TV and DLNA. */
    val supportedProtocols: Set<TVProtocol> = protocols - setOf(TVProtocol.Demo, TVProtocol.Dlna)

    /**
     * TVs found that this build cannot control: protocols it does not control (DLNA renderers are
     * not counted: they are not TVs to remote-control) and TVs discovery reports as unsupported.
     */
    val unsupportedCount: Int get() = unsupportedProtocolCount + reportedUnsupportedCount

    /** True while a scan runs within the search window (a small "searching" row under found TVs). */
    val isScanning: Boolean get() = status == ScanStatus.Scanning

    /** True while access is checked again after Settings (a spinner on the recovery screen). */
    val isRecheckingAccess: Boolean get() = permission.status == LocalNetworkPermission.Status.Rechecking

    val phase: DiscoveryPhase
        get() = when {
            permission.isBlocking -> DiscoveryPhase.PermissionDenied
            !isNetworkAvailable -> DiscoveryPhase.NoNetwork
            tvs.isNotEmpty() -> DiscoveryPhase.Found
            unresponsiveTVs.isNotEmpty() -> DiscoveryPhase.NotResponding
            else -> when (status) {
                ScanStatus.Idle -> DiscoveryPhase.Idle
                ScanStatus.Finished -> DiscoveryPhase.Empty
                ScanStatus.Scanning, ScanStatus.Paused -> when (waitStage) {
                    WaitStage.Brief -> DiscoveryPhase.Searching
                    WaitStage.Slow -> DiscoveryPhase.Slow
                    WaitStage.Long -> DiscoveryPhase.Empty
                }
            }
        }

    fun reduce(event: DiscoveryEvent): Transition = when (event) {
        is DiscoveryEvent.ScanStarted -> Transition(startingScan(event.clearsList))
        DiscoveryEvent.ScanResumed -> Transition(resumingScan())
        is DiscoveryEvent.Received -> receiving(event.update)
        DiscoveryEvent.SlowThresholdPassed -> Transition(copy(waitStage = maxOf(waitStage, WaitStage.Slow)))
        DiscoveryEvent.EmptyThresholdPassed ->
            Transition(copy(waitStage = WaitStage.Long, status = ScanStatus.Finished).droppingEarlierScanList())
        DiscoveryEvent.ScanFinished ->
            Transition(copy(status = ScanStatus.Finished).hearingNothing().droppingEarlierScanList())
        DiscoveryEvent.ScanStopped -> Transition(copy(status = ScanStatus.Idle).hearingNothing())
        DiscoveryEvent.AppWentToBackground -> hearingNothing().pausingForBackground()
        DiscoveryEvent.OpenSettingsTapped ->
            Transition(copy(permission = permission.handle(LocalNetworkPermission.Event.OpenSettingsTapped).permission))
        DiscoveryEvent.AppBecameActive -> becomingActive()
        DiscoveryEvent.CheckAgainTapped -> {
            val handled = permission.handle(LocalNetworkPermission.Event.CheckAgainTapped)
            Transition(copy(permission = handled.permission), DiscoveryEffect.RestartScan.takeIf { handled.restartsScan })
        }
        DiscoveryEvent.RecheckGracePassed ->
            Transition(copy(permission = permission.handle(LocalNetworkPermission.Event.RecheckGracePassed).permission))
        is DiscoveryEvent.RestartGracePassed ->
            Transition(if (event.id in silentTVIds) forgettingUnresponsive { it.id == event.id } else this)
    }

    private fun startingScan(clearingList: Boolean): DiscoveryListState {
        val base = if (clearingList) {
            copy(
                tvs = emptyList(),
                unresponsiveTVs = emptyList(),
                unsupportedProtocolCount = 0,
                reportedUnsupportedCount = 0,
            )
        } else {
            this
        }
        return base.copy(
            status = ScanStatus.Scanning,
            waitStage = WaitStage.Brief,
            isListFromEarlierScan = base.tvs.isNotEmpty(),
            permission = base.permission.handle(LocalNetworkPermission.Event.ScanStarted).permission,
        ).hearingNothing()
    }

    /** The wait stage stays: the search window goes on from where it stopped. */
    private fun resumingScan(): DiscoveryListState = copy(
        status = ScanStatus.Scanning,
        isListFromEarlierScan = tvs.isNotEmpty(),
        permission = permission.handle(LocalNetworkPermission.Event.ScanStarted).permission,
    ).hearingNothing()

    /**
     * A search in progress waits for the app to come back. Once a search is over nothing waits, and
     * the scan that still watches stops too (Android, unlike iOS, keeps the app running in the
     * background); coming back starts a new search.
     */
    private fun pausingForBackground(): Transition = when (status) {
        ScanStatus.Scanning -> Transition(copy(status = ScanStatus.Paused), DiscoveryEffect.PauseScan)
        ScanStatus.Finished -> Transition(this, DiscoveryEffect.StopScan)
        ScanStatus.Idle, ScanStatus.Paused -> Transition(this)
    }

    /**
     * Back from Settings, access is checked again. A search that is over starts again, and one that
     * waited in the background goes on.
     */
    private fun becomingActive(): Transition {
        val handled = permission.handle(LocalNetworkPermission.Event.AppBecameActive)
        val next = copy(permission = handled.permission)
        return when {
            handled.restartsScan || status == ScanStatus.Finished -> Transition(next, DiscoveryEffect.RestartScan)
            status == ScanStatus.Paused -> Transition(next, DiscoveryEffect.ResumeScan)
            else -> Transition(next)
        }
    }

    private fun receiving(update: DiscoveryUpdate): Transition = when (update) {
        is DiscoveryUpdate.Devices -> Transition(receivingDevices(update.devices))
        is DiscoveryUpdate.Unsupported -> Transition(receivingUnsupported(update.devices))
        is DiscoveryUpdate.Unresponsive -> Transition(receivingUnresponsive(update.tvs))
        is DiscoveryUpdate.Access -> receivingAccess(update.access)
        is DiscoveryUpdate.Network -> Transition(copy(isNetworkAvailable = update.isAvailable))
        // The search window decides when the search is over: it waits while the app is in the
        // background, and the scanner's own search does not.
        DiscoveryUpdate.SearchFinished -> Transition(this)
    }

    /**
     * Access that comes back while the recovery screen shows starts the search window over: on
     * Android the running scan sees the grant (the request's answer, or Settings beside the app)
     * and only starts searching then, so the list must not open on "still looking" or "no TVs".
     */
    private fun receivingAccess(access: LocalNetworkAccess): Transition {
        val next = copy(permission = permission.handle(LocalNetworkPermission.Event.AccessReported(access)).permission)
        val isScanRunning = status == ScanStatus.Scanning || status == ScanStatus.Finished
        return if (permission.isBlocking && !next.permission.isBlocking && isScanRunning) {
            val searching = next.copy(status = ScanStatus.Scanning, waitStage = WaitStage.Brief)
            Transition(searching, DiscoveryEffect.RestartWindow)
        } else {
            Transition(next)
        }
    }

    private fun receivingDevices(devices: List<TVDevice>): DiscoveryListState {
        val usable = devices.filter { it.tvProtocol != TVProtocol.Demo && it.host.isNotEmpty() }
        val candidates = DiscoveryMerge.deduplicated(usable, supportedProtocols)
        val permission = if (candidates.isNotEmpty()) {
            permission.handle(LocalNetworkPermission.Event.DevicesFound).permission
        } else {
            permission
        }
        val supported = candidates.filter { it.tvProtocol in supportedProtocols }
        val unsupportedProtocols = candidates.count { device ->
            device.tvProtocol !in supportedProtocols && device.tvProtocol != TVProtocol.Dlna
        }
        if (supported.isEmpty() && isListFromEarlierScan) {
            return copy(permission = permission, unsupportedProtocolCount = unsupportedProtocols)
        }
        return copy(
            permission = permission,
            unsupportedProtocolCount = unsupportedProtocols,
            tvs = DiscoveryMerge.rows(supported, keeping = tvs),
            isListFromEarlierScan = false,
        ).forgettingUnresponsive { tv -> supported.any(tv::isSameTVAs) }
    }

    private fun receivingUnsupported(devices: List<TVDevice>): DiscoveryListState {
        val usable = devices.filter { it.tvProtocol != TVProtocol.Demo && it.host.isNotEmpty() }
        val found = DiscoveryMerge.deduplicated(usable, supported = emptySet())
        val permission = if (found.isNotEmpty()) {
            permission.handle(LocalNetworkPermission.Event.DevicesFound).permission
        } else {
            permission
        }
        return copy(permission = permission, reportedUnsupportedCount = found.size)
            .forgettingUnresponsive { tv -> usable.any(tv::isSameTVAs) }
    }

    /**
     * The report wins over a row left from an earlier scan: that TV does not respond now. A TV that
     * answered in this scan stays a row: connecting to it says what is wrong, if anything still is.
     */
    private fun receivingUnresponsive(reported: List<UnresponsiveTV>): DiscoveryListState {
        val usable = reported.filter { it.tvProtocol in supportedProtocols && it.host.isNotEmpty() }
        if (!isListFromEarlierScan) {
            return hearing(usable.filterNot { tv -> tvs.any { tv.isSameTVAs(it.device) } })
        }
        val rows = tvs.filterNot { row -> usable.any { it.isSameTVAs(row.device) } }
        return copy(tvs = rows, isListFromEarlierScan = rows.isNotEmpty()).hearing(usable)
    }

    /**
     * [reported] are the TVs that announce themselves now without responding. The others in the list
     * fell silent: they may be restarting, so they stay for a while.
     */
    private fun hearing(reported: List<UnresponsiveTV>): DiscoveryListState {
        // A TV keeps its place, with what the last report says about it.
        val all = (unresponsiveTVs + reported).associateBy { it.id }.values.toList()
        return copy(unresponsiveTVs = all, silentTVIds = all.map { it.id }.toSet() - reported.map { it.id }.toSet())
    }

    /** Nothing listens to the network, or a new scan has not heard a TV yet. */
    private fun hearingNothing(): DiscoveryListState = hearing(emptyList())

    private fun forgettingUnresponsive(shouldForget: (UnresponsiveTV) -> Boolean): DiscoveryListState {
        val left = unresponsiveTVs.filterNot(shouldForget)
        return copy(unresponsiveTVs = left, silentTVIds = silentTVIds intersect left.map { it.id }.toSet())
    }

    private fun droppingEarlierScanList(): DiscoveryListState =
        if (isListFromEarlierScan) copy(tvs = emptyList(), isListFromEarlierScan = false) else this
}

/**
 * De-duplication of discovery results. Discovery already merges what it finds; this second pass
 * keeps the list correct even when two strategies report the same TV.
 */
internal object DiscoveryMerge {
    /**
     * One device per physical TV. Devices with the same id, a shared hardware id, the same MAC
     * address or (without MACs) the same address are merged; the best protocol wins: a supported one
     * first, then the order of [TVProtocol.entries].
     */
    fun deduplicated(devices: List<TVDevice>, supported: Set<TVProtocol>): List<TVDevice> {
        val result = mutableListOf<TVDevice>()
        for (device in devices) {
            val index = result.indexOfFirst { isSameTV(it, device) }
            if (index >= 0) {
                result[index] = merged(result[index], device, supported)
            } else {
                result += device
            }
        }
        return result
    }

    /**
     * Rows for [devices] that keep the identity and place of the rows already shown for the same TVs,
     * so the list never jumps; new TVs go to the end.
     */
    fun rows(devices: List<TVDevice>, keeping: List<DiscoveredTV>): List<DiscoveredTV> {
        val remaining = devices.toMutableList()
        val rows = mutableListOf<DiscoveredTV>()
        for (row in keeping) {
            val index = remaining.indexOfFirst { isSameTV(it, row.device) }
            if (index < 0) continue
            rows += DiscoveredTV(remaining.removeAt(index).copy(id = row.id))
        }
        remaining.mapTo(rows) { DiscoveredTV(it) }
        return rows
    }

    fun isSameTV(lhs: TVDevice, rhs: TVDevice): Boolean {
        if (lhs.id == rhs.id || lhs.hardwareIds.any { it in rhs.hardwareIds }) return true
        val left = lhs.macAddress
        val right = rhs.macAddress
        if (left != null && right != null) return left == right
        return isSameHost(lhs.host, rhs.host)
    }

    fun isSameHost(lhs: String, rhs: String): Boolean = hostKey(lhs) == hostKey(rhs)

    fun merged(lhs: TVDevice, rhs: TVDevice, supported: Set<TVProtocol>): TVDevice {
        val keepsLeft = rank(lhs.tvProtocol, supported) <= rank(rhs.tvProtocol, supported)
        val best = if (keepsLeft) lhs else rhs
        val other = if (keepsLeft) rhs else lhs
        return best.copy(
            manufacturer = best.manufacturer ?: other.manufacturer,
            model = best.model ?: other.model,
            macAddress = best.macAddress ?: other.macAddress,
            hardwareIds = best.hardwareIds + other.hardwareIds,
            name = if (best.name.isBlank()) other.name else best.name,
        )
    }

    /** Lower is better. */
    fun rank(tvProtocol: TVProtocol, supported: Set<TVProtocol>): Int {
        val order = TVProtocol.entries.indexOf(tvProtocol)
        return if (tvProtocol in supported) order else order + TVProtocol.entries.size
    }

    private fun hostKey(host: String): String = host.trim { it == '[' || it == ']' || it == ' ' }.lowercase(Locale.ROOT)
}
