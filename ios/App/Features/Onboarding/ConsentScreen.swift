import DesignSystem
import SwiftUI

/// One point in a consent screen's card.
struct ConsentPoint: Identifiable {
    let systemName: String
    let text: LocalizedStringResource

    var id: String { systemName }
}

/// One consent question of the first run (#23, #25): what it is for, a few plain points, and two
/// answers of equal weight. Neither answer is preselected or emphasized: same style, same size,
/// same haptic. The accessibility identifiers are `<identifier>.title`, `<identifier>.allow` and
/// `<identifier>.decline`.
struct ConsentScreen: View {
    let systemName: String
    let title: LocalizedStringResource
    let message: LocalizedStringResource
    let points: [ConsentPoint]
    let allowLabel: LocalizedStringResource
    let declineLabel: LocalizedStringResource
    /// The prefix of the accessibility identifiers, for example "onboarding.analytics".
    let identifier: String
    /// Called with true for the allowing answer and false for the declining one.
    let onAnswer: @MainActor (_ isAllowed: Bool) -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Tokens.Spacing.xl) {
                OnboardingSymbol(systemName: systemName)
                VStack(alignment: .leading, spacing: Tokens.Spacing.sm) {
                    Text(title)
                        .font(Tokens.Typography.title.font)
                        .foregroundStyle(Tokens.Color.textPrimary.color)
                        .accessibilityAddTraits(.isHeader)
                        .accessibilityIdentifier(identifier + ".title")
                    Text(message)
                        .font(Tokens.Typography.body.font)
                        .foregroundStyle(Tokens.Color.textSecondary.color)
                }
                .fixedSize(horizontal: false, vertical: true)
                Card {
                    VStack(alignment: .leading, spacing: Tokens.Spacing.lg) {
                        ForEach(points) { point in
                            OnboardingPoint(systemName: point.systemName, text: point.text)
                        }
                    }
                }
            }
            .padding(.horizontal, Tokens.Spacing.xl)
            .padding(.vertical, Tokens.Spacing.xxl)
            .frame(maxWidth: OnboardingLayout.contentWidth)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        .safeAreaInset(edge: .bottom) {
            OnboardingBottomBar {
                EqualChoicesLayout(spacing: Tokens.Spacing.md) {
                    answerButton(isAllowed: false)
                    answerButton(isAllowed: true)
                }
            }
        }
        .screenBackground()
    }

    private func answerButton(isAllowed: Bool) -> some View {
        Button {
            HapticEngine.shared.play(.selection)
            onAnswer(isAllowed)
        } label: {
            Text(isAllowed ? allowLabel : declineLabel)
        }
        .buttonStyle(.secondary)
        .accessibilityIdentifier(identifier + (isAllowed ? ".allow" : ".decline"))
    }
}
