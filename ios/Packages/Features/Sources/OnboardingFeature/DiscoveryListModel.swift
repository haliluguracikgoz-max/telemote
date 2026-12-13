import Foundation
import Observation
import RemoteCore

/// The live discovery list (spec §5, §8.1): TVs appear as they are found; after a few seconds
/// without one, manual entry and help move up; a refused local network permission shows the
/// recovery screen, and coming back from Settings checks again. Used in onboarding and whenever
/// the user adds a TV.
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
            current = Task {
                await self.scan(generation: generation)
            }
        }
        current?.cancel()
        await current?.value
        // A newer run() took over; it owns the state now.
        guard thisRun == runCount else { return }
        scanRequests = nil
        state.apply(.scanStopped)
    }

    /// "Search again": clears the list and starts a new scan.
    public func searchAgain() {
        requestScan(clearingList: true)
    }

    /// Call when the app becomes active (scene phase `.active`): checks access again after the
    /// user visited Settings, and restarts a scan that ended in the background.
    public func appBecameActive() {
        if state.apply(.appBecameActive) == .restartScan {
            requestScan(clearingList: false)
        }
    }

    /// The user tapped "Open Settings" on the recovery screen.
    public func openSettingsTapped() {
        state.apply(.openSettingsTapped)
    }

    /// The user tapped "Check again" on the recovery screen.
    public func checkAgainTapped() {
        if state.apply(.checkAgainTapped) == .restartScan {
            requestScan(clearingList: false)
        }
    }

    // MARK: - Hand-offs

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
        let reason: DiscoveryHelpRequest.Reason
        switch phase {
        case .permissionDenied:
            reason = .localNetworkDenied
        case .noNetwork:
            reason = .noNetwork
        case .idle, .searching, .slow, .empty, .found:
            reason = .tvNotFound
        }
        routes.needHelp(DiscoveryHelpRequest(reason: reason))
    }

    public func tryDemoTapped() {
        guard isDemoAvailable else { return }
        routes.tryDemo()
    }

    // MARK: - Scanning

    private func requestScan(clearingList: Bool) {
        guard let scanRequests else { return }
        scanGeneration += 1
        state.apply(.scanStarted(clearsList: clearingList))
        scanRequests.yield(scanGeneration)
    }

    private func scan(generation: Int) async {
        let updates = discovery.scan()
        let clock = clock
        let timings = timings
        let isRechecking = isRecheckingAccess
        await withDiscardingTaskGroup { group in
            group.addTask {
                do {
                    try await clock.sleep(for: timings.slowAfter)
                    await self.timerFired(.slowThresholdPassed, generation: generation)
                    try await clock.sleep(for: timings.emptyAfter - timings.slowAfter)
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
                state.apply(.received(update))
            }
            if generation == scanGeneration, !Task.isCancelled {
                state.apply(.scanFinished)
            }
            group.cancelAll()
        }
    }

    private func timerFired(_ event: DiscoveryEvent, generation: Int) {
        guard generation == scanGeneration else { return }
        state.apply(event)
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
