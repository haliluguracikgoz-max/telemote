import DesignSystem
import PairingFeature
import SwiftUI

/// The troubleshooting center (spec §8.3): a brand-aware checklist with the most likely fix first
/// and open. Each check runs again with "Test again"; the item the user works on is tested again
/// when the app returns from Settings or from the TV.
///
/// Show it at the root of a `NavigationStack` (it sets the title and a Done button), or use
/// `TroubleshootingSheet`, which adds the stack and owns the model.
struct TroubleshootingView: View {
    private let model: TroubleshootingModel
    private let actions: TroubleshootingActions
    private let onDone: @MainActor () -> Void
    /// Open when the center appears: the suggested item, or the first one.
    private let initiallyExpandedTopic: TroubleshootingTopic?

    @Environment(\.scenePhase) private var scenePhase

    /// The content column's width on iPad and in landscape.
    private static let maxContentWidth: CGFloat = 680

    /// - Parameters:
    ///   - openSettings: opens this app's page in the Settings app (`SystemSettings.open`).
    ///   - onPairAgain: pairs the TV again (its stored keys stay until that succeeds); nil hides "Pair again".
    ///   - onEnterIPAddress: opens manual IP address entry; nil hides "Enter IP address".
    ///   - onDone: the user tapped Done; close the center.
    init(
        model: TroubleshootingModel,
        openSettings: @escaping @MainActor () -> Void,
        onPairAgain: (@MainActor () -> Void)? = nil,
        onEnterIPAddress: (@MainActor () -> Void)? = nil,
        onDone: @escaping @MainActor () -> Void
    ) {
        self.model = model
        actions = TroubleshootingActions(
            openSettings: openSettings,
            pairAgain: onPairAgain,
            enterIPAddress: onEnterIPAddress
        )
        self.onDone = onDone
        initiallyExpandedTopic = model.focusedTopic ?? model.items.first?.topic
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Tokens.Spacing.lg) {
                Text(intro)
                    .font(Tokens.Typography.body.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
                    .fixedSize(horizontal: false, vertical: true)
                if model.isResolved {
                    InlineToast(
                        style: .success,
                        message: L10n.Troubleshooting.resolved,
                        action: LabeledAction(L10n.Troubleshooting.Action.done, handler: onDone)
                    )
                    .accessibilityIdentifier("troubleshooting.resolved")
                }
                ForEach(model.items) { item in
                    TroubleshootingItemCard(
                        item: item,
                        model: model,
                        actions: actions,
                        isInitiallyExpanded: item.topic == initiallyExpandedTopic
                    )
                }
            }
            .padding(Tokens.Spacing.xl)
            .frame(maxWidth: Self.maxContentWidth, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
        .screenBackground()
        .navigationTitle(Text(L10n.Troubleshooting.title))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                Button {
                    HapticEngine.shared.play(.keyPress)
                    onDone()
                } label: {
                    Text(L10n.Troubleshooting.Action.done)
                }
                .accessibilityIdentifier("troubleshooting.done")
            }
        }
        .onAppear {
            HapticEngine.shared.prepare()
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active {
                model.appDidBecomeActive()
            }
        }
        .onDisappear {
            model.cancel()
        }
    }

    private var intro: LocalizedStringResource {
        switch model.context.entryPoint {
        case .discovery: L10n.Troubleshooting.Intro.discovery
        case .pairing: L10n.Troubleshooting.Intro.pairing
        case .remote: L10n.Troubleshooting.Intro.remote
        }
    }
}
