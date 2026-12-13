import Foundation
import Observation
import RemoteCore

/// How a manual address entry ended.
public enum ManualEntryOutcome: Hashable, Sendable {
    /// A supported TV answered: pair it.
    case found(TVDevice)
    /// The user asked for help after a failed check.
    case needsHelp(DiscoveryHelpRequest)
}

/// Manual IP entry: the user types the TV's address, the model validates it and asks the address
/// which TV it is (unicast probe), so the user never has to pick a brand.
@MainActor
@Observable
public final class ManualEntryModel {
    public enum Status: Hashable, Sendable {
        /// Typing; nothing checked yet.
        case editing
        /// The text is not a usable address.
        case invalid(ManualHostError)
        /// Asking the address which TV it is.
        case checking(address: String)
        /// A supported TV answered; the sheet closes and pairing starts.
        case found(address: String)
        /// Nothing answered, or the check timed out.
        case notFound(address: String)
        /// A device answered, but this build cannot control it.
        case unsupported(address: String, tvProtocol: TVProtocol)
    }

    /// What the user typed.
    public var text: String
    /// The result for `checkedText`.
    public private(set) var status: Status
    /// The text `status` belongs to: a result for older text is not shown (`visibleStatus`).
    public private(set) var checkedText: String?

    @ObservationIgnored var onOutcome: (@MainActor (ManualEntryOutcome) -> Void)?
    @ObservationIgnored private let discovery: any TVDiscovering
    @ObservationIgnored private let supportedProtocols: Set<TVProtocol>
    @ObservationIgnored private let allowsLoopback: Bool
    @ObservationIgnored private let clock: any Clock<Duration>
    @ObservationIgnored private let timeout: Duration
    @ObservationIgnored private var attempt = 0
    @ObservationIgnored private var probeTask: Task<Void, Never>?
    @ObservationIgnored private var timeoutTask: Task<Void, Never>?

    init(dependencies: DiscoveryDependencies) {
        text = ""
        status = .editing
        checkedText = nil
        discovery = dependencies.discovery
        supportedProtocols = dependencies.supportedProtocols
        allowsLoopback = dependencies.allowsLoopbackAddresses
        clock = dependencies.clock
        timeout = dependencies.timings.probeTimeout
    }

    /// The status for what is typed now. A check in progress always shows; an older result is
    /// hidden as soon as the text changes.
    public var visibleStatus: Status {
        switch status {
        case .checking, .found:
            return status
        default:
            return text == checkedText ? status : .editing
        }
    }

    public var isChecking: Bool {
        if case .checking = status {
            return true
        }
        return false
    }

    /// Whether Connect is enabled.
    public var canSubmit: Bool {
        !isChecking && !ManualHostParser.normalized(text).isEmpty
    }

    /// Validates the text, then asks that address which TV it is. Returns the check's task (tests
    /// await it); nil when nothing started.
    @discardableResult
    public func submit() -> Task<Void, Never>? {
        guard !isChecking else { return nil }
        let typed = text
        checkedText = typed
        switch ManualHostParser.parse(typed, allowsLoopback: allowsLoopback) {
        case .failure(let error):
            status = .invalid(error)
            return nil
        case .success(let host):
            return startCheck(host.address)
        }
    }

    /// The user asked for help after a failed check.
    public func needHelpTapped() {
        let request: DiscoveryHelpRequest
        switch status {
        case .unsupported(_, let tvProtocol):
            request = DiscoveryHelpRequest(reason: .deviceNotSupported, tvProtocol: tvProtocol)
        default:
            request = DiscoveryHelpRequest(reason: .addressNotAnswering)
        }
        onOutcome?(.needsHelp(request))
    }

    /// Stops a running check (Cancel, or the sheet closed).
    public func cancel() {
        attempt += 1
        stopTasks()
        if isChecking {
            status = .editing
        }
    }

    /// Prepares the sheet for a new entry: the last address stays (handy after a failed pairing),
    /// old results go.
    func prepareForPresentation() {
        cancel()
        status = .editing
        checkedText = nil
    }

    private func startCheck(_ address: String) -> Task<Void, Never> {
        attempt += 1
        let current = attempt
        status = .checking(address: address)
        let discovery = discovery
        let clock = clock
        let timeout = timeout
        timeoutTask = Task {
            do {
                try await clock.sleep(for: timeout)
            } catch {
                return
            }
            self.finishCheck(.notFound, attempt: current)
        }
        let task = Task {
            let result = (try? await discovery.probe(host: address)) ?? .notFound
            self.finishCheck(result, attempt: current)
        }
        probeTask = task
        return task
    }

    /// `result` is `.notFound` when nothing answered, the check failed or it timed out.
    private func finishCheck(_ result: ProbeResult, attempt finished: Int) {
        guard finished == attempt, case .checking(let address) = status else { return }
        attempt += 1
        stopTasks()
        switch result {
        case .notFound:
            status = .notFound(address: address)
        case .unsupported(let device):
            status = .unsupported(address: address, tvProtocol: device.tvProtocol)
        case .found(let device):
            guard supportedProtocols.contains(device.tvProtocol) else {
                status = .unsupported(address: address, tvProtocol: device.tvProtocol)
                return
            }
            status = .found(address: address)
            onOutcome?(.found(device))
        }
    }

    private func stopTasks() {
        probeTask?.cancel()
        timeoutTask?.cancel()
        probeTask = nil
        timeoutTask = nil
    }
}
