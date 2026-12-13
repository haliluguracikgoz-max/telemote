import AuthFeature
import DesignSystem
import SettingsFeature
import SwiftUI

extension View {
    /// The dialogs of Sign out and Delete account: the sign-out confirmation, the deletion
    /// confirmation, the progress while the account is deleted and the deletion failure.
    ///
    /// Attach it to the screen whose buttons call `model.requestSignOut()` and
    /// `model.requestAccountDeletion()`: Settings, and the locked paywall. Attach it to one visible
    /// screen at a time, because the requests are shared state of the session.
    func accountActionDialogs(_ model: SettingsModel) -> some View {
        modifier(AccountActionDialogs(model: model))
    }
}

private struct AccountActionDialogs: ViewModifier {
    @Bindable var model: SettingsModel

    func body(content: Content) -> some View {
        content
            .confirmationDialog(
                Text(L10n.Settings.Account.signOutTitle),
                isPresented: $model.isConfirmingSignOut,
                titleVisibility: .visible
            ) {
                Button(role: .destructive) {
                    Task { await model.confirmSignOut() }
                } label: {
                    Text(L10n.Settings.Account.signOut)
                }
                Button(role: .cancel) {
                    model.isConfirmingSignOut = false
                } label: {
                    Text(L10n.Settings.cancel)
                }
            } message: {
                Text(L10n.Settings.Account.signOutMessage)
            }
            .alert(Text(L10n.Settings.Delete.confirmTitle), isPresented: $model.isConfirmingDeletion) {
                Button(role: .destructive) {
                    Task { await model.confirmAccountDeletion() }
                } label: {
                    Text(L10n.Settings.Account.delete)
                }
                Button(role: .cancel) {
                    model.isConfirmingDeletion = false
                } label: {
                    Text(L10n.Settings.cancel)
                }
            } message: {
                Text(L10n.Settings.Delete.confirmMessage)
            }
            .alert(
                Text(L10n.Settings.Delete.failedTitle),
                isPresented: $model.isShowingDeletionError,
                presenting: model.deletionIssue
            ) { _ in
                Button(role: .cancel) {
                    model.isShowingDeletionError = false
                } label: {
                    Text(L10n.Settings.ok)
                }
            } message: { issue in
                Text(issue.message)
            }
            .overlay {
                if model.isDeleting {
                    LoadingStateView(L10n.Settings.Delete.deleting)
                        .background(.regularMaterial)
                        .accessibilityAddTraits(.isModal)
                        .accessibilityIdentifier("settings.delete.progress")
                }
            }
            .navigationBarBackButtonHidden(model.isDeleting)
            .interactiveDismissDisabled(model.isDeleting)
            .onChange(of: model.deletionIssue) { _, issue in
                if issue != nil {
                    HapticEngine.shared.play(.error)
                }
            }
    }
}
