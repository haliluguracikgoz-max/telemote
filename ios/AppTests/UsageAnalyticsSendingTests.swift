import BackendClient
import Foundation
import StoreKit
import Testing

@testable import Telemote

/// How waiting usage events leave (docs/API.md "Analytics and diagnostics"): batches of up to 100,
/// deleted once answered, kept and retried later after a refusal to take them now.
@MainActor
@Suite("Usage analytics: sending")
struct UsageAnalyticsSendingTests {
    @Test func theQueueLeavesInBatchesOfAHundred() async {
        let sender = FakeTelemetrySender()
        let analytics = UsageAnalyticsTests.makeAnalytics(.shared, sender: sender)
        for _ in 0..<150 {
            analytics.record(.demoStarted)
        }
        await analytics.send()

        // Recording the 20th event already started a send: wait for whichever runs.
        await waitUntil { analytics.queuedEvents.isEmpty }
        let sizes = await sender.batches.map(\.count)
        #expect(sizes.reduce(0, +) == 150)
        #expect(sizes.allSatisfy { $0 <= BackendClient.maximumEventsPerBatch })
    }

    @Test func aFewEventsWaitForTheNextReturnToTheApp() async {
        let sender = FakeTelemetrySender()
        let analytics = UsageAnalyticsTests.makeAnalytics(.shared, sender: sender)
        for _ in 0..<(UsageAnalytics.sendThreshold - 1) {
            analytics.record(.demoStarted)
        }
        await Task.yield()
        #expect(await sender.calls.isEmpty)

        analytics.record(.demoStarted)
        await waitUntil { analytics.queuedEvents.isEmpty }
        #expect(await sender.batches.map(\.count) == [UsageAnalytics.sendThreshold])
    }

    /// Retry-After for a 429, five minutes after a 5xx, a minute without a network or a session.
    @Test(arguments: [
        AnalyticsRetryCase(error: .rateLimited(retryAfterSeconds: 30), wait: 30),
        AnalyticsRetryCase(error: .server(status: 503), wait: 300),
        AnalyticsRetryCase(error: .offline, wait: 60),
        AnalyticsRetryCase(error: .notSignedIn, wait: 60),
        AnalyticsRetryCase(error: .sessionExpired, wait: 60),
    ])
    func aRefusalKeepsTheBatchForItsWait(_ retry: AnalyticsRetryCase) async {
        let sender = FakeTelemetrySender()
        await sender.answer([retry.error])
        let clock = ManualDate()
        let analytics = UsageAnalyticsTests.makeAnalytics(.shared, sender: sender, clock: clock)
        analytics.record(.onboardingCompleted)

        await analytics.send()
        #expect(analytics.queuedEvents.count == 1)
        clock.advance(by: retry.wait - 1)
        await analytics.send()
        #expect(await sender.batches.count == 1)

        clock.advance(by: 2)
        await analytics.send()
        #expect(await sender.batches.count == 2)
        #expect(analytics.queuedEvents.isEmpty)
    }

    @Test func aBatchTheServerCannotTakeIsDropped() async {
        let sender = FakeTelemetrySender()
        await sender.answer([.payloadTooLarge])
        let analytics = UsageAnalyticsTests.makeAnalytics(.shared, sender: sender)
        analytics.record(.demoStarted)
        analytics.record(.updateRequiredShown)

        await analytics.send()
        #expect(analytics.queuedEvents.isEmpty)
        #expect(await sender.batches.count == 1)
    }

    @Test func aRateLimitedPayloadWaitsWithTheEvents() async {
        let sender = FakeTelemetrySender()
        await sender.answer([.rateLimited(retryAfterSeconds: 120)])
        let clock = ManualDate()
        let analytics = UsageAnalyticsTests.makeAnalytics(.shared, sender: sender, clock: clock)
        analytics.record(.demoStarted)

        await analytics.forward(Data(#"{"n":1}"#.utf8), kind: .metricKitMetric)
        #expect(analytics.queuedDiagnosticsCount == 1)
        #expect(await sender.calls == ["diagnostic"])

        clock.advance(by: 121)
        await analytics.send()
        #expect(analytics.queuedDiagnosticsCount == 0)
        #expect(analytics.queuedEvents.isEmpty)
        #expect(await sender.calls == ["diagnostic", "diagnostic", "events"])
    }

    @Test func turningSharingOffDuringASendKeepsLaterEvents() async {
        let sender = FakeTelemetrySender()
        let analytics = UsageAnalyticsTests.makeAnalytics(.shared, sender: sender)
        analytics.record(.demoStarted)
        await sender.whileSending {
            analytics.setSharing(false)
            analytics.setSharing(true)
            analytics.record(.purchaseCompleted)
        }

        await analytics.send()
        // The answer to the batch sent before the off removes nothing recorded after it.
        #expect(analytics.queuedEvents.map(\.name) == ["purchase_completed"])
    }

    @Test func theBuildsEnvironmentGoesWithTheNextSend() async {
        let sender = FakeTelemetrySender()
        let analytics = UsageAnalyticsTests.makeAnalytics(.shared, sender: sender)
        analytics.setEnvironment(.beta)
        analytics.record(.demoStarted)
        await analytics.send()
        #expect(await sender.clients.map(\.environment) == [.beta])
    }

    /// TestFlight builds run in the App Store sandbox.
    @Test func theStoresEnvironmentsMapToTheWireOnes() {
        #expect(BuildEnvironment.environment(of: .production) == .production)
        #expect(BuildEnvironment.environment(of: .sandbox) == .beta)
        #expect(BuildEnvironment.environment(of: .xcode) == .development)
    }

    @Test func theErrorsMapToTheDocumentedOutcomes() {
        #expect(UsageAnalytics.outcome(for: .payloadTooLarge) == .done)
        #expect(UsageAnalytics.outcome(for: .invalidResponse) == .done)
        #expect(UsageAnalytics.outcome(for: .rateLimited(retryAfterSeconds: 0)) == .wait(seconds: 1))
        #expect(UsageAnalytics.outcome(for: .server(status: 500)) == .wait(seconds: 300))
        #expect(UsageAnalytics.outcome(for: .cancelled) == .wait(seconds: UsageAnalytics.retryWait))
    }
}

/// A refusal of a batch and how long the batch then waits.
struct AnalyticsRetryCase: Sendable, CustomTestStringConvertible {
    let error: BackendError
    let wait: TimeInterval

    var testDescription: String { "\(error)" }
}
