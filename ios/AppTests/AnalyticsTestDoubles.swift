import BackendClient
import Foundation

@testable import Telemote

/// Stands in for `BackendClient` behind `UsageAnalytics`: answers as a test says and keeps what it
/// was sent, in order.
actor FakeTelemetrySender: TelemetrySending {
    struct Diagnostic: Hashable, Sendable {
        let kind: DiagnosticKind
        let payload: Data
    }

    /// What arrived, in order: `events` or `diagnostic`.
    private(set) var calls: [String] = []
    private(set) var batches: [[AnalyticsEvent]] = []
    private(set) var diagnostics: [Diagnostic] = []
    private(set) var clients: [TelemetryClient] = []
    /// The answers to the next calls, in order: an error is thrown, nil succeeds. Empty: success.
    private var answers: [BackendError?] = []
    private var duringNextCall: (@MainActor @Sendable () -> Void)?

    func answer(_ answers: [BackendError?]) {
        self.answers = answers
    }

    /// Runs `action` while the next call is under way, before it answers.
    func whileSending(_ action: @escaping @MainActor @Sendable () -> Void) {
        duringNextCall = action
    }

    func sendEvents(client: TelemetryClient, events: [AnalyticsEvent]) async throws -> EventBatchResult {
        calls.append("events")
        batches.append(events)
        clients.append(client)
        try await respond()
        return EventBatchResult(accepted: events.count, rejected: 0)
    }

    func sendDiagnostics(
        client: TelemetryClient,
        kind: DiagnosticKind,
        payload: Data
    ) async throws -> DiagnosticDelivery {
        calls.append("diagnostic")
        diagnostics.append(Diagnostic(kind: kind, payload: payload))
        clients.append(client)
        try await respond()
        return .stored
    }

    private func respond() async throws {
        if let action = duringNextCall {
            duringNextCall = nil
            await action()
        }
        guard !answers.isEmpty else { return }
        if let error = answers.removeFirst() {
            throw error
        }
    }
}

/// Stands in for MetricKit: started and stopped by `UsageAnalytics`, delivers when a test says.
@MainActor
final class FakeDiagnosticsSource: DiagnosticsSource {
    private(set) var isStarted = false
    private var forward: (@Sendable (Data, DiagnosticKind) -> Void)?

    func start(forwarding forward: @escaping @Sendable (Data, DiagnosticKind) -> Void) {
        isStarted = true
        self.forward = forward
    }

    func stop() {
        isStarted = false
        forward = nil
    }

    /// What MetricKit would hand over; nothing while stopped.
    func deliver(_ payload: Data, kind: DiagnosticKind) {
        forward?(payload, kind)
    }
}

/// The device clock of `UsageAnalytics`, moved by hand.
@MainActor
final class ManualDate {
    var now = Date(timeIntervalSince1970: 1_797_000_000)

    func advance(by seconds: TimeInterval) {
        now = now.addingTimeInterval(seconds)
    }
}
