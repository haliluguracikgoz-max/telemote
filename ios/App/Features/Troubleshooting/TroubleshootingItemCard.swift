import DesignSystem
import PairingFeature
import SwiftUI

/// What troubleshooting items can do besides testing again. A nil action hides its button.
struct TroubleshootingActions {
    /// Opens this app's page in the Settings app (local network permission).
    let openSettings: @MainActor () -> Void
    /// Pairs the TV again; its stored keys stay until the new pairing succeeds.
    let pairAgain: (@MainActor () -> Void)?
    /// Opens manual IP address entry.
    let enterIPAddress: (@MainActor () -> Void)?
}

/// One troubleshooting item: a header that expands to the instructions, the item's own action,
/// "Test again" and the last result. Opening an item makes it the one tested again when the app
/// returns to the foreground.
struct TroubleshootingItemCard: View {
    private let item: TroubleshootingItem
    private let model: TroubleshootingModel
    private let actions: TroubleshootingActions

    @State private var isExpanded: Bool

    init(
        item: TroubleshootingItem,
        model: TroubleshootingModel,
        actions: TroubleshootingActions,
        isInitiallyExpanded: Bool
    ) {
        self.item = item
        self.model = model
        self.actions = actions
        _isExpanded = State(initialValue: isInitiallyExpanded)
    }

    var body: some View {
        Card {
            DisclosureGroup(isExpanded: $isExpanded) {
                details
                    .padding(.top, Tokens.Spacing.md)
            } label: {
                header
            }
            .tint(Tokens.Color.accent.color)
        }
        .onChange(of: isExpanded) { _, isExpanded in
            if isExpanded {
                model.focus(item.topic)
            }
        }
        .onChange(of: item.status) { _, status in
            statusDidChange(to: status)
        }
    }

    // MARK: - Header

    private var header: some View {
        HStack(alignment: .firstTextBaseline, spacing: Tokens.Spacing.md) {
            Image(systemName: item.topic.symbolName)
                .font(Tokens.Typography.headline.font)
                .foregroundStyle(Tokens.Color.accent.color)
                .frame(minWidth: Tokens.Size.iconLarge)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: Tokens.Spacing.xs) {
                if item.isSuggested {
                    suggestedBadge
                }
                Text(item.topic.title)
                    .font(Tokens.Typography.headline.font)
                    .foregroundStyle(Tokens.Color.textPrimary.color)
                    .fixedSize(horizontal: false, vertical: true)
                status
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .multilineTextAlignment(.leading)
        .accessibilityIdentifier("troubleshooting.item.\(item.topic.identifier)")
    }

    private var suggestedBadge: some View {
        Text(L10n.Troubleshooting.suggested)
            .font(Tokens.Typography.caption.font)
            .foregroundStyle(Tokens.Color.accent.color)
            .padding(.horizontal, Tokens.Spacing.sm)
            .padding(.vertical, Tokens.Spacing.xxs)
            .background(Tokens.Color.accent.color.opacity(0.14), in: Capsule())
    }

    @ViewBuilder
    private var status: some View {
        switch item.status {
        case .notTested:
            EmptyView()
        case .testing:
            HStack(spacing: Tokens.Spacing.xs) {
                ProgressView()
                    .controlSize(.small)
                Text(L10n.Troubleshooting.Status.testing)
            }
            .font(Tokens.Typography.footnote.font)
            .foregroundStyle(Tokens.Color.textSecondary.color)
            .accessibilityElement(children: .combine)
        case .passed:
            statusLabel(L10n.Troubleshooting.Status.passed, symbol: "checkmark.circle.fill", tint: .success)
        case .failed:
            statusLabel(L10n.Troubleshooting.Status.failed, symbol: "xmark.circle.fill", tint: .danger)
        }
    }

    private func statusLabel(_ title: LocalizedStringResource, symbol: String, tint: StatusTint) -> some View {
        Label {
            Text(title)
        } icon: {
            Image(systemName: symbol)
                .accessibilityHidden(true)
        }
        .font(Tokens.Typography.footnote.font.weight(.semibold))
        .foregroundStyle(tint.color)
        .accessibilityElement(children: .combine)
    }

    // MARK: - Details

    private var details: some View {
        VStack(alignment: .leading, spacing: Tokens.Spacing.md) {
            Text(item.topic.summary)
                .font(Tokens.Typography.callout.font)
                .foregroundStyle(Tokens.Color.textSecondary.color)
                .fixedSize(horizontal: false, vertical: true)
            ForEach(Array(item.topic.sections.enumerated()), id: \.offset) { _, section in
                TroubleshootingSectionView(section: section)
            }
            buttons
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder
    private var buttons: some View {
        let topic = item.topic
        if let action = ownAction {
            Button {
                HapticEngine.shared.play(.firmPress)
                model.focus(topic)
                action.handler()
            } label: {
                Text(action.title)
            }
            .buttonStyle(.primary)
            .accessibilityIdentifier("troubleshooting.action.\(topic.identifier)")
        }
        if topic.isTestable {
            Button {
                HapticEngine.shared.play(.keyPress)
                model.testAgain(topic)
            } label: {
                Text(L10n.Troubleshooting.Action.testAgain)
            }
            .buttonStyle(.secondary(isLoading: item.status == .testing))
            .disabled(model.isTesting)
            .accessibilityIdentifier("troubleshooting.testAgain.\(topic.identifier)")
        }
    }

    /// The item's own action: Open Settings, Pair again or Enter IP address.
    private var ownAction: LabeledAction? {
        switch item.topic {
        case .localNetworkPermission:
            LabeledAction(L10n.Troubleshooting.Action.openSettings, handler: actions.openSettings)
        case .pairAgain:
            actions.pairAgain.map { LabeledAction(L10n.Troubleshooting.Action.pairAgain, handler: $0) }
        case .findIPAddress:
            actions.enterIPAddress.map { LabeledAction(L10n.Troubleshooting.Action.enterIp, handler: $0) }
        case .sameNetwork, .tvPower, .restartTV, .tvSettings, .clientIsolation, .vpn:
            nil
        }
    }

    private func statusDidChange(to status: TroubleshootingTestStatus) {
        switch status {
        case .passed:
            // The "responds now" toast announces itself.
            HapticEngine.shared.play(.success)
        case .failed:
            HapticEngine.shared.play(.warning)
            PairingVoiceOver.announce(L10n.Troubleshooting.Status.failed)
        case .notTested, .testing:
            break
        }
    }
}

/// The color of a check's result.
private enum StatusTint {
    case success
    case danger

    var color: Color {
        switch self {
        case .success: Tokens.Color.success.color
        case .danger: Tokens.Color.danger.color
        }
    }
}

/// One brand's instructions, or the only ones.
struct TroubleshootingSectionView: View {
    let section: TroubleshootingSection

    var body: some View {
        VStack(alignment: .leading, spacing: Tokens.Spacing.sm) {
            if let heading = section.heading {
                Text(heading)
                    .font(Tokens.Typography.subheadline.font.weight(.semibold))
                    .foregroundStyle(Tokens.Color.textPrimary.color)
                    .accessibilityAddTraits(.isHeader)
            }
            ForEach(Array(section.instructions.enumerated()), id: \.offset) { _, instruction in
                switch instruction {
                case .text(let text):
                    Text(text)
                        .font(Tokens.Typography.callout.font)
                        .foregroundStyle(Tokens.Color.textPrimary.color)
                        .fixedSize(horizontal: false, vertical: true)
                case .steps(let steps):
                    TroubleshootingStepList(steps: steps)
                case .rokuGuide:
                    RokuSettingsGuide()
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}
