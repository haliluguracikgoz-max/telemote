import BackendClient
import Foundation
import Testing

@testable import Telemote

/// Consent first (ADR 0004): nothing is recorded or forwarded before a yes, and taking the yes back
/// deletes what waits and stops MetricKit before it returns.
@MainActor
@Suite("Usage analytics: consent")
struct UsageAnalyticsTests {
    static let serverTime = Date(timeIntervalSince1970: 1_797_242_400)

    @Test(arguments: [nil, UsageSharingConsent.Answer.declined])
    func nothingIsRecordedWithoutAYes(_ answer: UsageSharingConsent.Answer?) async {
        let sender = FakeTelemetrySender()
        let source = FakeDiagnosticsSource()
        let analytics = Self.makeAnalytics(answer, sender: sender, source: source)
        analytics.record(.demoStarted)
        await analytics.forward(Data(#"{"n":1}"#.utf8), kind: .metricKitMetric)
        await analytics.send()

        #expect(analytics.queuedEvents.isEmpty)
        #expect(analytics.queuedDiagnosticsCount == 0)
        #expect(!source.isStarted)
        #expect(await sender.calls.isEmpty)
    }

    @Test func aYesQueuesEventsAtTheServerClocksTime() {
        let analytics = Self.makeAnalytics(.shared)
        analytics.record(.paywallShown(.banner))
        let reason: [String: AnalyticsEvent.Value] = ["reason": .string("banner")]
        let expected = AnalyticsEvent(name: "paywall_shown", at: Self.serverTime, properties: reason)
        #expect(analytics.queuedEvents == [expected])
    }

    @Test func theSettingTurnsSharingOnAndStartsMetricKit() {
        let source = FakeDiagnosticsSource()
        let analytics = Self.makeAnalytics(nil, source: source)
        #expect(!analytics.setting.isOn())

        analytics.setting.record(true)
        #expect(analytics.setting.isOn())
        #expect(analytics.consent.answer == .shared)
        #expect(source.isStarted)
    }

    @Test func aYesFromAnEarlierLaunchStartsMetricKitAtOnce() {
        let source = FakeDiagnosticsSource()
        _ = Self.makeAnalytics(.shared, source: source)
        #expect(source.isStarted)
    }

    @Test func turningSharingOffDeletesWhatWaitsAndStopsMetricKit() async {
        let sender = FakeTelemetrySender()
        // Nothing gets through, so the event and the payload wait.
        await sender.answer([.offline, .offline])
        let source = FakeDiagnosticsSource()
        let analytics = Self.makeAnalytics(.shared, sender: sender, source: source)
        analytics.record(.demoStarted)
        await analytics.forward(Data(#"{"n":1}"#.utf8), kind: .metricKitMetric)
        #expect(analytics.queuedEvents.count == 1)
        #expect(analytics.queuedDiagnosticsCount == 1)

        analytics.setting.record(false)
        #expect(analytics.consent.answer == .declined)
        #expect(analytics.queuedEvents.isEmpty)
        #expect(analytics.queuedDiagnosticsCount == 0)
        #expect(!source.isStarted)

        analytics.record(.purchaseCompleted)
        #expect(analytics.queuedEvents.isEmpty)
    }

    @Test func metricKitPayloadsAreRedactedAndGoFirst() async throws {
        let sender = FakeTelemetrySender()
        let source = FakeDiagnosticsSource()
        let analytics = Self.makeAnalytics(.shared, sender: sender, source: source)
        analytics.record(.demoStarted)
        let payload = #"{"exceptionReason":{"composedMessage":"tester@example.com","formatString":"%@"}}"#
        source.deliver(Data(payload.utf8), kind: .metricKitDiagnostic)

        await waitUntil { analytics.queuedEvents.isEmpty && analytics.queuedDiagnosticsCount == 0 }
        #expect(await sender.calls == ["diagnostic", "events"])
        let sent = try #require(await sender.diagnostics.first)
        #expect(sent.kind == .metricKitDiagnostic)
        let text = try #require(String(bytes: sent.payload, encoding: .utf8))
        #expect(!text.contains("tester@example.com"))
        #expect(text.contains("formatString"))
    }

    @Test func aPayloadThatIsNotAnObjectIsDropped() async {
        let sender = FakeTelemetrySender()
        let analytics = Self.makeAnalytics(.shared, sender: sender)
        await analytics.forward(Data("[1]".utf8), kind: .metricKitMetric)
        #expect(analytics.queuedDiagnosticsCount == 0)
        #expect(await sender.calls.isEmpty)
    }

    @Test func waitingEventsSurviveARelaunchOnlyWithTheYes() {
        let directory = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        defer { try? FileManager.default.removeItem(at: directory) }
        let first = Self.makeAnalytics(.shared, directory: directory)
        first.record(.demoStarted)
        first.record(.onboardingCompleted)

        let relaunched = Self.makeAnalytics(.shared, directory: directory)
        #expect(relaunched.queuedEvents.map(\.name) == ["demo_started", "onboarding_completed"])

        // A launch without the yes (an off that a crash cut short) deletes the leftovers.
        let declined = Self.makeAnalytics(.declined, directory: directory)
        #expect(declined.queuedEvents.isEmpty)
        #expect(Self.makeAnalytics(.shared, directory: directory).queuedEvents.isEmpty)
    }

    @Test func discardingKeepsTheAnswer() {
        let analytics = Self.makeAnalytics(.shared)
        analytics.record(.demoStarted)
        analytics.discardQueued()
        #expect(analytics.queuedEvents.isEmpty)
        #expect(analytics.consent.isSharing)
    }

    static func makeAnalytics(
        _ answer: UsageSharingConsent.Answer?,
        sender: FakeTelemetrySender = FakeTelemetrySender(),
        clock: ManualDate = ManualDate(),
        source: FakeDiagnosticsSource? = nil,
        directory: URL? = nil
    ) -> UsageAnalytics {
        UsageAnalytics(
            consent: UsageSharingConsent(store: InMemoryUsageSharingChoiceStore(answer)),
            sender: sender,
            client: TelemetryClient(platform: "ios", appVersion: "1.0.0"),
            directory: directory,
            serverNow: { serverTime },
            now: { clock.now },
            diagnosticsSource: source
        )
    }
}
