import PairingFeature
import SwiftUI

/// The troubleshooting center in its own navigation stack, ready for a sheet: discovery and the
/// remote present it with their context and checks (pairing presents `TroubleshootingView` from a
/// failure itself). Done closes the sheet; so do "Pair again" and "Enter IP address", before they
/// call their handlers.
///
/// ```swift
/// .sheet(isPresented: $isShowingHelp) {
///     TroubleshootingSheet(
///         context: TroubleshootingContext(entryPoint: .remote, tvProtocol: device.tvProtocol, issue: error),
///         test: { topic in await checks.run(topic, for: device) },
///         openSettings: SystemSettings.open
///     )
/// }
/// ```
struct TroubleshootingSheet: View {
    @State private var model: TroubleshootingModel
    private let openSettings: @MainActor () -> Void
    private let onPairAgain: (@MainActor () -> Void)?
    private let onEnterIPAddress: (@MainActor () -> Void)?

    @Environment(\.dismiss) private var dismiss

    /// - Parameters:
    ///   - context: where the center was opened from, the TV's protocol and the error, if any.
    ///   - test: runs "Test again" for a topic, for example a fresh probe of the TV.
    ///   - openSettings: opens this app's page in the Settings app (`SystemSettings.open`).
    ///   - onPairAgain: pairs the TV again (its stored keys stay until that succeeds); nil hides "Pair again".
    ///   - onEnterIPAddress: opens manual IP address entry; nil hides "Enter IP address".
    init(
        context: TroubleshootingContext,
        test: @escaping @Sendable (TroubleshootingTopic) async -> TroubleshootingTestResult,
        openSettings: @escaping @MainActor () -> Void,
        onPairAgain: (@MainActor () -> Void)? = nil,
        onEnterIPAddress: (@MainActor () -> Void)? = nil
    ) {
        _model = State(initialValue: TroubleshootingModel(context: context, test: test))
        self.openSettings = openSettings
        self.onPairAgain = onPairAgain
        self.onEnterIPAddress = onEnterIPAddress
    }

    var body: some View {
        NavigationStack {
            TroubleshootingView(
                model: model,
                openSettings: openSettings,
                onPairAgain: closingFirst(onPairAgain),
                onEnterIPAddress: closingFirst(onEnterIPAddress),
                onDone: { dismiss() }
            )
        }
    }

    /// `handler`, called after the sheet starts to close.
    private func closingFirst(_ handler: (@MainActor () -> Void)?) -> (@MainActor () -> Void)? {
        guard let handler else { return nil }
        return {
            dismiss()
            handler()
        }
    }
}
