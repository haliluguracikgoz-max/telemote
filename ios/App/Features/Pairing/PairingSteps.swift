import DesignSystem
import PairingFeature
import RemoteCore
import SwiftUI
import UIKit

/// The title and explanation of a pairing step, centered under the illustration.
struct PairingHeader: View {
    let title: LocalizedStringResource
    let message: LocalizedStringResource

    var body: some View {
        VStack(spacing: Tokens.Spacing.sm) {
            Text(title)
                .font(Tokens.Typography.title.font)
                .foregroundStyle(Tokens.Color.textPrimary.color)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("pairing.title")
            Text(message)
                .font(Tokens.Typography.body.font)
                .foregroundStyle(Tokens.Color.textSecondary.color)
                .accessibilityIdentifier("pairing.message")
        }
        .multilineTextAlignment(.center)
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity)
    }
}

/// The time left to answer the prompt on the TV: a ring that empties and the seconds left. When
/// the countdown is over the TV may still answer for a moment, so the screen says it still waits.
struct PairingCountdownView: View {
    private let countdown: AcceptanceCountdown

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ScaledMetric(relativeTo: .title2) private var diameter: CGFloat = 96

    init(countdown: AcceptanceCountdown) {
        self.countdown = countdown
    }

    var body: some View {
        if countdown.hasEnded {
            HStack(spacing: Tokens.Spacing.sm) {
                ProgressView()
                    .tint(Tokens.Color.accent.color)
                Text(L10n.Pairing.Accept.stillWaiting)
                    .font(Tokens.Typography.callout.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("pairing.countdown.ended")
        } else {
            VStack(spacing: Tokens.Spacing.sm) {
                ring
                Text(L10n.Pairing.Accept.secondsLeft(countdown.secondsRemaining))
                    .font(Tokens.Typography.footnote.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
                    .accessibilityHidden(true)
            }
        }
    }

    /// Time runs clockwise in every language, so the ring keeps its direction in Arabic.
    @ViewBuilder
    private var ring: some View {
        let lineWidth = diameter / 14
        ZStack {
            Circle()
                .stroke(Tokens.Color.separator.color, lineWidth: lineWidth)
            Circle()
                .trim(from: 0, to: countdown.fractionRemaining)
                .stroke(Tokens.Color.accent.color, style: StrokeStyle(lineWidth: lineWidth, lineCap: .round))
                .rotationEffect(.degrees(-90))
            Text(countdown.secondsRemaining, format: .number)
                .font(Tokens.Typography.title2.font.monospacedDigit())
                .foregroundStyle(Tokens.Color.textPrimary.color)
                .contentTransition(.numericText(countsDown: true))
        }
        .frame(width: diameter, height: diameter)
        .animation(reduceMotion ? nil : .linear(duration: 1), value: countdown.secondsRemaining)
        .physicalDirection()
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(L10n.Pairing.Accept.countdownLabel))
        .accessibilityValue(Text(L10n.Pairing.Accept.secondsLeft(countdown.secondsRemaining)))
        .accessibilityAddTraits(.updatesFrequently)
        .accessibilityIdentifier("pairing.countdown")
    }
}

/// The code the TV shows, typed into one hidden text field (typing, pasting, dictation) and drawn
/// as one box per character; a complete code is sent at once. Digits from any script and
/// lower-case letters become the TV's form as they are typed. The boxes keep the TV's
/// left-to-right order in every language.
struct PairingCodeField: View {
    private let model: PairingModel

    /// The field's own text, kept equal to the model's canonical characters so rejected input
    /// never stays in the field.
    @State private var fieldText = ""
    @FocusState private var isFocused: Bool

    init(model: PairingModel) {
        self.model = model
    }

    var body: some View {
        VStack(spacing: Tokens.Spacing.md) {
            Button {
                isFocused = true
            } label: {
                PairingCodeBoxes(
                    characters: characters,
                    length: format?.length ?? 0,
                    currentIndex: isFocused ? characters.count : nil,
                    hasIssue: hasRejectedInput
                )
            }
            .buttonStyle(.plain)
            .accessibilityHidden(true)
            .overlay {
                textField
            }
            .physicalDirection()
            hint
        }
        .onAppear {
            fieldText = characters
            isFocused = true
        }
        .onChange(of: fieldText) { _, text in
            guard text != characters else { return }
            model.updateCode(text)
            if characters != text {
                fieldText = characters
            }
        }
        .onChange(of: characters) { _, newCharacters in
            if fieldText != newCharacters {
                fieldText = newCharacters
            }
        }
        .onChange(of: hasRejectedInput) { _, isRejected in
            if isRejected {
                HapticEngine.shared.play(.warning)
                PairingVoiceOver.announce(invalidInputHint)
            }
        }
    }

    /// Invisible text and caret: the boxes underneath show the code.
    private var textField: some View {
        TextField(text: $fieldText, prompt: Text(verbatim: "")) {
            Text(L10n.Pairing.Code.fieldLabel)
        }
        .keyboardType(isDigitsOnly ? .numberPad : .asciiCapable)
        .textInputAutocapitalization(.characters)
        .autocorrectionDisabled()
        .focused($isFocused)
        .foregroundStyle(.clear)
        .tint(.clear)
        .accessibilityIdentifier("pairing.code.field")
    }

    @ViewBuilder
    private var hint: some View {
        if hasRejectedInput {
            Label {
                Text(invalidInputHint)
                    .fixedSize(horizontal: false, vertical: true)
            } icon: {
                Image(systemName: "exclamationmark.circle.fill")
                    .accessibilityHidden(true)
            }
            .font(Tokens.Typography.footnote.font)
            .foregroundStyle(Tokens.Color.warning.color)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("pairing.code.hint")
        } else {
            Text(L10n.Pairing.Code.remaining(remainingCount))
                .font(Tokens.Typography.footnote.font)
                .foregroundStyle(Tokens.Color.textSecondary.color)
                .accessibilityIdentifier("pairing.code.remaining")
        }
    }

    private var format: CodeFormat? { model.codeEntry?.format }
    private var characters: String { model.codeEntry?.characters ?? "" }
    private var hasRejectedInput: Bool { model.codeEntry?.hasRejectedInput ?? false }
    private var remainingCount: Int { model.codeEntry?.remainingCount ?? 0 }
    private var isDigitsOnly: Bool { format?.alphabet == .digits }

    private var invalidInputHint: LocalizedStringResource {
        isDigitsOnly ? L10n.Pairing.Code.invalidDigits : L10n.Pairing.Code.invalidHex
    }
}

/// The sent code while the TV checks it.
struct PairingCodeCheckingView: View {
    let characters: String
    let length: Int

    var body: some View {
        VStack(spacing: Tokens.Spacing.md) {
            PairingCodeBoxes(characters: characters, length: length, currentIndex: nil, hasIssue: false)
                .physicalDirection()
                .accessibilityHidden(true)
            HStack(spacing: Tokens.Spacing.sm) {
                ProgressView()
                    .tint(Tokens.Color.accent.color)
                Text(L10n.Pairing.Code.checking)
                    .font(Tokens.Typography.callout.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
            }
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("pairing.code.checking")
        }
    }
}

/// One box per code character, the next one highlighted while the field has focus.
struct PairingCodeBoxes: View {
    private let symbols: [Character]
    private let length: Int
    private let currentIndex: Int?
    private let hasIssue: Bool

    @ScaledMetric(relativeTo: .title) private var height: CGFloat = 56

    init(characters: String, length: Int, currentIndex: Int?, hasIssue: Bool) {
        symbols = Array(characters)
        self.length = length
        self.currentIndex = currentIndex
        self.hasIssue = hasIssue
    }

    var body: some View {
        HStack(spacing: Tokens.Spacing.sm) {
            ForEach(0..<length, id: \.self) { index in
                box(at: index)
            }
        }
    }

    @ViewBuilder
    private func box(at index: Int) -> some View {
        let shape = RoundedRectangle(cornerRadius: Tokens.Radius.md, style: .continuous)
        let symbol = symbols.indices.contains(index) ? String(symbols[index]) : ""
        let isCurrent = index == currentIndex
        Text(verbatim: symbol)
            .font(Tokens.Typography.title.font.monospaced())
            .foregroundStyle(Tokens.Color.textPrimary.color)
            .lineLimit(1)
            .minimumScaleFactor(0.5)
            .frame(maxWidth: .infinity, minHeight: height)
            .background(Tokens.Color.surface.color, in: shape)
            .overlay {
                shape.strokeBorder(borderColor(isCurrent: isCurrent), lineWidth: isCurrent ? 2 : 1)
            }
    }

    private func borderColor(isCurrent: Bool) -> Color {
        if hasIssue {
            return Tokens.Color.warning.color
        }
        return isCurrent ? Tokens.Color.accent.color : Tokens.Color.separator.color
    }
}

/// Spoken updates for VoiceOver when the pairing or troubleshooting screen changes on its own.
enum PairingVoiceOver {
    @MainActor
    static func announce(_ message: LocalizedStringResource) {
        UIAccessibility.post(notification: .announcement, argument: String(localized: message))
    }
}
