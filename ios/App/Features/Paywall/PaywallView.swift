import DesignSystem
import Entitlements
import SwiftUI

/// The paywall (ADR 0002, App Store Guideline 3.1.2): what the subscription includes, its name and
/// yearly price from the App Store, Subscribe with the Terms of Use and Privacy Policy links and the
/// renewal terms right under it, Restore Purchases, and support.
///
/// - `.locked`: the hard paywall after the free window or a subscription ended. There is no close
///   button; sign out and account deletion stay reachable. After a purchase or a restore the access
///   service unlocks the app by itself.
/// - `.dismissible`: opened early during the free window (the banner, Settings), with a close button.
///   After a purchase, Continue closes it.
///
/// No dark patterns: no countdown, no pre-selected extras, the close button always visible when
/// closing is allowed.
struct PaywallView: View {
    enum Presentation {
        case locked(LockReason, signOut: @MainActor () -> Void, deleteAccount: @MainActor () -> Void)
        case dismissible(close: @MainActor () -> Void)
    }

    let presentation: Presentation
    let links: PaywallLinks

    @State private var model: PaywallModel
    @Environment(\.openURL) private var openURL
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @ScaledMetric(relativeTo: .largeTitle) private var iconDiameter: CGFloat = 76

    /// The widest the content gets on iPad and in landscape.
    private let readableWidth: CGFloat = 560

    /// - Parameters:
    ///   - purchases: The app's purchase provider.
    ///   - access: Receives the status of every purchase and restore, so access follows at once.
    init(
        purchases: any PurchaseProviding,
        access: AccessService,
        presentation: Presentation,
        links: PaywallLinks
    ) {
        self.presentation = presentation
        self.links = links
        _model = State(
            initialValue: PaywallModel(purchases: purchases, onEntitlementChange: { access.apply($0) })
        )
    }

    var body: some View {
        ScrollView {
            VStack(spacing: Tokens.Spacing.xl) {
                header
                if case .pending = model.phase {
                    pendingCard
                }
                if !model.isSucceeded {
                    valuePoints
                }
                if !pinsPurchaseBar, showsPurchaseSection {
                    purchaseSection
                }
                footer
            }
            .padding(.horizontal, Tokens.Spacing.xl)
            .padding(.top, Tokens.Spacing.xxxl)
            .padding(.bottom, Tokens.Spacing.xl)
            .frame(maxWidth: readableWidth)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if pinsPurchaseBar, showsPurchaseSection {
                purchaseBar
            }
        }
        .overlay(alignment: .topTrailing) {
            closeButton
        }
        .screenBackground()
        .animation(.easeInOut(duration: Tokens.Motion.normal), value: model.phase)
        .task {
            await model.load()
        }
        .onChange(of: model.phase) { _, phase in
            playFeedback(for: phase)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("paywall.screen")
    }

    /// The purchase section stays pinned above the home indicator, except where it would take most of
    /// the screen: at accessibility text sizes and on a phone in landscape (compact height). There it
    /// scrolls with the rest, so the price and the renewal terms are never cut off.
    private var pinsPurchaseBar: Bool {
        !dynamicTypeSize.isAccessibilitySize && verticalSizeClass != .compact
    }

    /// After a purchase on the hard paywall the app unlocks by itself: nothing is left to tap.
    private var showsPurchaseSection: Bool {
        if case .dismissible = presentation {
            return true
        }
        return !model.isSucceeded
    }
}

// MARK: - Header

extension PaywallView {
    private enum HeaderKind {
        case freeWindow
        case freeWindowEnded
        case subscriptionEnded
        case purchased
        case restored

        var isSuccess: Bool {
            self == .purchased || self == .restored
        }

        var title: LocalizedStringResource {
            switch self {
            case .freeWindow: L10n.Paywall.Header.FreeWindow.title
            case .freeWindowEnded: L10n.Paywall.Header.FreeWindowEnded.title
            case .subscriptionEnded: L10n.Paywall.Header.SubscriptionEnded.title
            case .purchased: L10n.Paywall.Success.Purchased.title
            case .restored: L10n.Paywall.Success.Restored.title
            }
        }

        var subtitle: LocalizedStringResource {
            switch self {
            case .freeWindow: L10n.Paywall.Header.FreeWindow.subtitle
            case .freeWindowEnded: L10n.Paywall.Header.FreeWindowEnded.subtitle
            case .subscriptionEnded: L10n.Paywall.Header.SubscriptionEnded.subtitle
            case .purchased: L10n.Paywall.Success.Purchased.body
            case .restored: L10n.Paywall.Success.Restored.body
            }
        }
    }

    private var headerKind: HeaderKind {
        switch model.phase {
        case .success(.purchased):
            return .purchased
        case .success(.restored):
            return .restored
        case .loading, .offer, .purchasing, .restoring, .pending, .failed:
            break
        }
        switch presentation {
        case .locked(.freeWindowEnded, _, _):
            return .freeWindowEnded
        case .locked(.subscriptionEnded, _, _):
            return .subscriptionEnded
        case .dismissible:
            return .freeWindow
        }
    }

    private var header: some View {
        let kind = headerKind
        let tint = (kind.isSuccess ? Tokens.Color.success : Tokens.Color.accent).color
        return VStack(spacing: Tokens.Spacing.md) {
            Image(systemName: kind.isSuccess ? "checkmark" : "tv.fill")
                .font(Tokens.Typography.largeTitle.font)
                .foregroundStyle(tint)
                .frame(width: iconDiameter, height: iconDiameter)
                .glassSurface(in: Circle(), tint: tint.opacity(0.2))
                .accessibilityHidden(true)
            Text(kind.title)
                .font(Tokens.Typography.title.font)
                .foregroundStyle(Tokens.Color.textPrimary.color)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("paywall.screen.title")
            Text(kind.subtitle)
                .font(Tokens.Typography.body.font)
                .foregroundStyle(Tokens.Color.textSecondary.color)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity)
    }
}

// MARK: - Content

extension PaywallView {
    private var valuePoints: some View {
        Card(style: .glass) {
            VStack(alignment: .leading, spacing: Tokens.Spacing.lg) {
                ValuePointRow(
                    symbol: "iphone.radiowaves.left.and.right",
                    title: L10n.Paywall.Value.Remote.title,
                    detail: L10n.Paywall.Value.Remote.body
                )
                ValuePointRow(
                    symbol: "wifi",
                    title: L10n.Paywall.Value.Connection.title,
                    detail: L10n.Paywall.Value.Connection.body
                )
                ValuePointRow(
                    symbol: "checkmark.seal.fill",
                    title: L10n.Paywall.Value.Everything.title,
                    detail: L10n.Paywall.Value.Everything.body
                )
                ValuePointRow(
                    symbol: "hand.raised.fill",
                    title: L10n.Paywall.Value.Privacy.title,
                    detail: L10n.Paywall.Value.Privacy.body
                )
            }
        }
        .accessibilityIdentifier("paywall.screen.values")
    }

    private var pendingCard: some View {
        Card(style: .glass) {
            HStack(alignment: .firstTextBaseline, spacing: Tokens.Spacing.md) {
                Image(systemName: "hourglass")
                    .font(Tokens.Typography.headline.font)
                    .foregroundStyle(Tokens.Color.warning.color)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: Tokens.Spacing.xxs) {
                    Text(L10n.Paywall.Pending.title)
                        .font(Tokens.Typography.headline.font)
                        .foregroundStyle(Tokens.Color.textPrimary.color)
                    Text(L10n.Paywall.Pending.body)
                        .font(Tokens.Typography.subheadline.font)
                        .foregroundStyle(Tokens.Color.textSecondary.color)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("paywall.screen.pending")
    }
}

// MARK: - Purchase

extension PaywallView {
    private var purchaseBar: some View {
        purchaseSection
            .padding(.horizontal, Tokens.Spacing.xl)
            .padding(.top, Tokens.Spacing.lg)
            .padding(.bottom, Tokens.Spacing.sm)
            .frame(maxWidth: readableWidth)
            .frame(maxWidth: .infinity)
            .background {
                Color.clear
                    .glassSurface(
                        in: UnevenRoundedRectangle(
                            topLeadingRadius: Tokens.Radius.xl,
                            topTrailingRadius: Tokens.Radius.xl,
                            style: .continuous
                        )
                    )
                    .ignoresSafeArea(edges: .bottom)
            }
    }

    private var purchaseSection: some View {
        VStack(spacing: Tokens.Spacing.sm) {
            failureMessage
            if model.isSucceeded {
                proceedButton
            } else {
                price
                // Guideline 3.1.2: Terms and Privacy right under Subscribe, next to the price and the
                // renewal terms, so the pinned bar shows them without scrolling. The links' 44-point
                // row already spaces the button from the terms.
                VStack(spacing: links.hasLegalLinks ? 0 : CGFloat(Tokens.Spacing.sm)) {
                    subscribeButton
                    legalLinksRow
                    renewalTerms
                }
                restoreButton
            }
        }
    }

    private var renewalTerms: some View {
        Text(L10n.Paywall.Offer.renewalTerms)
            .font(Tokens.Typography.footnote.font)
            .foregroundStyle(Tokens.Color.textSecondary.color)
            .multilineTextAlignment(.center)
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityIdentifier("paywall.screen.renewalTerms")
    }

    @ViewBuilder
    private var failureMessage: some View {
        if case .failed(let failure) = model.phase {
            InlineToast(
                style: failure == .nothingToRestore ? .info : .error,
                message: failure.message,
                action: failure.canRetryLoading ? retryAction : nil
            )
            .accessibilityIdentifier("paywall.screen.message")
        }
    }

    private var retryAction: LabeledAction {
        LabeledAction(L10n.Paywall.Action.tryAgain) {
            HapticEngine.shared.play(.keyPress)
            Task {
                await model.load()
            }
        }
    }

    /// Guideline 3.1.2: the subscription's name right above its full yearly price, the most prominent
    /// price on the screen.
    @ViewBuilder
    private var price: some View {
        if let offer = model.offer {
            VStack(spacing: Tokens.Spacing.xxs) {
                offerName(offer)
                    .font(Tokens.Typography.headline.font)
                    .foregroundStyle(Tokens.Color.textPrimary.color)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("paywall.screen.offerName")
                Text(L10n.Paywall.Offer.pricePerYear(offer.localizedPrice))
                    .font(Tokens.Typography.title2.font)
                    .foregroundStyle(Tokens.Color.textPrimary.color)
                    .multilineTextAlignment(.center)
                    .accessibilityIdentifier("paywall.screen.price")
            }
        } else if model.phase == .loading {
            HStack(spacing: Tokens.Spacing.sm) {
                ProgressView()
                Text(L10n.Paywall.Offer.loading)
            }
            .font(Tokens.Typography.subheadline.font)
            .foregroundStyle(Tokens.Color.textSecondary.color)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("paywall.screen.priceLoading")
        }
    }

    /// The subscription's name as the App Store shows it, or the paywall's own name for it when the
    /// store gives none.
    private func offerName(_ offer: SubscriptionOffer) -> Text {
        if let title = offer.title {
            // Store data, already localized in App Store Connect, like a TV's name: shown as it is.
            return Text(verbatim: title)
        }
        return Text(L10n.Paywall.Offer.defaultName)
    }

    private var subscribeButton: some View {
        let isPurchasing = model.phase == .purchasing
        return Button {
            HapticEngine.shared.play(.firmPress)
            Task {
                await model.subscribe()
            }
        } label: {
            // The style hides the title behind a spinner while purchasing; VoiceOver reads the progress.
            Text(isPurchasing ? L10n.Paywall.Progress.purchasing : L10n.Paywall.Action.subscribe)
        }
        .buttonStyle(.primary(isLoading: isPurchasing))
        .disabled(!model.canSubscribe)
        .accessibilityIdentifier("paywall.screen.subscribe")
    }

    private var restoreButton: some View {
        let isRestoring = model.phase == .restoring
        return Button {
            HapticEngine.shared.play(.keyPress)
            Task {
                await model.restore()
            }
        } label: {
            HStack(spacing: Tokens.Spacing.sm) {
                if isRestoring {
                    ProgressView()
                }
                Text(isRestoring ? L10n.Paywall.Progress.restoring : L10n.Paywall.Action.restore)
            }
        }
        .buttonStyle(.tertiary)
        .disabled(!model.canRestore)
        .accessibilityIdentifier("paywall.screen.restore")
    }

    @ViewBuilder
    private var proceedButton: some View {
        if case .dismissible(let close) = presentation {
            Button {
                HapticEngine.shared.play(.firmPress)
                close()
            } label: {
                Text(L10n.Paywall.Action.proceed)
            }
            .buttonStyle(.primary)
            .accessibilityIdentifier("paywall.screen.proceed")
        }
    }
}

// MARK: - Footer, close button and feedback

extension PaywallView {
    private var footer: some View {
        VStack(spacing: Tokens.Spacing.xs) {
            // Until a purchase succeeds the purchase section shows Terms and Privacy under Subscribe;
            // after it, that section no longer does, so the links move here.
            if model.isSucceeded {
                legalLinksRow
            }
            if let support = links.support {
                linkButton(L10n.Paywall.Link.support, destination: support, identifier: "paywall.screen.support")
            }
            if case .locked(_, let signOut, let deleteAccount) = presentation {
                Divider()
                    .padding(.vertical, Tokens.Spacing.sm)
                Button {
                    HapticEngine.shared.play(.keyPress)
                    signOut()
                } label: {
                    Text(L10n.Paywall.Action.signOut)
                }
                .buttonStyle(.tertiary)
                .accessibilityIdentifier("paywall.screen.signOut")
                Button(role: .destructive) {
                    HapticEngine.shared.play(.keyPress)
                    deleteAccount()
                } label: {
                    Text(L10n.Paywall.Action.deleteAccount)
                }
                .buttonStyle(.tertiary)
                .accessibilityIdentifier("paywall.screen.deleteAccount")
            }
        }
        .disabled(model.isTransacting)
    }

    /// Terms of Use and Privacy Policy side by side, Terms first (on the leading side, so on the right
    /// in Arabic), stacked when larger text no longer fits them on one line.
    @ViewBuilder
    private var legalLinksRow: some View {
        if links.hasLegalLinks {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: Tokens.Spacing.sm) {
                    legalLinks(separated: true)
                }
                VStack(spacing: 0) {
                    legalLinks(separated: false)
                }
            }
            .disabled(model.isTransacting)
        }
    }

    @ViewBuilder
    private func legalLinks(separated: Bool) -> some View {
        if let terms = links.terms {
            linkButton(L10n.Paywall.Link.terms, destination: terms, identifier: "paywall.screen.terms")
        }
        if separated, links.terms != nil, links.privacy != nil {
            Circle()
                .fill(Tokens.Color.textSecondary.color)
                .frame(width: Tokens.Spacing.xs, height: Tokens.Spacing.xs)
                .accessibilityHidden(true)
        }
        if let privacy = links.privacy {
            linkButton(L10n.Paywall.Link.privacy, destination: privacy, identifier: "paywall.screen.privacy")
        }
    }

    private func linkButton(
        _ title: LocalizedStringResource,
        destination: URL,
        identifier: String
    ) -> some View {
        Button {
            HapticEngine.shared.play(.keyPress)
            openURL(destination)
        } label: {
            Text(title)
                .font(Tokens.Typography.footnote.font)
        }
        .buttonStyle(.tertiary)
        .accessibilityAddTraits(.isLink)
        .accessibilityIdentifier(identifier)
    }

    @ViewBuilder
    private var closeButton: some View {
        if case .dismissible(let close) = presentation {
            Button {
                HapticEngine.shared.play(.keyPress)
                close()
            } label: {
                Image(systemName: "xmark")
                    .font(Tokens.Typography.headline.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
                    .frame(width: Tokens.Size.minTouchTarget, height: Tokens.Size.minTouchTarget)
                    .glassSurface(in: Circle(), isInteractive: true)
                    .accessibilityLabel(Text(L10n.Paywall.Action.close))
            }
            .buttonStyle(.plain)
            .disabled(model.isTransacting)
            .accessibilityIdentifier("paywall.screen.close")
            .padding(Tokens.Spacing.lg)
        }
    }

    private func playFeedback(for phase: PaywallModel.Phase) {
        switch phase {
        case .success:
            HapticEngine.shared.play(.success)
        case .failed(.nothingToRestore), .pending:
            HapticEngine.shared.play(.warning)
        case .failed:
            HapticEngine.shared.play(.error)
        case .loading, .offer, .purchasing, .restoring:
            break
        }
    }
}

// MARK: - Supporting types

/// The paywall's web and support links; a missing one is hidden. Release builds must set
/// `TMTermsURL` and `TMPrivacyURL` (Guideline 3.1.2).
struct PaywallLinks: Hashable, Sendable {
    var terms: URL?
    var privacy: URL?
    var support: URL?

    /// Whether the Terms of Use or the Privacy Policy link is set.
    var hasLegalLinks: Bool {
        terms != nil || privacy != nil
    }
}

extension PaywallLinks {
    init(configuration: AppConfiguration) {
        self.init(
            terms: configuration.termsURL,
            privacy: configuration.privacyURL,
            support: configuration.supportMailURL
        )
    }
}

/// One line of what the subscription includes: a symbol, a title and a short description.
private struct ValuePointRow: View {
    let symbol: String
    let title: LocalizedStringResource
    let detail: LocalizedStringResource

    @ScaledMetric(relativeTo: .headline) private var symbolWidth: CGFloat = 28

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: Tokens.Spacing.md) {
            Image(systemName: symbol)
                .font(Tokens.Typography.headline.font)
                .foregroundStyle(Tokens.Color.accent.color)
                .frame(width: symbolWidth)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: Tokens.Spacing.xxs) {
                Text(title)
                    .font(Tokens.Typography.headline.font)
                    .foregroundStyle(Tokens.Color.textPrimary.color)
                    .fixedSize(horizontal: false, vertical: true)
                Text(detail)
                    .font(Tokens.Typography.subheadline.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .accessibilityElement(children: .combine)
    }
}
