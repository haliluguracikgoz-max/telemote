import AuthFeature
import DesignSystem
import SwiftUI

/// The second sign-in step: the user types (or autofills) the emailed code. A complete code is
/// verified at once; the screen also offers a new code after the cooldown and a way back to fix
/// the address. The field is focused without a tap, so the keyboard and the code's autofill come
/// up at once, and it stays editable while a code is checked, so the keyboard stays up.
struct CodeEntryView: View {
    @Bindable var model: SignInModel

    /// The field's own text, synced with `model.code` so filtered input never stays on screen.
    @State private var fieldText = ""
    @FocusState private var isFieldFocused: Bool
    @Environment(\.scenePhase) private var scenePhase
    /// The digit boxes' height; the field under them gets the same height.
    @ScaledMetric(relativeTo: .title) private var boxHeight: CGFloat = 56

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Tokens.Spacing.xl) {
                header
                VStack(alignment: .leading, spacing: Tokens.Spacing.sm) {
                    codeField
                    status
                }
                submitButton
                // The tertiary style pads its titles by `sm` on each side and centers their wrapped
                // lines. Let that padding reach into the margin and keep the lines on the leading edge:
                // the titles line up with the text above (the right edge in Arabic), while the touch
                // area and the press state stay the style's own.
                VStack(alignment: .leading, spacing: Tokens.Spacing.xs) {
                    resendButton
                    Button {
                        model.changeEmail()
                    } label: {
                        Text(L10n.Auth.Code.changeEmail)
                            .multilineTextAlignment(.leading)
                    }
                    .buttonStyle(.tertiary)
                    .disabled(model.isVerifying)
                    .accessibilityIdentifier("auth.code.changeEmail")
                }
                .padding(.horizontal, -Tokens.Spacing.sm)
                Text(L10n.Auth.Code.spamHint)
                    .font(Tokens.Typography.footnote.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(Tokens.Spacing.xl)
            .frame(maxWidth: 560, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
        .screenBackground()
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            fieldText = model.code
            isFieldFocused = true
        }
        // A focus set while the screen is still being pushed does not always take: the screen then
        // opened without the keyboard. So the focus is checked again once the push has settled, and
        // each time the app comes back to the front.
        .task(id: scenePhase) {
            guard scenePhase == .active else { return }
            await keepFieldFocused()
        }
        .onChange(of: fieldText) { _, text in
            model.code = text
            if model.code != text {
                fieldText = model.code
            }
        }
        .onChange(of: model.code) { _, code in
            if fieldText != code {
                fieldText = code
            }
        }
        .onChange(of: model.isCodeComplete) { _, isComplete in
            if isComplete {
                submit()
            }
        }
        .onChange(of: model.codeIssue) { _, issue in
            guard let issue else { return }
            issue.announce()
            isFieldFocused = true
        }
    }

    /// The headline, then the sentence and the address the code went to. The address has a line of
    /// its own, shown as typed (`Text(verbatim:)`: no link, no hyphen inside it at large text sizes)
    /// and shortened in the middle when it does not fit, as Settings shows it. VoiceOver reads the
    /// sentence and the whole address as one element.
    private var header: some View {
        VStack(alignment: .leading, spacing: Tokens.Spacing.sm) {
            Text(L10n.Auth.Code.title)
                .font(Tokens.Typography.title.font)
                .foregroundStyle(Tokens.Color.textPrimary.color)
                .accessibilityAddTraits(.isHeader)
            VStack(alignment: .leading, spacing: Tokens.Spacing.xs) {
                Text(L10n.Auth.Code.subtitle(model.codeLength))
                    .font(Tokens.Typography.body.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
                    .fixedSize(horizontal: false, vertical: true)
                Text(verbatim: model.sentToEmail)
                    .font(Tokens.Typography.body.font.weight(.semibold))
                    .foregroundStyle(Tokens.Color.textPrimary.color)
                    .lineLimit(1)
                    .truncationMode(.middle)
            }
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("auth.code.sentTo")
        }
    }

    /// One text field for typing, pasting and autofill (invisible text, no caret), drawn over by
    /// one box per digit. The digits keep their left-to-right order in every language.
    private var codeField: some View {
        ZStack {
            TextField(text: $fieldText, prompt: Text(verbatim: "")) {
                Text(L10n.Auth.Code.fieldLabel)
            }
            .textContentType(.oneTimeCode)
            .keyboardType(.numberPad)
            .focused($isFieldFocused)
            .foregroundStyle(.clear)
            .tint(.clear)
            .frame(maxWidth: .infinity, minHeight: boxHeight)
            .accessibilityIdentifier("auth.code.field")
            HStack(spacing: Tokens.Spacing.sm) {
                ForEach(0..<model.codeLength, id: \.self) { index in
                    DigitBox(
                        digit: digit(at: index),
                        isCurrent: isFieldFocused && index == min(model.code.count, model.codeLength - 1),
                        hasIssue: model.codeIssue != nil,
                        height: boxHeight
                    )
                }
            }
            .allowsHitTesting(false)
            .accessibilityHidden(true)
        }
        .physicalDirection()
    }

    @ViewBuilder
    private var status: some View {
        if let issue = model.codeIssue {
            AuthIssueText(issue: issue)
                .accessibilityIdentifier("auth.code.issue")
        } else if model.didResendCode {
            Label {
                Text(L10n.Auth.Code.resent)
            } icon: {
                Image(systemName: "checkmark.circle.fill")
                    .accessibilityHidden(true)
            }
            .font(Tokens.Typography.footnote.font)
            .foregroundStyle(Tokens.Color.success.color)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("auth.code.resent")
        }
    }

    private var submitButton: some View {
        Button(action: submit) {
            Text(model.isVerifying ? L10n.Auth.Code.verifying : L10n.Auth.Code.submit)
        }
        .buttonStyle(.primary(isLoading: model.isVerifying))
        .disabled(!model.canSubmitCode)
        .accessibilityIdentifier("auth.code.submit")
    }

    /// "Resend code", counting down while the server's cooldown runs.
    private var resendButton: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            let remaining = model.resendCooldown(at: context.date)
            Button(action: resend) {
                if remaining > 0 {
                    Text(L10n.Auth.Code.resendCountdown(Self.countdown(seconds: remaining)))
                        .multilineTextAlignment(.leading)
                } else {
                    Text(L10n.Auth.Code.resend)
                        .multilineTextAlignment(.leading)
                }
            }
            .buttonStyle(.tertiary)
            .disabled(!model.canResendCode(at: context.date))
            .accessibilityIdentifier("auth.code.resend")
        }
    }

    /// Focuses the field again whenever it has no focus, every quarter second for three seconds, for
    /// as long as this step shows (going back to the email step leaves the focus to that screen).
    private func keepFieldFocused() async {
        for _ in 0..<12 {
            try? await Task.sleep(for: .milliseconds(250))
            guard !Task.isCancelled, model.isShowingCodeStep else { return }
            if !isFieldFocused {
                isFieldFocused = true
            }
        }
    }

    private func digit(at index: Int) -> String? {
        let digits = Array(model.code)
        return digits.indices.contains(index) ? String(digits[index]) : nil
    }

    private func submit() {
        guard model.canSubmitCode else { return }
        Task {
            await model.submitCode()
        }
    }

    private func resend() {
        Task {
            await model.resendCode()
        }
    }

    /// Minutes and seconds, such as "0:42".
    private static func countdown(seconds: Int) -> String {
        Duration.seconds(seconds).formatted(.time(pattern: .minuteSecond))
    }
}

/// One digit of the code.
private struct DigitBox: View {
    let digit: String?
    let isCurrent: Bool
    let hasIssue: Bool
    let height: CGFloat

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Tokens.Radius.md, style: .continuous)
        Text(verbatim: digit ?? "")
            .font(Tokens.Typography.title.font.monospacedDigit())
            .foregroundStyle(Tokens.Color.textPrimary.color)
            .minimumScaleFactor(0.5)
            .frame(maxWidth: .infinity, minHeight: height)
            .background(Tokens.Color.surface.color, in: shape)
            .overlay {
                shape.stroke(borderColor, lineWidth: isCurrent ? 2 : 1)
            }
    }

    private var borderColor: Color {
        if hasIssue {
            return Tokens.Color.danger.color
        }
        return isCurrent ? Tokens.Color.accent.color : Tokens.Color.separator.color
    }
}
