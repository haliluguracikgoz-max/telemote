import DesignSystem
import PairingFeature
import RemoteCore
import SwiftUI

/// The pairing screen for one TV: it connects, shows the brand's instructions while the TV asks
/// (accept the prompt with the TV remote, or type the code the TV shows), then success, or a
/// failure with its next steps and the troubleshooting center.
///
/// Show it at the root of a `NavigationStack`: it sets the title and a Cancel (later Close)
/// button. It starts pairing when it appears and stops a running attempt when it disappears; a
/// paired TV stays connected for the remote. Create the model once per pairing, not in a `body`:
///
/// ```swift
/// PairingView(
///     model: pairingModel,  // PairingModel(controller: controller, credentials: credentialStore)
///     troubleshootingTest: { topic in await checks.run(topic, for: device) },
///     openSettings: SystemSettings.open,
///     onPaired: { flow.handle(.paired(device)) },
///     onClose: { flow.handle(.pairingCancelled) }
/// )
/// ```
struct PairingView: View {
    private let model: PairingModel
    private let troubleshootingTest: @Sendable (TroubleshootingTopic) async -> TroubleshootingTestResult
    private let openSettings: @MainActor () -> Void
    private let onPaired: @MainActor () -> Void
    private let onClose: @MainActor () -> Void

    @Environment(\.scenePhase) private var scenePhase
    /// The troubleshooting center opened from a failure; kept after it closes to read its result.
    @State private var troubleshooting: TroubleshootingModel?
    @State private var isShowingTroubleshooting = false
    @State private var pairsAgainAfterTroubleshooting = false

    /// How long the success state stays before the remote opens.
    private static let successPause = Duration.milliseconds(900)
    /// The content column's width on iPad and in landscape.
    private static let maxContentWidth: CGFloat = 560

    /// - Parameters:
    ///   - model: drives the attempt; `start()` runs when the screen appears.
    ///   - troubleshootingTest: runs "Test again" in the troubleshooting center, for example a
    ///     fresh probe of this TV.
    ///   - openSettings: opens this app's page in the Settings app (`SystemSettings.open`).
    ///   - onPaired: the TV is connected; called shortly after the success state appears.
    ///   - onClose: the user left with Cancel or Close.
    init(
        model: PairingModel,
        troubleshootingTest: @escaping @Sendable (TroubleshootingTopic) async -> TroubleshootingTestResult,
        openSettings: @escaping @MainActor () -> Void,
        onPaired: @escaping @MainActor () -> Void,
        onClose: @escaping @MainActor () -> Void
    ) {
        self.model = model
        self.troubleshootingTest = troubleshootingTest
        self.openSettings = openSettings
        self.onPaired = onPaired
        self.onClose = onClose
    }

    var body: some View {
        ScrollView {
            VStack(spacing: Tokens.Spacing.xl) {
                PairingIllustration(scene: scene)
                phaseContent
            }
            .padding(Tokens.Spacing.xl)
            .frame(maxWidth: Self.maxContentWidth)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            actionBar
        }
        .screenBackground()
        .navigationTitle(Text(L10n.Pairing.navigationTitle))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                closeButton
            }
        }
        .sheet(isPresented: $isShowingTroubleshooting) {
            troubleshootingSheet
        }
        .onAppear {
            HapticEngine.shared.prepare()
            model.start()
        }
        .onDisappear {
            model.cancel()
        }
        .onChange(of: scenePhase) { _, phase in
            // While the troubleshooting center is open it runs its own check on return.
            if phase == .active && !isShowingTroubleshooting {
                model.appDidBecomeActive()
            }
        }
        .onChange(of: stage) { _, stage in
            stageDidChange(to: stage)
        }
        .onChange(of: isShowingTroubleshooting) { _, isShowing in
            if !isShowing {
                troubleshootingDidClose()
            }
        }
        .task(id: stage) {
            await openRemoteAfterSuccess()
        }
    }

    // MARK: - Content

    @ViewBuilder
    private var phaseContent: some View {
        switch model.phase {
        case .idle, .connecting:
            PairingHeader(
                title: L10n.Pairing.Connecting.title(model.device.displayName),
                message: L10n.Pairing.Connecting.body
            )
            ProgressView()
                .controlSize(.large)
                .tint(Tokens.Color.accent.color)
        case .awaitingAcceptance(let countdown):
            PairingHeader(title: model.brand.acceptTitle, message: model.brand.acceptBody)
            PairingCountdownView(countdown: countdown)
        case .enteringCode(let request):
            PairingHeader(title: L10n.Pairing.Code.title, message: L10n.Pairing.Code.body)
            if request.followsWrongCode {
                InlineToast(style: .warning, message: L10n.Pairing.Code.wrong)
            }
            PairingCodeField(model: model)
        case .checkingCode:
            PairingHeader(title: L10n.Pairing.Code.title, message: L10n.Pairing.Code.body)
            PairingCodeCheckingView(
                characters: model.codeEntry?.characters ?? "",
                length: model.codeEntry?.format.length ?? 0
            )
        case .paired:
            PairingHeader(
                title: L10n.Pairing.Success.title,
                message: L10n.Pairing.Success.body(model.device.displayName)
            )
        case .failed(let failure):
            PairingHeader(title: failure.title(for: model.brand), message: failure.message(for: model.brand))
            if failure.reason == .limitedMode {
                Card {
                    RokuSettingsGuide()
                }
            }
        case .cancelled:
            PairingHeader(title: L10n.Pairing.Cancelled.title, message: L10n.Pairing.Cancelled.body)
        }
    }

    private var scene: PairingIllustration.Scene {
        switch model.phase {
        case .idle, .connecting: .connecting
        case .awaitingAcceptance: .prompt
        case .enteringCode(let request): .code(length: request.format.length)
        case .checkingCode: .code(length: model.codeEntry?.format.length ?? 0)
        case .paired: .success
        case .failed(let failure): failure.reason == .limitedMode ? .settings : .problem
        case .cancelled: .stopped
        }
    }

    /// Cancel while an attempt runs, Close otherwise; hidden while the remote opens.
    @ViewBuilder
    private var closeButton: some View {
        if model.phase != .paired {
            Button {
                HapticEngine.shared.play(.keyPress)
                close()
            } label: {
                Text(model.phase.isInProgress ? L10n.Pairing.Action.cancel : L10n.Pairing.Action.close)
            }
            .accessibilityIdentifier("pairing.close")
        }
    }

    /// The next steps after a failure or a cancellation, pinned above the home indicator.
    @ViewBuilder
    private var actionBar: some View {
        let actions = barActions
        if !actions.isEmpty {
            VStack(spacing: Tokens.Spacing.sm) {
                ForEach(actions, id: \.self) { action in
                    actionButton(action, isPrimary: action == actions.first)
                }
            }
            .padding(.horizontal, Tokens.Spacing.xl)
            .padding(.top, Tokens.Spacing.md)
            .padding(.bottom, Tokens.Spacing.sm)
            .frame(maxWidth: Self.maxContentWidth)
            .frame(maxWidth: .infinity)
            .background {
                Tokens.Color.background.color
                    .ignoresSafeArea()
            }
        }
    }

    @ViewBuilder
    private func actionButton(_ action: PairingAction, isPrimary: Bool) -> some View {
        if isPrimary {
            plainActionButton(action, haptic: .firmPress)
                .buttonStyle(.primary)
        } else {
            plainActionButton(action, haptic: .keyPress)
                .buttonStyle(.secondary)
        }
    }

    private func plainActionButton(_ action: PairingAction, haptic: HapticPattern) -> some View {
        Button {
            HapticEngine.shared.play(haptic)
            perform(action)
        } label: {
            Text(action.title(retestsOnForeground: retestsOnForeground))
        }
        .accessibilityIdentifier("pairing.action.\(action.identifier)")
    }

    @ViewBuilder
    private var troubleshootingSheet: some View {
        if let troubleshooting {
            NavigationStack {
                TroubleshootingView(
                    model: troubleshooting,
                    openSettings: openSettings,
                    onPairAgain: { pairAgainFromTroubleshooting() },
                    onDone: { isShowingTroubleshooting = false }
                )
            }
        }
    }

    // MARK: - State

    private var stage: PairingStage { PairingStage(model.phase) }

    private var barActions: [PairingAction] {
        switch model.phase {
        case .failed(let failure): failure.actions
        case .cancelled: [.tryAgain, .close]
        case .idle, .connecting, .awaitingAcceptance, .enteringCode, .checkingCode, .paired: []
        }
    }

    private var retestsOnForeground: Bool {
        guard case .failed(let failure) = model.phase else { return false }
        return failure.retestsOnForeground
    }
}

// MARK: - Actions

extension PairingView {
    private func perform(_ action: PairingAction) {
        switch action {
        case .tryAgain: model.retry()
        case .pairAgain: model.pairAgain()
        case .troubleshoot: openTroubleshooting()
        case .close: close()
        }
    }

    private func close() {
        model.cancel()
        onClose()
    }

    private func openTroubleshooting() {
        troubleshooting = TroubleshootingModel(context: model.troubleshootingContext, test: troubleshootingTest)
        isShowingTroubleshooting = true
    }

    private func pairAgainFromTroubleshooting() {
        pairsAgainAfterTroubleshooting = true
        isShowingTroubleshooting = false
    }

    /// After the troubleshooting center closes: pair again when the user asked for it there, or
    /// try again at once when one of its checks passed.
    private func troubleshootingDidClose() {
        let isResolved = troubleshooting?.isResolved ?? false
        troubleshooting?.cancel()
        if pairsAgainAfterTroubleshooting {
            pairsAgainAfterTroubleshooting = false
            model.pairAgain()
        } else if isResolved {
            model.retry()
        }
    }

    /// Shows the success state for a moment, then hands over to the remote. The task is cancelled
    /// when the phase changes or the screen goes away.
    private func openRemoteAfterSuccess() async {
        guard model.phase == .paired else { return }
        do {
            try await Task.sleep(for: Self.successPause)
        } catch {
            return
        }
        onPaired()
    }

    /// Haptics and VoiceOver announcements when the screen moves to another step (never on a
    /// countdown tick).
    private func stageDidChange(to stage: PairingStage) {
        switch stage {
        case .accepting:
            PairingVoiceOver.announce(model.brand.acceptTitle)
        case .enteringCode(let attempt):
            if attempt > 1 {
                // The wrong-code toast announces itself.
                HapticEngine.shared.play(.warning)
            } else {
                PairingVoiceOver.announce(L10n.Pairing.Code.title)
            }
        case .checkingCode:
            PairingVoiceOver.announce(L10n.Pairing.Code.checking)
        case .paired:
            HapticEngine.shared.play(.success)
            PairingVoiceOver.announce(L10n.Pairing.Success.title)
        case .failed(let reason):
            HapticEngine.shared.play(reason == .limitedMode ? .warning : .error)
            if case .failed(let failure) = model.phase {
                PairingVoiceOver.announce(failure.title(for: model.brand))
            }
        case .cancelled:
            PairingVoiceOver.announce(L10n.Pairing.Cancelled.title)
        case .idle, .connecting:
            break
        }
    }
}

/// The phase without the countdown, so a tick is not a new step.
private enum PairingStage: Hashable {
    case idle
    case connecting
    case accepting
    case enteringCode(attempt: Int)
    case checkingCode
    case paired
    case failed(PairingFailure.Reason)
    case cancelled

    init(_ phase: PairingPhase) {
        switch phase {
        case .idle: self = .idle
        case .connecting: self = .connecting
        case .awaitingAcceptance: self = .accepting
        case .enteringCode(let request): self = .enteringCode(attempt: request.attempt)
        case .checkingCode: self = .checkingCode
        case .paired: self = .paired
        case .failed(let failure): self = .failed(failure.reason)
        case .cancelled: self = .cancelled
        }
    }
}
