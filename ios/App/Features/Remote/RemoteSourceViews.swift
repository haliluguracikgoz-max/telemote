import DesignSystem
import RemoteCore
import RemoteFeature
import SwiftUI
import UIKit

/// The Source key (#27), beside the power key as on a TV remote. It sends the TV's own Source key
/// and the remote stays as it is (what the TV shows then is up to the TV), or it opens the list of
/// the TV's inputs. It follows the reading direction: a source has no physical direction.
struct RemoteSourceKey: View {
    let model: RemoteScreenModel
    let source: SourceButton
    let keySize: CGFloat

    var body: some View {
        RemoteButton(action: action, shape: .capsule) {
            HStack(spacing: Tokens.Spacing.xs) {
                Image(systemName: RemoteKey.input.systemImage)
                    .accessibilityHidden(true)
                Text(L10n.Remote.Key.source)
            }
            .font(Tokens.Typography.subheadline.font.weight(.semibold))
            .lineLimit(1)
            .padding(.horizontal, Tokens.Spacing.lg)
            .frame(minWidth: keySize * 1.5)
        }
        .fixedSize(horizontal: true, vertical: false)
        .frame(height: keySize)
        .accessibilityHint(Text(source.listsInputs ? L10n.Remote.Source.hintList : L10n.Remote.Source.hintKey))
    }

    private var action: RemoteControlAction {
        RemoteControlAction(
            label: L10n.Remote.Key.source,
            identifier: "remote.source",
            onActivate: { model.activateSourceButton() }
        )
    }
}

/// Shows the list of the TV's inputs as a sheet while the model has one open.
struct RemoteSourceSheet: ViewModifier {
    let model: RemoteScreenModel

    func body(content: Content) -> some View {
        content.sheet(item: presented) { item in
            InputPickerSheet(model: model, presented: item.picker)
        }
    }

    /// The user's swipe down closes the list in the model; the model closes the sheet itself
    /// after a choice or when the TV can no longer be reached.
    private var presented: Binding<PresentedPicker?> {
        Binding(
            get: { model.inputPicker.map { PresentedPicker(picker: $0) } },
            set: { item in
                if item == nil {
                    model.closeSourceList()
                }
            }
        )
    }
}

/// The open list as a sheet item: one sheet, updated in place while the list loads.
private struct PresentedPicker: Identifiable {
    let picker: InputPicker

    var id: Int {
        0
    }
}

/// The TV's inputs, by the names the TV gives them: choosing one switches the TV to it. While the
/// list loads, cannot be loaded or is empty, it says so. A TV with its own Source key also offers
/// to press that key instead.
struct InputPickerSheet: View {
    let model: RemoteScreenModel
    /// The list as last presented: shown while the sheet slides away after a choice.
    let presented: InputPicker

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        let picker = model.inputPicker ?? presented
        NavigationStack {
            List {
                content(picker.content)
                if picker.offersSourceKey {
                    Section {
                        sourceKeyButton
                    }
                }
            }
            .scrollContentBackground(.hidden)
            .screenBackground()
            .accessibilityIdentifier("remote.source.list")
            .navigationTitle(Text(L10n.Remote.Source.title))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button {
                        model.closeSourceList()
                    } label: {
                        Text(L10n.Remote.Source.close)
                    }
                    .accessibilityIdentifier("remote.source.close")
                }
            }
        }
        .presentationDetents(dynamicTypeSize.isAccessibilitySize ? [.large] : [.medium, .large])
        .presentationDragIndicator(.visible)
        .onChange(of: picker.content) { _, content in
            if case .failed(let issue) = content {
                let announcement = Self.explanation(of: issue) ?? L10n.Remote.Source.failed
                UIAccessibility.post(notification: .announcement, argument: String(localized: announcement))
            }
        }
    }

    @ViewBuilder
    private func content(_ content: InputPicker.Content) -> some View {
        switch content {
        case .loading:
            LoadingStateView(L10n.Remote.Source.loading)
                .frame(maxWidth: .infinity)
                .padding(.vertical, Tokens.Spacing.lg)
                .listRowBackground(Color.clear)
                .accessibilityIdentifier("remote.source.loading")
        case .inputs(let inputs):
            if inputs.isEmpty {
                unavailable(title: L10n.Remote.Source.empty, message: nil)
            } else {
                Section {
                    ForEach(inputs) { input in
                        inputButton(input)
                    }
                }
            }
        case .failed(let issue):
            unavailable(title: L10n.Remote.Source.failed, message: Self.explanation(of: issue))
        }
    }

    /// What the list says under "Couldn't Get the Sources": the issue's message, except when the TV
    /// refused, whose message speaks of a button the TV does not support.
    private static func explanation(of issue: RemoteIssue) -> LocalizedStringResource? {
        issue == .unsupported ? nil : issue.message
    }

    /// An input, with a checkmark (and VoiceOver's "selected") when the TV shows it now.
    private func inputButton(_ input: TVInput) -> some View {
        let isCurrent = model.isCurrent(input)
        return Button {
            HapticEngine.shared.play(.selection)
            model.chooseInput(input)
        } label: {
            HStack(spacing: Tokens.Spacing.md) {
                // The TV's own name for the input, such as "HDMI 1" or "PlayStation": TV data.
                Text(verbatim: input.name)
                    .foregroundStyle(Tokens.Color.textPrimary.color)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if isCurrent {
                    Image(systemName: "checkmark")
                        .font(Tokens.Typography.body.font.weight(.semibold))
                        .foregroundStyle(Tokens.Color.accent.color)
                        .accessibilityHidden(true)
                }
            }
            .contentShape(Rectangle())
        }
        .accessibilityAddTraits(isCurrent ? .isSelected : [])
        .accessibilityHint(Text(L10n.Remote.Source.inputHint))
        .accessibilityIdentifier("remote.source.input.\(input.id)")
    }

    /// Presses the TV's own Source key; what the TV shows then is up to the TV.
    private var sourceKeyButton: some View {
        Button {
            HapticEngine.shared.play(.keyPress)
            model.useTVSourceKey()
        } label: {
            Label {
                Text(L10n.Remote.Source.tvKey)
                    .foregroundStyle(Tokens.Color.textPrimary.color)
            } icon: {
                Image(systemName: "tv")
                    .accessibilityHidden(true)
            }
        }
        .accessibilityIdentifier("remote.source.menu")
    }

    /// Why there is nothing to choose, with Try Again.
    private func unavailable(title: LocalizedStringResource, message: LocalizedStringResource?) -> some View {
        VStack(spacing: Tokens.Spacing.md) {
            Text(title)
                .font(Tokens.Typography.headline.font)
                .foregroundStyle(Tokens.Color.textPrimary.color)
                .accessibilityAddTraits(.isHeader)
            if let message {
                Text(message)
                    .font(Tokens.Typography.subheadline.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
            }
            Button {
                HapticEngine.shared.play(.keyPress)
                model.reloadInputs()
            } label: {
                Text(L10n.Remote.Source.retry)
            }
            .buttonStyle(.secondary)
            .accessibilityIdentifier("remote.source.retry")
        }
        .multilineTextAlignment(.center)
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity)
        .padding(.vertical, Tokens.Spacing.lg)
        .listRowBackground(Color.clear)
    }
}
