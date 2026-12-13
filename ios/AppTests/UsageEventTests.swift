import BackendClient
import Foundation
import PairingFeature
import RemoteCore
import RemoteFeature
import Testing

@testable import Telemote

/// The events of ADR 0004 v1 on the wire: their names, and properties drawn only from closed enums
/// and durations, in the form `POST /v1/events` accepts.
@Suite("Usage events")
struct UsageEventTests {
    private static let pairingReasons: [PairingFailure.Reason] = [
        .unreachable,
        .connectionRefused,
        .timedOut,
        .pairingRequired,
        .rejected,
        .promptExpired,
        .wrongCode,
        .unauthorized,
        .unsupported,
        .limitedMode,
        .certificateChanged,
        .untrustedHost,
        .unexpectedReply,
        .disabledRemotely,
        .unknown,
    ]
    private static let remoteIssues: [RemoteIssue] = [
        .unreachable,
        .unansweredPrompt,
        .pairingLost,
        .unsupported,
        .limitedMode,
        .certificateChanged,
        .untrustedHost,
        .unexpectedReply,
        .pausedRemotely,
    ]

    @Test func theNamesAreTheApprovedOnes() {
        let events: [UsageEvent] = [
            .onboardingCompleted,
            .pairingSucceeded(.lgWebOS, duration: .seconds(4)),
            .pairingFailed(.rokuECP, reason: .timedOut),
            .reconnected(.samsungTizen, duration: .milliseconds(900)),
            .commandFailed(.androidTVRemote, reason: .unreachable),
            .paywallShown(.banner),
            .purchaseCompleted,
            .demoStarted,
            .updateRequiredShown,
        ]
        let approved = [
            "onboarding_completed",
            "pairing_succeeded",
            "pairing_failed",
            "reconnected",
            "command_failed",
            "paywall_shown",
            "purchase_completed",
            "demo_started",
            "update_required_shown",
        ]
        #expect(events.map(\.name) == approved)
        #expect(UsageEvent.onboardingCompleted.properties.isEmpty)
        #expect(UsageEvent.purchaseCompleted.properties.isEmpty)
    }

    @Test func pairingAndReconnectionsCarryTheBrandAndWholeMilliseconds() {
        let paired = UsageEvent.pairingSucceeded(.lgWebOS, duration: .milliseconds(4_250) + .microseconds(900))
        #expect(paired.properties == ["brand": .string("lg"), "duration_ms": .int(4_250)])
        let reconnected = UsageEvent.reconnected(.androidTVRemote, duration: .milliseconds(1_200))
        #expect(reconnected.properties == ["brand": .string("androidtv"), "duration_ms": .int(1_200)])
    }

    @Test func failuresCarryTheBrandAndAReasonName() {
        let pairing = UsageEvent.pairingFailed(.samsungTizen, reason: .connectionRefused)
        #expect(pairing.properties == ["brand": .string("samsung"), "reason": .string("connection_refused")])
        let command = UsageEvent.commandFailed(.rokuECP, reason: .pausedRemotely)
        #expect(command.properties == ["brand": .string("roku"), "reason": .string("paused_remotely")])
        #expect(UsageEvent.paywallShown(.freeWindowEnded).properties == ["reason": .string("free_window_ended")])
    }

    @Test func durationsAreClampedToADay() {
        #expect(UsageEvent.milliseconds(.zero) == 0)
        #expect(UsageEvent.milliseconds(.milliseconds(-5)) == 0)
        #expect(UsageEvent.milliseconds(.nanoseconds(999_999)) == 0)
        #expect(UsageEvent.milliseconds(.seconds(2) + .milliseconds(5)) == 2_005)
        #expect(UsageEvent.milliseconds(.seconds(86_400)) == 86_400_000)
        #expect(UsageEvent.milliseconds(.seconds(1_000_000)) == 86_400_000)
    }

    @Test func everyReasonIsAShortDistinctToken() {
        let pairing = Self.pairingReasons.map(UsageEvent.name(of:))
        let remote = Self.remoteIssues.map(UsageEvent.name(of:))
        let shown = PaywallShowReason.allCases.map(\.rawValue)
        for names in [pairing, remote, shown] {
            #expect(Set(names).count == names.count)
            for name in names {
                #expect(Self.isWireToken(name), "\(name)")
            }
        }
    }

    @Test func everyPropertyValueIsOneTheServerAccepts() {
        var events: [UsageEvent] = TVProtocol.allCases.flatMap { tv -> [UsageEvent] in
            [.pairingSucceeded(tv, duration: .seconds(3)), .reconnected(tv, duration: .seconds(1))]
        }
        events += Self.pairingReasons.map { UsageEvent.pairingFailed(.philipsJointSpace, reason: $0) }
        events += Self.remoteIssues.map { UsageEvent.commandFailed(.vizioSmartCast, reason: $0) }
        events += PaywallShowReason.allCases.map { UsageEvent.paywallShown($0) }
        for event in events {
            #expect(event.properties.count <= 20)
            for (key, value) in event.properties {
                #expect(Self.isWireToken(key), "\(key)")
                if case .string(let text) = value {
                    #expect(Self.isWireToken(text), "\(event.name).\(key) = \(text)")
                }
            }
        }
    }

    @Test func theWireEventTakesTheGivenTime() {
        let date = Date(timeIntervalSince1970: 1_797_242_400)
        let event = UsageEvent.demoStarted.event(at: date)
        #expect(event == AnalyticsEvent(name: "demo_started", at: date))
    }

    /// 1 to 64 letters, digits, `.`, `_` or `-` (docs/API.md).
    private static func isWireToken(_ text: String) -> Bool {
        let allowed = Set("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789._-")
        return (1...64).contains(text.count) && text.allSatisfy(allowed.contains)
    }
}
