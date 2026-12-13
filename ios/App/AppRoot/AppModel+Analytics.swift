import Entitlements
import Foundation
import OnboardingFeature
import RemoteCore
import RemoteFeature

/// The usage events the app itself sees (ADR 0004, #25). `UsageAnalytics` drops every one of them
/// unless the user shares usage and diagnostics.
extension AppModel {
    var analytics: UsageAnalytics { environment.analytics }

    /// Onboarding's "Share usage and diagnostics" step: shown after sign-in in every storefront
    /// until the user answers. Its answer is the one the Settings switch shows.
    var analyticsConsentPrompt: AnalyticsConsentPrompt {
        let analytics = self.analytics
        return AnalyticsConsentPrompt(
            isNeeded: { analytics.consent.answer == nil },
            record: { analytics.setSharing($0) }
        )
    }

    /// Opens the closable paywall: from the free-window banner or from Settings.
    func openPaywall(from reason: PaywallShowReason) {
        isPaywallPresented = true
        analytics.record(.paywallShown(reason))
    }

    /// The purchase provider for both paywalls: purchases there record `purchase_completed`.
    var paywallPurchases: any PurchaseProviding {
        let analytics = self.analytics
        return PurchaseRecorder(base: environment.purchases, record: { analytics.record($0) })
    }

    /// The hard paywall appeared.
    func lockedPaywallAppeared() {
        switch lockReason {
        case .freeWindowEnded:
            analytics.record(.paywallShown(.freeWindowEnded))
        case .subscriptionEnded:
            analytics.record(.paywallShown(.subscriptionEnded))
        }
    }

    /// The update screen appeared.
    func updateScreenAppeared() {
        analytics.record(.updateRequiredShown)
    }

    /// A command on `remote` failed (its failure count went up).
    func commandFailed(on remote: RemoteScreenModel) {
        guard remote.device.tvProtocol != .demo, let issue = remote.toast?.issue else { return }
        analytics.record(.commandFailed(remote.device.tvProtocol, reason: issue))
    }

    /// Records each reconnection to a real TV until the task is cancelled.
    func followReconnections() async {
        for await state in environment.sessions.stateUpdates() {
            let reconnection = reconnectionTracker.update(state, at: ContinuousClock.now)
            if let reconnection, reconnection.tvProtocol != .demo {
                analytics.record(.reconnected(reconnection.tvProtocol, duration: reconnection.duration))
            }
        }
    }
}
