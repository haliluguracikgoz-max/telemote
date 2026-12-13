import Entitlements
import Foundation

extension PurchaseError {
    /// The message the paywall shows for this error.
    var message: LocalizedStringResource {
        switch self {
        case .unavailable: L10n.Paywall.Failure.unavailable
        case .notAllowed: L10n.Paywall.Failure.notAllowed
        case .offerUnavailable: L10n.Paywall.Failure.offerUnavailable
        case .network: L10n.Paywall.Failure.network
        case .storeProblem: L10n.Paywall.Failure.storeProblem
        case .paymentFailed: L10n.Paywall.Failure.paymentFailed
        case .ownedByAnotherAccount: L10n.Paywall.Failure.ownedByAnotherAccount
        case .activationFailed: L10n.Paywall.Failure.activationFailed
        case .busy: L10n.Paywall.Failure.busy
        case .unknown: L10n.Paywall.Failure.unknown
        }
    }
}

extension PaywallModel.Failure {
    /// The message the paywall shows for this failure.
    var message: LocalizedStringResource {
        switch self {
        case .offerUnavailable(let error), .purchase(let error), .restore(let error): error.message
        case .nothingToRestore: L10n.Paywall.Restore.nothingFound
        }
    }

    /// The failure is about the offer, so the paywall offers to load it again.
    var canRetryLoading: Bool {
        if case .offerUnavailable = self {
            return true
        }
        return false
    }
}

extension FreeTimeLeft {
    /// The banner text: "5 hours of free access left", "12 minutes of free access left".
    var bannerText: LocalizedStringResource {
        switch self {
        case .hours(let hours): L10n.Paywall.Banner.hoursLeft(hours)
        case .minutes(let minutes): L10n.Paywall.Banner.minutesLeft(minutes)
        }
    }
}
