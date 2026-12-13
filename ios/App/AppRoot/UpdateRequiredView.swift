import DesignSystem
import SwiftUI

/// Covers the whole app while the server's minimum version (`minimumAppVersion` in `GET /v1/config`)
/// is newer than this build. The app has let the TV go. Update opens the app's App Store page;
/// without an App Store id there is no button (one that cannot work), and the text alone says where
/// to update.
struct UpdateRequiredView: View {
    /// The app's App Store page (`AppConfiguration.appStorePageURL`).
    let appStorePage: URL?

    @Environment(\.openURL) private var openURL
    @ScaledMetric(relativeTo: .largeTitle) private var symbolSize: CGFloat = 88

    /// The widest the text runs on iPad, as on the first-run screens.
    private let readableWidth: CGFloat = 560

    var body: some View {
        ScrollView {
            VStack(spacing: Tokens.Spacing.xl) {
                symbol
                VStack(spacing: Tokens.Spacing.sm) {
                    Text(L10n.App.Update.title)
                        .font(Tokens.Typography.title.font)
                        .foregroundStyle(Tokens.Color.textPrimary.color)
                        .accessibilityAddTraits(.isHeader)
                        .accessibilityIdentifier("update.title")
                    Text(L10n.App.Update.body)
                        .font(Tokens.Typography.body.font)
                        .foregroundStyle(Tokens.Color.textSecondary.color)
                        .accessibilityIdentifier("update.body")
                }
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
            }
            .padding(.horizontal, Tokens.Spacing.xl)
            .padding(.top, Tokens.Spacing.xxxl)
            .padding(.bottom, Tokens.Spacing.xxl)
            .frame(maxWidth: readableWidth)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        .safeAreaInset(edge: .bottom) {
            if let appStorePage {
                Button {
                    HapticEngine.shared.play(.selection)
                    openURL(appStorePage)
                } label: {
                    Text(L10n.App.Update.action)
                }
                .buttonStyle(.primary)
                .accessibilityIdentifier("update.open")
                .padding(.horizontal, Tokens.Spacing.xl)
                .padding(.vertical, Tokens.Spacing.lg)
                .frame(maxWidth: readableWidth)
                .frame(maxWidth: .infinity)
            }
        }
        .screenBackground()
    }

    private var symbol: some View {
        Image(systemName: "arrow.down.app.fill")
            .font(.system(size: symbolSize * 0.42, weight: .semibold))
            .foregroundStyle(Tokens.Color.accent.color)
            .frame(width: symbolSize, height: symbolSize)
            .background(
                Tokens.Color.accent.color.opacity(0.14),
                in: RoundedRectangle(cornerRadius: Tokens.Radius.xl, style: .continuous)
            )
            .accessibilityHidden(true)
    }
}
