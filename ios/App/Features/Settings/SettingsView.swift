import AuthFeature
import DesignSystem
import SettingsFeature
import SwiftUI

/// The settings screen: account (email, sign out, delete account), the app language, help and
/// legal links (rows without a configured link are hidden) and the app version. Push it inside a
/// navigation stack; pass `onDone` when it is shown as a sheet.
struct SettingsView: View {
    @Bindable var model: SettingsModel
    var onDone: (() -> Void)?

    var body: some View {
        List {
            accountSection
            languageSection
            if model.links.hasAny {
                helpSection
            }
            aboutSection
        }
        .scrollContentBackground(.hidden)
        .screenBackground()
        .navigationTitle(Text(L10n.Settings.title))
        .toolbar {
            if let onDone {
                ToolbarItem(placement: .confirmationAction) {
                    Button(action: onDone) {
                        Text(L10n.Settings.done)
                    }
                    .disabled(model.isDeleting)
                    .accessibilityIdentifier("settings.toolbar.done")
                }
            }
        }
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

    // MARK: - Sections

    private var accountSection: some View {
        Section {
            if let email = model.email {
                LabeledContent {
                    Text(verbatim: email)
                        .lineLimit(1)
                        .truncationMode(.middle)
                        .textSelection(.enabled)
                } label: {
                    Text(L10n.Settings.Account.email)
                }
                .accessibilityIdentifier("settings.account.email")
            }
            Button {
                model.requestSignOut()
            } label: {
                Text(L10n.Settings.Account.signOut)
            }
            .accessibilityIdentifier("settings.account.signOut")
            Button(role: .destructive) {
                model.requestAccountDeletion()
            } label: {
                Text(L10n.Settings.Account.delete)
            }
            .accessibilityIdentifier("settings.account.delete")
        } header: {
            Text(L10n.Settings.Account.header)
        } footer: {
            Text(L10n.Settings.Account.deleteFooter)
        }
        .listRowBackground(Tokens.Color.surface.color)
    }

    private var languageSection: some View {
        Section {
            Button {
                model.openLanguage()
            } label: {
                LabeledContent {
                    HStack(spacing: Tokens.Spacing.xs) {
                        Text(verbatim: Self.currentLanguageName)
                        Image(systemName: "arrow.up.forward.app")
                            .accessibilityHidden(true)
                    }
                    .foregroundStyle(Tokens.Color.textSecondary.color)
                } label: {
                    Text(L10n.Settings.Language.row)
                        .foregroundStyle(Tokens.Color.textPrimary.color)
                }
            }
            .accessibilityHint(Text(L10n.Settings.Language.hint))
            .accessibilityIdentifier("settings.language.row")
        } header: {
            Text(L10n.Settings.Language.header)
        } footer: {
            Text(L10n.Settings.Language.footer)
        }
        .listRowBackground(Tokens.Color.surface.color)
    }

    private var helpSection: some View {
        Section {
            if let support = model.links.support {
                Link(destination: support) {
                    Text(L10n.Settings.Help.support)
                }
                .accessibilityIdentifier("settings.help.support")
            }
            if let privacyPolicy = model.links.privacyPolicy {
                Link(destination: privacyPolicy) {
                    Text(L10n.Settings.Help.privacy)
                }
                .accessibilityIdentifier("settings.help.privacy")
            }
            if let termsOfUse = model.links.termsOfUse {
                Link(destination: termsOfUse) {
                    Text(L10n.Settings.Help.terms)
                }
                .accessibilityIdentifier("settings.help.terms")
            }
        } header: {
            Text(L10n.Settings.Help.header)
        }
        .listRowBackground(Tokens.Color.surface.color)
    }

    private var aboutSection: some View {
        Section {
            LabeledContent {
                Text(verbatim: model.appVersion.version)
            } label: {
                Text(L10n.Settings.About.version)
            }
            .accessibilityIdentifier("settings.about.version")
            LabeledContent {
                Text(verbatim: model.appVersion.build)
            } label: {
                Text(L10n.Settings.About.build)
            }
            .accessibilityIdentifier("settings.about.build")
        } header: {
            Text(L10n.Settings.About.header)
        }
        .listRowBackground(Tokens.Color.surface.color)
    }

    /// The app's language, named in that language ("Türkçe", "Français").
    private static var currentLanguageName: String {
        let code = Bundle.main.preferredLocalizations.first ?? "en"
        let locale = Locale(identifier: code)
        return (locale.localizedString(forLanguageCode: code) ?? code).capitalized(with: locale)
    }
}
