import DesignSystem
import SwiftUI

/// Roku's "Control by mobile apps" setting, step by step. Shown when the setting blocks the remote
/// (Limited or Disabled: the pairing failure) and in the troubleshooting center. The app tests the
/// TV again when the user comes back, as the last step says. The notes cover older software (the
/// External Control menu), a TV that still refuses when already Enabled (restart it), and
/// Permissive, which is only a last resort (docs/protocols/roku.md section 4.2).
struct RokuSettingsGuide: View {
    var body: some View {
        VStack(alignment: .leading, spacing: Tokens.Spacing.md) {
            TroubleshootingStepList(steps: steps)
            note(L10n.Troubleshooting.Roku.older)
            note(L10n.Troubleshooting.Roku.restart)
            Label {
                Text(L10n.Troubleshooting.Roku.permissive)
                    .fixedSize(horizontal: false, vertical: true)
            } icon: {
                Image(systemName: "exclamationmark.shield.fill")
                    .accessibilityHidden(true)
            }
            .font(Tokens.Typography.footnote.font)
            .foregroundStyle(Tokens.Color.warning.color)
            .accessibilityElement(children: .combine)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("troubleshooting.rokuGuide")
    }

    private var steps: [LocalizedStringResource] {
        [
            L10n.Troubleshooting.Roku.stepHome,
            L10n.Troubleshooting.Roku.stepPath,
            L10n.Troubleshooting.Roku.stepEnable,
            L10n.Troubleshooting.Roku.stepReturn,
        ]
    }

    /// A smaller line under the steps, for the cases most TVs do not need.
    private func note(_ text: LocalizedStringResource) -> some View {
        Text(text)
            .font(Tokens.Typography.footnote.font)
            .foregroundStyle(Tokens.Color.textSecondary.color)
            .fixedSize(horizontal: false, vertical: true)
    }
}

/// Numbered steps. VoiceOver reads each number with its step.
struct TroubleshootingStepList: View {
    private let steps: [LocalizedStringResource]

    @ScaledMetric(relativeTo: .caption) private var badgeSize: CGFloat = 22

    init(steps: [LocalizedStringResource]) {
        self.steps = steps
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Tokens.Spacing.sm) {
            ForEach(Array(steps.enumerated()), id: \.offset) { index, step in
                HStack(alignment: .firstTextBaseline, spacing: Tokens.Spacing.sm) {
                    Text(index + 1, format: .number)
                        .font(Tokens.Typography.caption.font.weight(.bold))
                        .foregroundStyle(Tokens.Color.accent.color)
                        .frame(minWidth: badgeSize, minHeight: badgeSize)
                        .background(Tokens.Color.accent.color.opacity(0.14), in: Circle())
                    Text(step)
                        .font(Tokens.Typography.callout.font)
                        .foregroundStyle(Tokens.Color.textPrimary.color)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .accessibilityElement(children: .combine)
            }
        }
    }
}
