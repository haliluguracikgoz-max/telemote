import AuthFeature
import DesignSystem
import Entitlements
import SwiftUI

/// The first sign-in step: the user types an email address and asks for a code. Under the button,
/// the free-window notice (ADR 0002) says how long access is free after the first sign-in and what
/// the yearly subscription costs after that.
struct EmailEntryView: View {
    @Bindable var model: SignInModel
    /// The free window's length in hours, for the notice; 0 hides it.
    let freeWindowHours: Int
    /// The store, for the yearly price in the notice; nil hides the notice.
    var purchases: (any PurchaseProviding)?

    @FocusState private var isFieldFocused: Bool
    @ScaledMetric(relativeTo: .body) private var fieldHeight: CGFloat = 52

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Tokens.Spacing.xl) {
                if let notice = model.notice {
                    InlineToast(style: .info, message: notice.message)
                        .accessibilityIdentifier("auth.email.notice")
                }
                Text(L10n.Auth.Email.subtitle)
                    .font(Tokens.Typography.body.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
                    .fixedSize(horizontal: false, vertical: true)
                field
                sendButton
                if let purchases {
                    FreeWindowNotice(hours: freeWindowHours, purchases: purchases)
                }
                Text(L10n.Auth.Email.privacyNote)
                    .font(Tokens.Typography.footnote.font)
                    .foregroundStyle(Tokens.Color.textSecondary.color)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(Tokens.Spacing.xl)
            .frame(maxWidth: 560, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .screenBackground()
        .navigationTitle(Text(L10n.Auth.Email.title))
        .onAppear {
            isFieldFocused = true
        }
        .onChange(of: model.emailIssue) { _, issue in
            guard let issue else { return }
            issue.announce()
            isFieldFocused = true
        }
    }

    private var field: some View {
        let shape = RoundedRectangle(cornerRadius: Tokens.Radius.md, style: .continuous)
        return VStack(alignment: .leading, spacing: Tokens.Spacing.sm) {
            TextField(text: $model.email, prompt: Text(L10n.Auth.Email.fieldLabel)) {
                Text(L10n.Auth.Email.fieldLabel)
            }
            .textContentType(.emailAddress)
            .keyboardType(.emailAddress)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .submitLabel(.send)
            .onSubmit(submit)
            .focused($isFieldFocused)
            .font(Tokens.Typography.body.font)
            .foregroundStyle(Tokens.Color.textPrimary.color)
            .padding(.horizontal, Tokens.Spacing.lg)
            .frame(minHeight: fieldHeight)
            .background(Tokens.Color.surface.color, in: shape)
            .overlay {
                shape.stroke(
                    model.emailIssue == nil ? Tokens.Color.separator.color : Tokens.Color.danger.color,
                    lineWidth: 1
                )
            }
            .disabled(model.isSendingCode)
            .accessibilityIdentifier("auth.email.field")
            if let issue = model.emailIssue {
                AuthIssueText(issue: issue)
                    .accessibilityIdentifier("auth.email.issue")
            }
        }
    }

    private var sendButton: some View {
        Button(action: submit) {
            Text(model.isSendingCode ? L10n.Auth.Email.sending : L10n.Auth.Email.sendCode)
        }
        .buttonStyle(.primary(isLoading: model.isSendingCode))
        .disabled(!model.canSubmitEmail)
        .accessibilityIdentifier("auth.email.send")
    }

    private func submit() {
        guard model.canSubmitEmail else { return }
        Task {
            await model.submitEmail()
        }
    }
}
