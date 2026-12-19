import DesignSystem
import OnboardingFeature
import SwiftUI
import UIKit

/// The live discovery list (spec §5, §8.1): TVs appear as they are found; when nothing turns up
/// within a few seconds, manual IP entry and help move up while the search goes on, for up to 5
/// minutes; a TV that is on the network but does not respond shows how to restart it; a refused local
/// network permission shows the recovery screen. Scanning runs while the view is on screen and the
/// app is in the foreground.
///
/// The view shows its own title. In the add-a-TV flow, wrap it in a `NavigationStack` with a
/// cancel button in the toolbar and an inline, empty navigation title.
struct DiscoveryListView: View {
    @Bindable var model: DiscoveryListModel
    /// Opens the app's page in the Settings app (the local network switch is there).
    let openSettings: @MainActor () -> Void

    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        content
            .screenBackground()
            .animation(reduceMotion ? nil : .smooth(duration: 0.3), value: model.phase)
            .task {
                await model.run()
            }
            // From the start, so the model also knows when the list appears before the app is active.
            .onChange(of: scenePhase, initial: true) { _, phase in
                switch phase {
                case .active:
                    model.appBecameActive()
                case .inactive:
                    model.appBecameInactive()
                case .background:
                    model.appWentToBackground()
                @unknown default:
                    break
                }
            }
            .onChange(of: model.tvs.count) { previous, count in
                if count > previous {
                    announce(L10n.Discovery.Found.announcement(count))
                }
            }
            // Once for each TV: it keeps its place in the list while it restarts. The manual entry sheet
            // speaks for itself.
            .onChange(of: model.unresponsiveTVs.map(\.id)) { previous, _ in
                let newTV = model.unresponsiveTVs.first { !previous.contains($0.id) }
                if let newTV, !model.isManualEntryPresented {
                    announce(newTV.message)
                }
            }
            .onChange(of: model.phase) { _, phase in
                switch phase {
                case .empty:
                    announce(L10n.Discovery.Empty.title)
                case .noNetwork:
                    announce(L10n.Discovery.NoNetwork.title)
                case .idle, .searching, .slow, .found, .notResponding, .permissionDenied:
                    break
                }
            }
            .sheet(
                isPresented: $model.isManualEntryPresented,
                onDismiss: {
                    model.manualEntryDismissed()
                },
                content: {
                    ManualIPEntryView(model: model.manualEntry, openSettings: openSettings)
                }
            )
    }

    @ViewBuilder
    private var content: some View {
        if model.phase == .permissionDenied {
            LocalNetworkDeniedView(model: model, openSettings: openSettings)
                .transition(.opacity)
        } else {
            list
                .transition(.opacity)
        }
    }

    private var list: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Tokens.Spacing.xl) {
                DiscoveryHeader(phase: model.phase, unresponsiveTV: model.unresponsiveTVs.first)
                switch model.phase {
                case .found:
                    tvList
                case .notResponding:
                    restartSteps
                case .empty:
                    tips
                case .idle, .searching, .slow, .noNetwork, .permissionDenied:
                    EmptyView()
                }
                phaseActions
                if model.unsupportedCount > 0 {
                    Text(L10n.Discovery.unsupportedFootnote(model.unsupportedCount))
                        .font(Tokens.Typography.footnote.font)
                        .foregroundStyle(Tokens.Color.textSecondary.color)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("discovery.list.unsupported")
                }
                moreOptions
            }
            .padding(.horizontal, Tokens.Spacing.xl)
            .padding(.vertical, Tokens.Spacing.xxl)
            .frame(maxWidth: OnboardingLayout.contentWidth, alignment: .leading)
            .frame(maxWidth: .infinity)
            .animation(reduceMotion ? nil : .smooth(duration: 0.3), value: model.tvs)
            .animation(reduceMotion ? nil : .smooth(duration: 0.3), value: model.unresponsiveTVs)
        }
        .scrollBounceBehavior(.basedOnSize)
    }

    // MARK: - Found TVs

    private var tvList: some View {
        VStack(alignment: .leading, spacing: Tokens.Spacing.sm) {
            ForEach(model.tvs) { tv in
                Button {
                    HapticEngine.shared.play(.selection)
                    model.select(tv)
                } label: {
                    DiscoveredTVRow(tv: tv)
                }
                .buttonStyle(DiscoveryCardButtonStyle())
                .transition(rowTransition)
                .accessibilityIdentifier("discovery.list.tv")
            }
            unresponsiveCards(model.unresponsiveTVs[...])
            if model.isScanning {
                SearchingLine()
            }
        }
    }

    /// Rows fade in, and grow slightly unless Reduce Motion is on.
    private var rowTransition: AnyTransition {
        reduceMotion ? .opacity : .opacity.combined(with: .scale(scale: 0.96))
    }

    // MARK: - TVs that do not respond

    /// No other TV was found: the steps for the TV in the header. The search goes on below them, and
    /// the list replaces them once a TV answers.
    private var restartSteps: some View {
        VStack(alignment: .leading, spacing: Tokens.Spacing.sm) {
            Card {
                RestartTVSteps()
            }
            .accessibilityIdentifier("discovery.list.restartSteps")
            unresponsiveCards(model.unresponsiveTVs.dropFirst())
            if model.isScanning {
                SearchingLine()
            }
        }
    }

    private func unresponsiveCards(_ tvs: ArraySlice<UnresponsiveTV>) -> some View {
        ForEach(tvs) { tv in
            UnresponsiveTVCard(tv: tv) {
                HapticEngine.shared.play(.keyPress)
                model.needHelpTapped(for: tv)
            }
            .transition(rowTransition)
        }
    }

    // MARK: - Nothing found

    private var tips: some View {
        Card {
            VStack(alignment: .leading, spacing: Tokens.Spacing.lg) {
                OnboardingPoint(systemName: "power", text: L10n.Discovery.Empty.tipPower)
                OnboardingPoint(systemName: "wifi", text: L10n.Discovery.Empty.tipNetwork)
                OnboardingPoint(systemName: "shield.slash", text: L10n.Discovery.Empty.tipVpn)
            }
        }
        .accessibilityIdentifier("discovery.list.tips")
    }

    /// The buttons that move up when the scan needs the user: manual entry once it is slow, a new
    /// search once nothing was found or the network is back.
    @ViewBuilder
    private var phaseActions: some View {
        switch model.phase {
        case .slow:
            enterIPButton()
                .buttonStyle(.primary)
        case .empty:
            VStack(spacing: Tokens.Spacing.sm) {
                searchAgainButton()
                    .buttonStyle(.primary)
                enterIPButton()
                    .buttonStyle(.secondary)
            }
        case .noNetwork:
            searchAgainButton()
                .buttonStyle(.primary)
        case .idle, .searching, .found, .notResponding, .permissionDenied:
            EmptyView()
        }
    }

    /// "Don't see your TV?": the actions that did not move up, as text links in line with the heading,
    /// and the Demo TV.
    private var moreOptions: some View {
        VStack(alignment: .leading, spacing: Tokens.Spacing.sm) {
            Text(L10n.Discovery.Footer.missingTv)
                .font(Tokens.Typography.headline.font)
                .foregroundStyle(Tokens.Color.textPrimary.color)
                .accessibilityAddTraits(.isHeader)
            OnboardingLinkColumn {
                if !isEnterIPPromoted {
                    enterIPButton(titleAlignment: .leading)
                }
                Button {
                    HapticEngine.shared.play(.keyPress)
                    model.needHelpTapped()
                } label: {
                    Text(L10n.Discovery.Action.help)
                        .multilineTextAlignment(.leading)
                }
                .accessibilityIdentifier("discovery.list.help")
                if model.phase == .found || model.phase == .notResponding, !model.isScanning {
                    searchAgainButton(titleAlignment: .leading)
                }
            }
            if model.isDemoAvailable {
                demoCard
                    .padding(.top, Tokens.Spacing.sm)
            }
        }
    }

    private var isEnterIPPromoted: Bool {
        model.phase == .slow || model.phase == .empty
    }

    /// Manual IP entry. `titleAlignment` lines up the title's lines when it wraps: centered in a
    /// full-width button, on the leading edge in a text link.
    private func enterIPButton(titleAlignment: TextAlignment = .center) -> some View {
        Button {
            HapticEngine.shared.play(.keyPress)
            model.showManualEntry()
        } label: {
            Text(L10n.Discovery.Action.enterIp)
                .multilineTextAlignment(titleAlignment)
        }
        .accessibilityIdentifier("discovery.list.manualIP")
    }

    /// A new search. `titleAlignment` as for `enterIPButton(titleAlignment:)`.
    private func searchAgainButton(titleAlignment: TextAlignment = .center) -> some View {
        Button {
            HapticEngine.shared.play(.keyPress)
            model.searchAgain()
        } label: {
            Text(L10n.Discovery.Action.searchAgain)
                .multilineTextAlignment(titleAlignment)
        }
        .accessibilityIdentifier("discovery.list.searchAgain")
    }

    private var demoCard: some View {
        Button {
            HapticEngine.shared.play(.keyPress)
            model.tryDemoTapped()
        } label: {
            DiscoveryCardLabel(systemName: "play.tv") {
                Text(L10n.Discovery.Action.demo)
                    .font(Tokens.Typography.headline.font)
                    .foregroundStyle(Tokens.Color.textPrimary.color)
                Text(L10n.Discovery.Action.demoCaption)
                    .font(Tokens.Typography.subheadline.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
            }
        }
        .buttonStyle(DiscoveryCardButtonStyle())
        .accessibilityIdentifier("discovery.list.demo")
    }

    private func announce(_ message: LocalizedStringResource) {
        UIAccessibility.post(notification: .announcement, argument: String(localized: message))
    }
}

/// The search goes on, below what it found so far.
private struct SearchingLine: View {
    var body: some View {
        HStack(spacing: Tokens.Spacing.sm) {
            ProgressView()
                .controlSize(.small)
                .tint(Tokens.Color.accent.color)
            Text(L10n.Discovery.Found.searching)
        }
        .font(Tokens.Typography.footnote.font)
        .foregroundStyle(Tokens.Color.textSecondary.color)
        .padding(.top, Tokens.Spacing.xs)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("discovery.list.searching")
    }
}

/// The title of the discovery screen for each phase, with a symbol while there is no list.
private struct DiscoveryHeader: View {
    let phase: DiscoveryPhase
    /// The TV that `.notResponding` is about.
    let unresponsiveTV: UnresponsiveTV?

    var body: some View {
        VStack(alignment: .leading, spacing: Tokens.Spacing.md) {
            if let symbol {
                OnboardingSymbol(systemName: symbol.name, tint: symbol.tint, isAnimating: isSearching)
                    .padding(.bottom, Tokens.Spacing.xs)
            }
            OnboardingTitle(title, identifier: "discovery.list.title")
            if let message {
                Text(message)
                    .font(Tokens.Typography.body.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
            }
        }
        .fixedSize(horizontal: false, vertical: true)
    }

    private var isSearching: Bool {
        phase == .idle || phase == .searching || phase == .slow
    }

    private var symbol: (name: String, tint: Color)? {
        switch phase {
        case .idle, .searching, .slow:
            return ("dot.radiowaves.left.and.right", Tokens.Color.accent.color)
        case .empty:
            return ("magnifyingglass", Tokens.Color.accent.color)
        case .notResponding:
            // As on the remote, for the same problem.
            return ("wifi.exclamationmark", Tokens.Color.warning.color)
        case .noNetwork:
            return ("wifi.slash", Tokens.Color.warning.color)
        case .found, .permissionDenied:
            return nil
        }
    }

    private var title: LocalizedStringResource {
        switch phase {
        case .idle, .searching:
            return L10n.Discovery.Searching.title
        case .slow:
            return L10n.Discovery.Slow.title
        case .empty:
            return L10n.Discovery.Empty.title
        case .found:
            return L10n.Discovery.Found.title
        case .notResponding:
            return L10n.Discovery.NotResponding.title
        case .noNetwork:
            return L10n.Discovery.NoNetwork.title
        case .permissionDenied:
            return L10n.Discovery.Denied.title
        }
    }

    private var message: LocalizedStringResource? {
        switch phase {
        case .idle, .searching:
            return L10n.Discovery.Searching.body
        case .slow:
            return L10n.Discovery.Slow.body
        case .empty:
            return L10n.Discovery.Empty.body
        case .found:
            return L10n.Discovery.Found.body
        case .notResponding:
            return unresponsiveTV?.message
        case .noNetwork:
            return L10n.Discovery.NoNetwork.body
        case .permissionDenied:
            return L10n.Discovery.Denied.body
        }
    }
}
