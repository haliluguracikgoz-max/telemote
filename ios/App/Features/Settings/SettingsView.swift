import DesignSystem
import SettingsFeature
import SwiftUI

/// The settings screen: the subscription (when the app passes a plan source), the account (email,
/// sign out, delete account), the app language, the usage and diagnostics switch and the Apple Ads
/// measurement switch (each when the app passes its store), help and legal links (rows without a
/// configured link are hidden), the App Store review page, the app version and the open-source
/// licenses. Push it inside a navigation stack; pass `onDone` when it is shown as a sheet.
struct SettingsView: View {
    let model: SettingsModel
    var onDone: (() -> Void)?

    var body: some View {
        List {
            if let plan = model.plan {
                SettingsPlanSection(model: model, plan: plan)
            }
            accountSection
            languageSection
            privacySection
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
        .accountActionDialogs(model)
        .onChange(of: model.planMessage) { _, message in
            if let message {
                HapticEngine.shared.play(message.haptic)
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

    /// The privacy switches, each in its own section for its own explanation: usage and diagnostics
    /// (ADR 0004, #25), then Apple Ads measurement (#23). Each shows the choice stored in its store
    /// (for Apple Ads, the storefront's default while none is stored); turning usage and
    /// diagnostics off stops sharing at once.
    @ViewBuilder
    private var privacySection: some View {
        if model.showsUsageSharing {
            Section {
                Toggle(isOn: Bindable(model).isUsageSharingOn) {
                    Text(L10n.Settings.Privacy.usageSharing)
                }
                .accessibilityIdentifier("settings.privacy.usageSharing")
            } header: {
                Text(L10n.Settings.Privacy.header)
            } footer: {
                Text(L10n.Settings.Privacy.usageSharingFooter)
            }
            .listRowBackground(Tokens.Color.surface.color)
        }
        if model.showsMeasurement {
            Section {
                Toggle(isOn: Bindable(model).isMeasurementOn) {
                    Text(L10n.Settings.Privacy.appleAds)
                }
                .accessibilityIdentifier("settings.privacy.appleAds")
            } header: {
                if !model.showsUsageSharing {
                    Text(L10n.Settings.Privacy.header)
                }
            } footer: {
                Text(L10n.Settings.Privacy.appleAdsFooter)
            }
            .listRowBackground(Tokens.Color.surface.color)
        }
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
            if let writeReview = model.writeReviewURL {
                Link(destination: writeReview) {
                    Text(L10n.Settings.About.rate(model.appVersion.name))
                }
                .accessibilityIdentifier("settings.about.rate")
            }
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
            NavigationLink {
                LicensesView()
            } label: {
                Text(L10n.Settings.Licenses.title)
            }
            .accessibilityIdentifier("settings.about.licenses")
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
