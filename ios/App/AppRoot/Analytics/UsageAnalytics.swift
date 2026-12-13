import BackendClient
import Foundation
import SettingsFeature

/// Sends what `UsageAnalytics` records: `BackendClient` in the app, a fake in tests.
protocol TelemetrySending: Sendable {
    func sendEvents(client: TelemetryClient, events: [AnalyticsEvent]) async throws -> EventBatchResult
    func sendDiagnostics(
        client: TelemetryClient,
        kind: DiagnosticKind,
        payload: Data
    ) async throws -> DiagnosticDelivery
}

extension BackendClient: TelemetrySending {}

/// Where MetricKit payloads come from: MetricKit in the app, a fake in tests. Started only while
/// the user shares usage and diagnostics.
@MainActor
protocol DiagnosticsSource: AnyObject {
    func start(forwarding forward: @escaping @Sendable (Data, DiagnosticKind) -> Void)
    func stop()
}

/// Consented usage events and MetricKit diagnostics (ADR 0004, #25). While the user shares usage
/// and diagnostics it queues events at the server clock's time and sends them in batches of up to
/// 100, with the MetricKit payloads (redacted first). The rules of docs/API.md: a 202 or a 400
/// ends a batch and a 413 drops it; a 429 (after its Retry-After), a 5xx (after five minutes), a
/// network failure or a missing session (after a minute) keeps it for a later try. Turning sharing
/// off deletes everything waiting and stops MetricKit forwarding before `setSharing(false)`
/// returns.
@MainActor
final class UsageAnalytics {
    let consent: UsageSharingConsent
    private let queue: EventQueue
    private let diagnostics: PendingDiagnostics
    private let sender: any TelemetrySending
    private var client: TelemetryClient
    private let serverNow: @MainActor () -> Date
    private let now: @MainActor () -> Date
    private let diagnosticsSource: (any DiagnosticsSource)?
    /// No sending before this time, after a failure the server or the network asked to wait out.
    private var notBefore: Date?
    private var isSending = false
    /// Changes whenever everything waiting is deleted, so that the answer to a batch sent before
    /// removes nothing newer.
    private var generation = 0

    /// A queue this long is sent at once rather than at the next launch or return to the app.
    static let sendThreshold = 20
    /// The wait after a server failure that gave no Retry-After.
    static let serverFailureWait: TimeInterval = 300
    /// The wait after a network failure, or without a session to send with.
    static let retryWait: TimeInterval = 60

    /// - Parameters:
    ///   - directory: where the queue and the waiting diagnostics live; nil keeps them in memory.
    ///   - client: this build, as `BackendClient.telemetryClient(osVersion:environment:locale:)`
    ///     describes it.
    ///   - serverNow: the server clock's time, for the events' `at`.
    ///   - now: the device clock, for waits.
    init(
        consent: UsageSharingConsent,
        sender: any TelemetrySending,
        client: TelemetryClient,
        directory: URL?,
        serverNow: @escaping @MainActor () -> Date,
        now: @escaping @MainActor () -> Date = { Date() },
        diagnosticsSource: (any DiagnosticsSource)? = nil
    ) {
        self.consent = consent
        self.sender = sender
        self.client = client
        self.serverNow = serverNow
        self.now = now
        self.diagnosticsSource = diagnosticsSource
        queue = EventQueue(fileURL: directory?.appending(path: "events.json"))
        let diagnosticsDirectory = directory?.appending(path: "diagnostics", directoryHint: .isDirectory)
        diagnostics = PendingDiagnostics(directory: diagnosticsDirectory)
        if consent.isSharing {
            startDiagnostics()
        } else {
            // Left over from a crash between an off and the deletion: never sent.
            queue.removeAll()
            diagnostics.removeAll()
        }
    }

    /// The events waiting, oldest first.
    var queuedEvents: [AnalyticsEvent] { queue.events }
    /// The MetricKit payloads waiting.
    var queuedDiagnosticsCount: Int { diagnostics.items.count }

    /// The Settings switch (and onboarding's question) over this consent.
    var setting: UsageSharingSetting {
        UsageSharingSetting(
            isOn: { [weak self] in self?.consent.isSharing ?? false },
            record: { [weak self] isOn in self?.setSharing(isOn) }
        )
    }

    /// Records the answer. Off deletes the queue and the waiting diagnostics and stops MetricKit
    /// forwarding, all before it returns.
    func setSharing(_ isOn: Bool) {
        consent.record(isOn)
        if isOn {
            startDiagnostics()
        } else {
            diagnosticsSource?.stop()
            discardQueued()
        }
    }

    /// Queues `event` while the user shares; otherwise it is not recorded at all.
    func record(_ event: UsageEvent) {
        guard consent.isSharing else { return }
        queue.append(event.event(at: serverNow()))
        if queue.events.count >= Self.sendThreshold {
            Task { await send() }
        }
    }

    /// Deletes what waits to be sent (the account was deleted, or sharing turned off).
    func discardQueued() {
        queue.removeAll()
        diagnostics.removeAll()
        generation += 1
        notBefore = nil
    }

    /// Fills in where the build comes from once it is known.
    func setEnvironment(_ environment: TelemetryClient.Environment?) {
        client.environment = environment
    }

    /// A MetricKit payload: redacted and sent while the user shares, kept for a later try when
    /// that fails.
    func forward(_ payload: Data, kind: DiagnosticKind) async {
        guard consent.isSharing, let redacted = DiagnosticRedaction.redacted(payload) else { return }
        diagnostics.add(redacted, kind: kind)
        await send()
    }

    /// Sends the waiting diagnostics, then the events, until nothing waits, the user stops
    /// sharing, or a failure says to wait.
    func send() async {
        guard consent.isSharing, !isSending else { return }
        if let notBefore, now() < notBefore { return }
        isSending = true
        defer { isSending = false }
        notBefore = nil
        while consent.isSharing, let item = diagnostics.items.first {
            guard await deliver(item) else { return }
        }
        while consent.isSharing, !queue.events.isEmpty {
            let batch = Array(queue.events.prefix(BackendClient.maximumEventsPerBatch))
            guard await deliver(batch) else { return }
        }
    }

    /// True when the payload is done (stored, refused or too large) and the next can go.
    private func deliver(_ item: PendingDiagnostics.Item) async -> Bool {
        let started = generation
        let outcome = await Self.outcome {
            _ = try await self.sender.sendDiagnostics(client: self.client, kind: item.kind, payload: item.payload)
        }
        guard generation == started else { return false }
        return finish(outcome) { diagnostics.remove(item) }
    }

    /// True when the batch is done (answered or too large) and the next can go.
    private func deliver(_ batch: [AnalyticsEvent]) async -> Bool {
        let started = generation
        let outcome = await Self.outcome {
            _ = try await self.sender.sendEvents(client: self.client, events: batch)
        }
        guard generation == started else { return false }
        return finish(outcome) { queue.removeFirst(batch.count) }
    }

    private func finish(_ outcome: SendOutcome, remove: () -> Void) -> Bool {
        switch outcome {
        case .done:
            remove()
            return true
        case .wait(let seconds):
            notBefore = now().addingTimeInterval(seconds)
            return false
        }
    }

    private func startDiagnostics() {
        diagnosticsSource?.start { [weak self] payload, kind in
            Task { @MainActor in
                await self?.forward(payload, kind: kind)
            }
        }
    }

    /// What became of a request: done (delete it) or wait (keep it, and send nothing for `seconds`).
    enum SendOutcome: Equatable {
        case done
        case wait(seconds: TimeInterval)
    }

    static func outcome(of send: () async throws -> Void) async -> SendOutcome {
        do {
            try await send()
            return .done
        } catch let error as BackendError {
            return outcome(for: error)
        } catch {
            return .wait(seconds: retryWait)
        }
    }

    static func outcome(for error: BackendError) -> SendOutcome {
        switch error {
        case .payloadTooLarge, .invalidResponse:
            .done
        case .rateLimited(let seconds):
            .wait(seconds: TimeInterval(max(seconds, 1)))
        case .server:
            .wait(seconds: serverFailureWait)
        default:
            // Offline, cancelled, no session, or nothing these endpoints answer: try again later.
            .wait(seconds: retryWait)
        }
    }
}
