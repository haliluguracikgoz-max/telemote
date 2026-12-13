import BackendClient
import Foundation
import PairingFeature
import RemoteCore
import RemoteFeature

/// The usage events of ADR 0004 (v1), recorded only while the user shares usage and diagnostics.
/// Every property value comes from a closed enum in code (an adapter id, an error case) or is a
/// duration: never a TV's name or address, an error message or anything the user typed. A new
/// event or property needs the CEO's OK (#25).
enum UsageEvent: Hashable, Sendable {
    case onboardingCompleted
    case pairingSucceeded(TVProtocol, duration: Duration)
    case pairingFailed(TVProtocol, reason: PairingFailure.Reason)
    case reconnected(TVProtocol, duration: Duration)
    case commandFailed(TVProtocol, reason: RemoteIssue)
    case paywallShown(PaywallShowReason)
    case purchaseCompleted
    case demoStarted
    case updateRequiredShown

    /// The event's name on the wire.
    var name: String {
        switch self {
        case .onboardingCompleted: "onboarding_completed"
        case .pairingSucceeded: "pairing_succeeded"
        case .pairingFailed: "pairing_failed"
        case .reconnected: "reconnected"
        case .commandFailed: "command_failed"
        case .paywallShown: "paywall_shown"
        case .purchaseCompleted: "purchase_completed"
        case .demoStarted: "demo_started"
        case .updateRequiredShown: "update_required_shown"
        }
    }

    /// `brand` is the adapter id (`samsung`, `lg`, `roku`, ..., `demo`), `duration_ms` whole
    /// milliseconds and `reason` one of the snake_case names below.
    var properties: [String: AnalyticsEvent.Value] {
        switch self {
        case .onboardingCompleted, .purchaseCompleted, .demoStarted, .updateRequiredShown:
            [:]
        case .pairingSucceeded(let tv, let duration), .reconnected(let tv, let duration):
            ["brand": .string(tv.rawValue), "duration_ms": .int(Self.milliseconds(duration))]
        case .pairingFailed(let tv, let reason):
            ["brand": .string(tv.rawValue), "reason": .string(Self.name(of: reason))]
        case .commandFailed(let tv, let reason):
            ["brand": .string(tv.rawValue), "reason": .string(Self.name(of: reason))]
        case .paywallShown(let reason):
            ["reason": .string(reason.rawValue)]
        }
    }

    /// The event as `POST /v1/events` takes it, happening at `date` (server time).
    func event(at date: Date) -> AnalyticsEvent {
        AnalyticsEvent(name: name, at: date, properties: properties)
    }

    /// Whole milliseconds, from 0 to a day (far beyond any pairing or reconnection).
    static func milliseconds(_ duration: Duration) -> Int {
        guard duration > .zero else { return 0 }
        let (seconds, attoseconds) = duration.components
        guard seconds < 86_400 else { return 86_400_000 }
        return Int(seconds) * 1_000 + Int(attoseconds / 1_000_000_000_000_000)
    }

    static func name(of reason: PairingFailure.Reason) -> String {
        switch reason {
        case .unreachable: "unreachable"
        case .connectionRefused: "connection_refused"
        case .timedOut: "timed_out"
        case .pairingRequired: "pairing_required"
        case .rejected: "rejected"
        case .promptExpired: "prompt_expired"
        case .wrongCode: "wrong_code"
        case .unauthorized: "unauthorized"
        case .unsupported: "unsupported"
        case .limitedMode: "limited_mode"
        case .certificateChanged: "certificate_changed"
        case .untrustedHost: "untrusted_host"
        case .unexpectedReply: "unexpected_reply"
        case .disabledRemotely: "disabled_remotely"
        case .unknown: "unknown"
        }
    }

    static func name(of issue: RemoteIssue) -> String {
        switch issue {
        case .unreachable: "unreachable"
        case .unansweredPrompt: "unanswered_prompt"
        case .pairingLost: "pairing_lost"
        case .unsupported: "unsupported"
        case .limitedMode: "limited_mode"
        case .certificateChanged: "certificate_changed"
        case .untrustedHost: "untrusted_host"
        case .unexpectedReply: "unexpected_reply"
        case .pausedRemotely: "paused_remotely"
        }
    }
}

/// Why a paywall appeared: the `reason` of `paywall_shown`.
enum PaywallShowReason: String, Hashable, Sendable, CaseIterable {
    /// The hard paywall, after the free window.
    case freeWindowEnded = "free_window_ended"
    /// The hard paywall, after the subscription ended.
    case subscriptionEnded = "subscription_ended"
    /// The closable paywall, from the free-window banner.
    case banner
    /// The closable paywall, from Settings.
    case settings
}
