import Foundation
import RemoteCore
import Synchronization
import Testing

@testable import OnboardingFeature

/// A clock that moves only when a test advances it.
final class TestClock: Clock, Sendable {
    struct Instant: InstantProtocol {
        var offset: Swift.Duration

        func advanced(by duration: Swift.Duration) -> Instant {
            Instant(offset: offset + duration)
        }

        func duration(to other: Instant) -> Swift.Duration {
            other.offset - offset
        }

        static func < (lhs: Instant, rhs: Instant) -> Bool {
            lhs.offset < rhs.offset
        }
    }

    private struct Sleeper {
        var deadline: Instant
        var continuation: CheckedContinuation<Void, any Error>
    }

    private enum Registration {
        case cancelled
        case due
        case sleeping
    }

    private struct State {
        var now = Instant(offset: .zero)
        var nextID = 0
        var sleepers: [Int: Sleeper] = [:]
        /// Sleeps whose task was cancelled before their continuation was stored.
        var cancelledEarly: Set<Int> = []
    }

    private let state = Mutex(State())

    var now: Instant {
        state.withLock { $0.now }
    }

    var minimumResolution: Swift.Duration { .zero }

    /// How many tasks sleep on this clock right now.
    var sleeperCount: Int {
        state.withLock { $0.sleepers.count }
    }

    func sleep(until deadline: Instant, tolerance: Swift.Duration? = nil) async throws {
        try Task.checkCancellation()
        let id = state.withLock { state in
            state.nextID += 1
            return state.nextID
        }
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, any Error>) in
                let registration = state.withLock { state -> Registration in
                    if state.cancelledEarly.remove(id) != nil {
                        return .cancelled
                    }
                    if deadline <= state.now {
                        return .due
                    }
                    state.sleepers[id] = Sleeper(deadline: deadline, continuation: continuation)
                    return .sleeping
                }
                switch registration {
                case .cancelled:
                    continuation.resume(throwing: CancellationError())
                case .due:
                    continuation.resume()
                case .sleeping:
                    break
                }
            }
        } onCancel: {
            let sleeper = state.withLock { state -> Sleeper? in
                if let sleeper = state.sleepers.removeValue(forKey: id) {
                    return sleeper
                }
                state.cancelledEarly.insert(id)
                return nil
            }
            sleeper?.continuation.resume(throwing: CancellationError())
        }
    }

    /// Moves time forward and wakes every sleeper that is now due.
    func advance(by duration: Swift.Duration) {
        let due = state.withLock { state -> [CheckedContinuation<Void, any Error>] in
            state.now = state.now.advanced(by: duration)
            let now = state.now
            let ready = state.sleepers.filter { $0.value.deadline <= now }
            for id in ready.keys {
                state.sleepers.removeValue(forKey: id)
            }
            return ready.values.map(\.continuation)
        }
        for continuation in due {
            continuation.resume()
        }
    }
}

/// A discovery service the test drives: every `scan()` opens a stream the test feeds.
final class FakeDiscovery: TVDiscovering {
    typealias Probe = @Sendable (String) async throws -> ProbeResult
    typealias Explanation = @Sendable (String) async -> UnreachableReason?

    private struct State {
        var scans: [AsyncStream<DiscoveryUpdate>.Continuation] = []
        var endedScans = 0
        var probe: Probe?
        var probedHosts: [String] = []
        var explanation: Explanation?
        var explainedHosts: [String] = []
    }

    private let state = Mutex(State())

    /// How many scans started.
    var scanCount: Int {
        state.withLock { $0.scans.count }
    }

    /// How many scans ended (cancelled by the model or finished by the test).
    var endedScanCount: Int {
        state.withLock { $0.endedScans }
    }

    var probedHosts: [String] {
        state.withLock { $0.probedHosts }
    }

    /// The addresses the model asked `unreachableReason(host:)` about.
    var explainedHosts: [String] {
        state.withLock { $0.explainedHosts }
    }

    func scan() -> AsyncStream<DiscoveryUpdate> {
        let (stream, continuation) = AsyncStream.makeStream(of: DiscoveryUpdate.self)
        continuation.onTermination = { [weak self] _ in
            self?.state.withLock { $0.endedScans += 1 }
        }
        state.withLock { $0.scans.append(continuation) }
        return stream
    }

    /// Sends an update to the newest scan.
    func send(_ update: DiscoveryUpdate) {
        let continuation = state.withLock { $0.scans.last }
        continuation?.yield(update)
    }

    /// Ends the newest scan, as if the scanner stopped on its own.
    func finishScan() {
        let continuation = state.withLock { $0.scans.last }
        continuation?.finish()
    }

    func setProbe(_ probe: @escaping Probe) {
        state.withLock { $0.probe = probe }
    }

    func probe(host: String) async throws -> ProbeResult {
        let probe = state.withLock { state in
            state.probedHosts.append(host)
            return state.probe
        }
        guard let probe else { return .notFound }
        return try await probe(host)
    }

    func setExplanation(_ explanation: @escaping Explanation) {
        state.withLock { $0.explanation = explanation }
    }

    func unreachableReason(host: String) async -> UnreachableReason? {
        let explanation = state.withLock { state in
            state.explainedHosts.append(host)
            return state.explanation
        }
        guard let explanation else { return nil }
        return await explanation(host)
    }
}

/// Records every hand-off.
@MainActor
final class RouteRecorder {
    var selected: [TVDevice] = []
    var helpRequests: [DiscoveryHelpRequest] = []
    var demoCount = 0
    var finishedCount = 0

    var discoveryRoutes: DiscoveryRoutes {
        DiscoveryRoutes(
            selectTV: { self.selected.append($0) },
            needHelp: { self.helpRequests.append($0) },
            tryDemo: { self.demoCount += 1 }
        )
    }

    var onboardingRoutes: OnboardingRoutes {
        OnboardingRoutes(
            selectTV: { self.selected.append($0) },
            needHelp: { self.helpRequests.append($0) },
            tryDemo: { self.demoCount += 1 },
            finished: { self.finishedCount += 1 }
        )
    }
}

/// Polls `condition` until it holds or `timeout` of real time passes. Model work hops between
/// tasks, so tests wait for its visible result instead of counting yields.
@MainActor
func eventually(timeout: Duration = .seconds(5), _ condition: () -> Bool) async -> Bool {
    let deadline = ContinuousClock.now.advanced(by: timeout)
    while !condition() {
        if ContinuousClock.now >= deadline {
            return false
        }
        try? await Task.sleep(for: .milliseconds(2))
    }
    return true
}

/// Waits like `eventually` and records an issue at the caller when `condition` never holds.
@MainActor
func expectEventually(
    _ comment: Comment? = nil,
    sourceLocation: SourceLocation = #_sourceLocation,
    _ condition: () -> Bool
) async {
    let held = await eventually(condition)
    #expect(held, comment, sourceLocation: sourceLocation)
}

enum Samples {
    static let phaseOneProtocols: Set<TVProtocol> = [.samsungTizen, .lgWebOS, .rokuECP, .androidTVRemote]

    static func tv(
        _ tvProtocol: TVProtocol,
        name: String = "Living Room TV",
        host: String = "192.168.1.20",
        manufacturer: String? = nil,
        model: String? = nil,
        mac: String? = nil,
        hardwareIDs: Set<String> = []
    ) -> TVDevice {
        TVDevice(
            tvProtocol: tvProtocol,
            manufacturer: manufacturer,
            model: model,
            name: name,
            host: host,
            macAddress: mac.flatMap { MACAddress($0) },
            hardwareIDs: hardwareIDs
        )
    }

    static let samsung = tv(.samsungTizen, name: "Living Room TV", host: "192.168.1.20", model: "QN65Q80C")
    static let lg = tv(.lgWebOS, name: "Bedroom TV", host: "192.168.1.30", model: "OLED55C3")
    static let roku = tv(.rokuECP, name: "Kitchen Roku", host: "192.168.1.40", manufacturer: "TCL")
    /// `samsung` before anybody saved it, while it announces itself but does not respond.
    static let unresponsiveSamsung = UnresponsiveTV(
        id: "uuid:samsung-1",
        tvProtocol: .samsungTizen,
        host: samsung.host
    )
}

extension DiscoveryDependencies {
    static func test(
        _ discovery: FakeDiscovery,
        clock: TestClock,
        supported: Set<TVProtocol> = Samples.phaseOneProtocols,
        isDemoAvailable: Bool = true,
        allowsLoopback: Bool = false
    ) -> DiscoveryDependencies {
        DiscoveryDependencies(
            discovery: discovery,
            supportedProtocols: supported,
            isDemoAvailable: isDemoAvailable,
            allowsLoopbackAddresses: allowsLoopback,
            clock: clock
        )
    }
}
