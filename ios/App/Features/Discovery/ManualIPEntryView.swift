import DesignSystem
import OnboardingFeature
import SwiftUI
import UIKit

/// Manual IP entry, shown as a sheet over the discovery list: the user types the TV's address and
/// the app asks that address which TV it is, so nobody has to pick a brand. A supported TV closes
/// the sheet and pairing starts; a failed check says what is in the way, if this device is, or how to
/// restart a TV that does not respond, and offers help.
struct ManualIPEntryView: View {
    @Bindable var model: ManualEntryModel
    /// Opens the app's page in the Settings app (the local network switch is there).
    let openSettings: @MainActor () -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @FocusState private var isFieldFocused: Bool
    @ScaledMetric(relativeTo: .body) private var fieldHeight: CGFloat = 52

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: Tokens.Spacing.xl) {
                    VStack(alignment: .leading, spacing: Tokens.Spacing.sm) {
                        field
                        if let issue = validationIssue {
                            Label {
                                Text(issue)
                                    .fixedSize(horizontal: false, vertical: true)
                            } icon: {
                                Image(systemName: "exclamationmark.circle.fill")
                                    .accessibilityHidden(true)
                            }
                            .font(Tokens.Typography.footnote.font)
                            .foregroundStyle(Tokens.Color.danger.color)
                            .accessibilityElement(children: .combine)
                            .accessibilityIdentifier("discovery.manual.issue")
                        } else {
                            Text(L10n.Discovery.Manual.footer(ManualHostParser.example))
                                .font(Tokens.Typography.footnote.font)
                                .foregroundStyle(Tokens.Color.textSecondary.color)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    checkStatus
                    Button {
                        submit()
                    } label: {
                        Text(L10n.Discovery.Manual.connect)
                    }
                    .buttonStyle(.primary(isLoading: model.isChecking))
                    .disabled(!model.canSubmit)
                    .accessibilityIdentifier("discovery.manual.connect")
                }
                .padding(Tokens.Spacing.xl)
                .frame(maxWidth: OnboardingLayout.contentWidth, alignment: .leading)
                .frame(maxWidth: .infinity)
            }
            .scrollDismissesKeyboard(.interactively)
            .screenBackground()
            .navigationTitle(Text(L10n.Discovery.Manual.title))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button {
                        dismiss()
                    } label: {
                        Text(L10n.Discovery.Manual.cancel)
                    }
                    .accessibilityIdentifier("discovery.manual.cancel")
                }
            }
        }
        .presentationDetents(dynamicTypeSize.isAccessibilitySize ? [.large] : [.medium, .large])
        .presentationDragIndicator(.visible)
        .onAppear {
            isFieldFocused = true
        }
        .onChange(of: model.visibleStatus) { previous, status in
            switch status {
            case .invalid(let error):
                HapticEngine.shared.play(.error)
                UIAccessibility.post(notification: .announcement, argument: String(localized: error.message))
            case .notResponding:
                // A better explanation for a check that already failed is no new failure.
                if case .notFound = previous { return }
                HapticEngine.shared.play(.error)
            case .notFound, .unreachable, .unsupported:
                HapticEngine.shared.play(.error)
            case .found:
                HapticEngine.shared.play(.success)
            case .editing, .checking:
                break
            }
        }
    }

    private var fieldShape: RoundedRectangle {
        RoundedRectangle(cornerRadius: Tokens.Radius.md, style: .continuous)
    }

    private var field: some View {
        TextField(text: $model.text, prompt: Text(verbatim: ManualHostParser.example)) {
            Text(L10n.Discovery.Manual.fieldLabel)
        }
        .keyboardType(.numbersAndPunctuation)
        .textInputAutocapitalization(.never)
        .autocorrectionDisabled()
        .submitLabel(.go)
        .onSubmit {
            submit()
        }
        .focused($isFieldFocused)
        .font(Tokens.Typography.body.font.monospacedDigit())
        .foregroundStyle(Tokens.Color.textPrimary.color)
        .padding(.horizontal, Tokens.Spacing.lg)
        .frame(minHeight: fieldHeight)
        .background(Tokens.Color.surface.color, in: fieldShape)
        .overlay {
            fieldShape.stroke(
                validationIssue == nil ? Tokens.Color.separator.color : Tokens.Color.danger.color,
                lineWidth: 1
            )
        }
        .disabled(model.isChecking)
        .accessibilityIdentifier("discovery.manual.field")
    }

    /// The check of the typed address: in progress, or what it found.
    @ViewBuilder
    private var checkStatus: some View {
        switch model.visibleStatus {
        case .checking(let address):
            HStack(spacing: Tokens.Spacing.sm) {
                ProgressView()
                    .tint(Tokens.Color.accent.color)
                Text(L10n.Discovery.Manual.checking(address))
                    .fixedSize(horizontal: false, vertical: true)
            }
            .font(Tokens.Typography.callout.font)
            .foregroundStyle(Tokens.Color.textSecondary.color)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("discovery.manual.checking")
        case .found:
            InlineToast(style: .success, message: L10n.Discovery.Manual.found)
                .accessibilityIdentifier("discovery.manual.found")
        case .notFound(let address):
            InlineToast(style: .warning, message: L10n.Discovery.Manual.notFound(address), action: helpAction)
                .accessibilityIdentifier("discovery.manual.notFound")
        case .notResponding(let address, _):
            VStack(alignment: .leading, spacing: Tokens.Spacing.md) {
                InlineToast(
                    style: .warning,
                    message: L10n.Discovery.Manual.notResponding(address),
                    action: helpAction
                )
                .accessibilityIdentifier("discovery.manual.notResponding")
                Card {
                    RestartTVSteps(waitStep: L10n.Discovery.Manual.stepTryAgain)
                }
                .accessibilityIdentifier("discovery.manual.restartSteps")
            }
        case .unreachable(let address, let reason):
            unreachableStatus(address, reason: reason)
        case .unsupported(let address, _):
            InlineToast(style: .warning, message: L10n.Discovery.Manual.unsupported(address), action: helpAction)
                .accessibilityIdentifier("discovery.manual.unsupported")
        case .editing, .invalid:
            EmptyView()
        }
    }

    /// Nothing answered, and this device is why: what is in the way and what to do about it.
    @ViewBuilder
    private func unreachableStatus(_ address: String, reason: UnreachableReason) -> some View {
        switch reason {
        case .localNetworkDenied:
            // Settings is the fix, so its button is in the message, and help comes below.
            VStack(alignment: .leading, spacing: Tokens.Spacing.xs) {
                InlineToast(style: .warning, message: L10n.Discovery.Manual.blocked, action: settingsAction)
                    .accessibilityIdentifier("discovery.manual.blocked")
                OnboardingLinkColumn {
                    Button {
                        getHelp()
                    } label: {
                        Text(L10n.Discovery.Action.help)
                            .multilineTextAlignment(.leading)
                    }
                    .accessibilityIdentifier("discovery.manual.help")
                }
            }
        case .otherNetwork(let deviceAddress):
            InlineToast(
                style: .warning,
                message: L10n.Discovery.Manual.otherNetwork(address, deviceAddress: deviceAddress),
                action: helpAction
            )
            .accessibilityIdentifier("discovery.manual.otherNetwork")
        case .noNetwork:
            InlineToast(style: .warning, message: L10n.Discovery.Manual.noNetwork, action: helpAction)
                .accessibilityIdentifier("discovery.manual.noNetwork")
        }
    }

    private var settingsAction: LabeledAction {
        LabeledAction(L10n.Discovery.Denied.openSettings) {
            HapticEngine.shared.play(.firmPress)
            openSettings()
        }
    }

    private var helpAction: LabeledAction {
        LabeledAction(L10n.Discovery.Action.help) {
            getHelp()
        }
    }

    /// The validation message for what is typed, if any.
    private var validationIssue: LocalizedStringResource? {
        guard case .invalid(let error) = model.visibleStatus else { return nil }
        return error.message
    }

    private func getHelp() {
        HapticEngine.shared.play(.keyPress)
        model.needHelpTapped()
    }

    private func submit() {
        guard model.canSubmit else { return }
        HapticEngine.shared.play(.firmPress)
        model.submit()
    }
}

extension ManualHostError {
    /// What the manual entry screen says about an address it cannot use.
    var message: LocalizedStringResource {
        switch self {
        case .empty, .invalidFormat:
            return L10n.Discovery.Manual.errorFormat(ManualHostParser.example)
        case .notLocal:
            return L10n.Discovery.Manual.errorNotLocal
        case .reserved:
            return L10n.Discovery.Manual.errorReserved
        }
    }
}
