import DesignSystem
import Entitlements
import SettingsFeature
import SwiftUI

/// The subscription section of Settings (ADR 0002): the free window's time left, the annual
/// subscription's renewal date or why access is locked; Subscribe, Manage Subscription and Restore
/// Purchases, each only where it applies; and the outcome of the last store action.
struct SettingsPlanSection: View {
    let model: SettingsModel
    let plan: PlanStatus

    var body: some View {
        Section {
            status
                .accessibilityIdentifier("settings.plan.status")
            if model.canSubscribe {
                Button {
                    model.subscribe()
                } label: {
                    Text(L10n.Settings.Plan.subscribe)
                }
                .accessibilityIdentifier("settings.plan.subscribe")
            }
            if model.canManageSubscription {
                Button {
                    Task { await model.manageSubscription() }
                } label: {
                    Text(L10n.Settings.Plan.manage)
                }
                .accessibilityIdentifier("settings.plan.manage")
            }
            if model.showsRestore {
                restoreButton
            }
        } header: {
            Text(L10n.Settings.Plan.header)
        } footer: {
            if let message = model.planMessage {
                InlineToast(
                    style: message.toastStyle,
                    message: message.text,
                    dismiss: LabeledAction(L10n.Settings.dismiss) { model.dismissPlanMessage() }
                )
                .id(message)
                .padding(.top, Tokens.Spacing.xs)
                .accessibilityIdentifier("settings.plan.message")
            }
        }
        .listRowBackground(Tokens.Color.surface.color)
    }

    @ViewBuilder
    private var status: some View {
        switch plan {
        case .checking:
            HStack(spacing: Tokens.Spacing.md) {
                ProgressView()
                Text(L10n.Settings.Plan.checking)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
            }
            .accessibilityElement(children: .combine)
        case .freeWindow(let timeLeft):
            Text(timeLeft?.bannerText ?? L10n.Settings.Plan.freeAccess)
        case .subscribed(let details):
            subscription(details)
        case .locked(.freeWindowEnded):
            Text(L10n.Settings.Plan.lockedFreeWindowEnded)
        case .locked(.subscriptionEnded):
            Text(L10n.Settings.Plan.lockedSubscriptionEnded)
        }
    }

    private func subscription(_ details: SubscriptionDetails) -> some View {
        VStack(alignment: .leading, spacing: Tokens.Spacing.xxs) {
            Text(L10n.Settings.Plan.annual)
            if let endsAt = details.periodEndsAt {
                let date = endsAt.formatted(date: .long, time: .omitted)
                Text(details.willRenew ? L10n.Settings.Plan.renewsOn(date) : L10n.Settings.Plan.endsOn(date))
                    .font(Tokens.Typography.footnote.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
            }
            if details.hasBillingIssue {
                Label {
                    Text(L10n.Settings.Plan.billingIssue)
                        .fixedSize(horizontal: false, vertical: true)
                } icon: {
                    Image(systemName: "exclamationmark.triangle.fill")
                        .foregroundStyle(Tokens.Color.warning.color)
                        .accessibilityHidden(true)
                }
                .font(Tokens.Typography.footnote.font)
                .padding(.top, Tokens.Spacing.xxs)
            }
        }
        .accessibilityElement(children: .combine)
    }

    private var restoreButton: some View {
        Button {
            Task { await model.restorePurchases() }
        } label: {
            if model.isRestoring {
                HStack(spacing: Tokens.Spacing.md) {
                    ProgressView()
                    Text(L10n.Settings.Plan.restoring)
                }
                .accessibilityElement(children: .combine)
            } else {
                Text(L10n.Settings.Plan.restore)
            }
        }
        .disabled(!model.canRestore)
        .accessibilityIdentifier("settings.plan.restore")
    }
}

extension PlanMessage {
    fileprivate var text: LocalizedStringResource {
        switch self {
        case .restored: L10n.Settings.Plan.restored
        case .nothingToRestore: L10n.Settings.Plan.nothingToRestore
        case .failed(let error): error.message
        }
    }

    fileprivate var toastStyle: ToastStyle {
        switch self {
        case .restored: .success
        case .nothingToRestore: .info
        case .failed: .error
        }
    }

    /// The haptic that goes with the message. Settings plays it when the message changes (not on
    /// appear: a list shows its footer again after scrolling).
    var haptic: HapticPattern {
        switch self {
        case .restored: .success
        case .nothingToRestore: .warning
        case .failed: .error
        }
    }
}
