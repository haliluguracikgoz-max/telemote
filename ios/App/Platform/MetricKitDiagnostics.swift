import BackendClient
import Foundation

#if canImport(MetricKit)
import MetricKit
#endif

/// MetricKit's daily metrics and its diagnostics (crashes, hangs, CPU and disk-write exceptions),
/// handed to `UsageAnalytics` while the user shares usage and diagnostics: subscribed only then
/// (ADR 0004).
@MainActor
final class MetricKitDiagnostics: DiagnosticsSource {
    #if canImport(MetricKit)
    private var subscriber: Subscriber?
    #endif

    func start(forwarding forward: @escaping @Sendable (Data, DiagnosticKind) -> Void) {
        #if canImport(MetricKit)
        guard subscriber == nil else { return }
        let added = Subscriber(forward: forward)
        subscriber = added
        MXMetricManager.shared.add(added)
        #endif
    }

    func stop() {
        #if canImport(MetricKit)
        guard let subscriber else { return }
        MXMetricManager.shared.remove(subscriber)
        self.subscriber = nil
        #endif
    }
}

#if canImport(MetricKit)
/// MetricKit calls it on a queue of its own, with the payloads of the past day.
private final class Subscriber: NSObject, MXMetricManagerSubscriber, Sendable {
    private let forward: @Sendable (Data, DiagnosticKind) -> Void

    init(forward: @escaping @Sendable (Data, DiagnosticKind) -> Void) {
        self.forward = forward
    }

    func didReceive(_ payloads: [MXMetricPayload]) {
        for payload in payloads {
            forward(payload.jsonRepresentation(), .metricKitMetric)
        }
    }

    func didReceive(_ payloads: [MXDiagnosticPayload]) {
        for payload in payloads {
            forward(payload.jsonRepresentation(), .metricKitDiagnostic)
        }
    }
}
#endif
