import Foundation
import Observation
import RemoteCore

/// The live discovery list (spec §5, §8.1): TVs appear as they are found; after a few seconds
/// without one, manual entry and help move up while the search goes on, for up to 5 minutes of
/// foreground time (`DiscoveryTimings.emptyAfter`) before the empty state; a refused local network
/// permission shows the recovery screen, and coming back from Settings checks again. Used in
/// onboarding and whenever the user adds a TV. The view passes every scene phase on
/// (`appBecameActive()`, `appBecameInactive()`, `appWentToBackground()`).
@MainActor
@Observable
public final class DiscoveryListModel {
    /// Everything the screen shows.
    public private(set) var state: DiscoveryListState
    /// The manual IP entry sheet.
    public let manualEntry: ManualEntryModel
    /// Bind the manual entry sheet to this, and call `manualEntryDismissed()` from its
    /// `onDismiss`.
    public var isManualEntryPresented: Bool
    /// Whether to offer the Demo TV.
    public let isDemoAvailable: Bool
    /// Where the screen hands off.
    @ObservationIgnored public var routes: DiscoveryRoutes

    @ObservationIgnored private let discovery: any TVDiscovering
    @ObservationIgnored private let clock: any Clock<Duration>
    @ObservationIgnored private let timings: DiscoveryTimings
    @ObservationIgnored private var scanRequests: AsyncStream<Int>.Continuation?
    @ObservationIgnored private var scanGeneration = 0
    @ObservationIgnored private var runCount = 0
    @ObservationIgnored private var pendingRoute: PendingRoute?
    /// Foreground time the search window used before the app last went to the background.
    @ObservationIgnored private var windowElapsed = Duration.zero
    /// Foreground time since the search window started or went on.
    @ObservationIgnored private var windowStopwatch: Stopwatch?
    @ObservationIgnored private var activationGraceTask: Task<Void, Never>?
    /// One for each TV that does not respond and fell silent.
    @ObservationIgnored private var restartGraceTasks: [UnresponsiveTV.ID: Task<Void, Never>] = [:]

    private enum PendingRoute {
        case selectTV(TVDevice)
        case help(DiscoveryHelpRequest)
    }

    public init(dependencies: DiscoveryDependencies, routes: DiscoveryRoutes = .unhandled) {
        state = DiscoveryListState(supportedProtocols: dependencies.supportedProtocols)
        manualEntry = ManualEntryModel(dependencies: dependencies)
        isManualEntryPresented = false
        isDemoAvailable = dependencies.isDemoAvailable
        self.routes = routes
        discovery = dependencies.discovery
        clock = dependencies.clock
        timings = dependencies.timings
        manualEntry.onOutcome = { [weak self] outcome in
            self?.manualEntryEnded(outcome)
        }
    }

    public var phase: DiscoveryPhase { state.phase }
    public var tvs: [DiscoveredTV] { state.tvs }
    /// TVs that are on the network but do not respond: the screen asks the user to restart them. With
    /// no other TV found, that is all it shows (`DiscoveryPhase.notResponding`).
    public var unresponsiveTVs: [UnresponsiveTV] { state.unresponsiveTVs }
    public var unsupportedCount: Int { state.unsupportedCount }
    /// True while a scan runs (a small "searching" indicator next to found TVs).
    public var isScanning: Bool { state.status == .scanning }
    /// True while access is checked again after Settings (a spinner on the recovery screen).
    public var isRecheckingAccess: Bool { state.permission.status == .rechecking }

    // MARK: - Lifecycle

    /// Scans while the screen is visible: call it from the view's `.task`. It returns when that
    /// task is cancelled, which stops the scan. One `run()` at a time.
    public func run() async {
        scanRequests?.finish()
        runCount += 1
        let thisRun = runCount
        let (requests, continuation) = AsyncStream.makeStream(of: Int.self, bufferingPolicy: .bufferingNewest(1))
        scanRequests = continuation
        requestScan(clearingList: false)
        var current: Task<Void, Never>?
        for await generation in requests where generation == scanGeneration {
            current?.cancel()
            await current?.value
            current = nil
            // While the app is in the background, nothing scans until it comes back.
            guard generation == scanGeneration, state.status != .paused else { continue }
            current = Task {
                await self.scan(generation: generation)
            }
        }
        current?.cancel()
        await current?.value
        // A newer run() took over; it owns the state now.
        guard thisRun == runCount else { return }
        scanRequests = nil
        apply(.scanStopped)
    }

    /// "Search again": clears the list and starts a new scan, with a new search window.
    public func searchAgain() {
        requestScan(clearingList: true)
    }

    /// Call when the app is no longer active (scene phase `.inactive`), as under iOS's own local
    /// network prompt: a refusal that arrives now waits for `appBecameActive()`.
    public func appBecameInactive() {
        activationGraceTask?.cancel()
        apply(.appBecameInactive)
    }

    /// Call when the app goes to the background (scene phase `.background`): the scan stops, and
    /// the search window waits for `appBecameActive()`.
    public func appWentToBackground() {
        activationGraceTask?.cancel()
        if apply(.appWentToBackground) == .pauseScan {
            pauseScan()
        }
    }

    /// Call when the app becomes active (scene phase `.active`): checks access again after the
    /// user visited Settings, goes on with a search that waited in the background, and starts a
    /// new search when the last one is over. A typed address that this device could not reach is
    /// checked again too.
    public func appBecameActive() {
        startActivationGrace()
        if isManualEntryPresented {
            manualEntry.appBecameActive()
        }
        switch apply(.appBecameActive) {
        case .restartScan:
            requestScan(clearingList: false)
        case .resumeScan:
            resumeScan()
        case .pauseScan, nil:
            break
        }
    }

    /// The user tapped "Open Settings" on the recovery screen.
    public func openSettingsTapped() {
        apply(.openSettingsTapped)
    }

    /// The user tapped "Check again" on the recovery screen.
    public func checkAgainTapped() {
        if apply(.checkAgainTapped) == .restartScan {
            requestScan(clearingList: false)
        }
    }

    // MARK: - State

    /// Every event goes through here, so that what depends on the TVs that do not respond follows:
    /// the timers of the silent ones, and what the manual entry says about their addresses.
    @discardableResult
    private func apply(_ event: DiscoveryEvent) -> DiscoveryEffect? {
        let effect = state.apply(event)
        updateRestartGraceTasks()
        manualEntry.unresponsiveTVs = state.unresponsiveTVs
        return effect
    }

    /// Runs one timer for each silent TV, from the moment it fell silent. The time in the background
    /// counts too: the advice must not outlive the restart.
    private func updateRestartGraceTasks() {
        let silentIDs = state.silentTVIDs
        for (id, task) in restartGraceTasks where !silentIDs.contains(id) {
            task.cancel()
            restartGraceTasks[id] = nil
        }
        for id in silentIDs where restartGraceTasks[id] == nil {
            let clock = clock
            let grace = timings.restartGrace
            restartGraceTasks[id] = Task { [weak self] in
                try? await clock.sleep(for: grace)
                guard !Task.isCancelled else { return }
                self?.apply(.restartGracePassed(id))
            }
        }
    }

    // MARK: - Activation

    /// Gives discovery `activationGrace` to see that connections get out again after the user
    /// allowed access; a refusal that still stands then counts.
    private func startActivationGrace() {
        activationGraceTask?.cancel()
        let clock = clock
        let grace = timings.activationGrace
        activationGraceTask = Task { [weak self] in
            try? await clock.sleep(for: grace)
            guard !Task.isCancelled else { return }
            self?.apply(.activationGracePassed)
        }
    }

    // MARK: - Scanning

    /// Starts a scan with a new search window.
    private func requestScan(clearingList: Bool) {
        guard let scanRequests else { return }
        scanGeneration += 1
        windowElapsed = .zero
        startWindowStopwatch()
        apply(.scanStarted(clearsList: clearingList))
        scanRequests.yield(scanGeneration)
    }

    /// Stops the scan and keeps the foreground time the search window used.
    private func pauseScan() {
        windowElapsed += windowStopwatch?.elapsed ?? .zero
        windowStopwatch = nil
        scanGeneration += 1
        scanRequests?.yield(scanGeneration)
    }

    /// Scans again for the rest of the search window.
    private func resumeScan() {
        guard let scanRequests else { return }
        scanGeneration += 1
        startWindowStopwatch()
        apply(.scanResumed)
        scanRequests.yield(scanGeneration)
    }

    private func startWindowStopwatch() {
        let clock = clock
        windowStopwatch = Stopwatch(clock: clock)
    }

    private func scan(generation: Int) async {
        let updates = discovery.scan()
        let clock = clock
        let timings = timings
        // Foreground time the search window used before this scan: the timers fire after the rest.
        let elapsed = windowElapsed
        let isRechecking = isRecheckingAccess
        await withDiscardingTaskGroup { group in
            group.addTask {
                do {
                    if elapsed < timings.slowAfter {
                        try await clock.sleep(for: timings.slowAfter - elapsed)
                        await self.timerFired(.slowThresholdPassed, generation: generation)
                    }
                    try await clock.sleep(for: timings.emptyAfter - max(elapsed, timings.slowAfter))
                    await self.timerFired(.emptyThresholdPassed, generation: generation)
                } catch {
                    return
                }
            }
            if isRechecking {
                group.addTask {
                    do {
                        try await clock.sleep(for: timings.recheckGrace)
                    } catch {
                        return
                    }
                    await self.timerFired(.recheckGracePassed, generation: generation)
                }
            }
            for await update in updates {
                guard generation == scanGeneration else { break }
                apply(.received(update))
            }
            if generation == scanGeneration, !Task.isCancelled {
                apply(.scanFinished)
            }
            group.cancelAll()
        }
    }

    private func timerFired(_ event: DiscoveryEvent, generation: Int) {
        guard generation == scanGeneration else { return }
        apply(event)
    }
}

// MARK: - Hand-offs

extension DiscoveryListModel {
    public func select(_ tv: DiscoveredTV) {
        routes.selectTV(tv.device)
    }

    public func showManualEntry() {
        manualEntry.prepareForPresentation()
        pendingRoute = nil
        isManualEntryPresented = true
    }

    /// Call from the manual entry sheet's `onDismiss`: the hand-off the sheet asked for runs once
    /// the sheet is gone, so pairing or troubleshooting never fights its dismissal.
    public func manualEntryDismissed() {
        manualEntry.cancel()
        isManualEntryPresented = false
        guard let route = pendingRoute else { return }
        pendingRoute = nil
        switch route {
        case .selectTV(let device):
            routes.selectTV(device)
        case .help(let request):
            routes.needHelp(request)
        }
    }

    public func needHelpTapped() {
        if phase == .notResponding, let tv = unresponsiveTVs.first {
            needHelpTapped(for: tv)
            return
        }
        let reason: DiscoveryHelpRequest.Reason
        switch phase {
        case .permissionDenied:
            reason = .localNetworkDenied
        case .noNetwork:
            reason = .noNetwork
        case .idle, .searching, .slow, .empty, .found, .notResponding:
            reason = .tvNotFound
        }
        routes.needHelp(DiscoveryHelpRequest(reason: reason))
    }

    /// Help with a TV that does not respond, from its own row.
    public func needHelpTapped(for tv: UnresponsiveTV) {
        routes.needHelp(DiscoveryHelpRequest(tv))
    }

    public func tryDemoTapped() {
        guard isDemoAvailable else { return }
        routes.tryDemo()
    }

    private func manualEntryEnded(_ outcome: ManualEntryOutcome) {
        switch outcome {
        case .found(let device):
            pendingRoute = .selectTV(device)
        case .needsHelp(let request):
            pendingRoute = .help(request)
        }
        isManualEntryPresented = false
    }
}
