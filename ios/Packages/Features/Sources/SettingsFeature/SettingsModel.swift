import AuthFeature
import BackendClient
import Foundation
import Observation

/// The app version as the about section shows it.
public struct AppVersionInfo: Hashable, Sendable {
    /// `CFBundleShortVersionString`, e.g. `1.0.0`.
    public var version: String
    /// `CFBundleVersion`, e.g. `42`.
    public var build: String

    public init(version: String, build: String) {
        self.version = version
        self.build = build
    }
}

/// Links for help and legal text. A row shows only when its link is configured.
public struct SettingsLinks: Hashable, Sendable {
    public var privacyPolicy: URL?
    public var termsOfUse: URL?
    /// A `mailto:` URL for the support address.
    public var support: URL?

    public init(privacyPolicy: URL? = nil, termsOfUse: URL? = nil, support: URL? = nil) {
        self.privacyPolicy = privacyPolicy
        self.termsOfUse = termsOfUse
        self.support = support
    }

    /// True when at least one link is configured.
    public var hasAny: Bool { privacyPolicy != nil || termsOfUse != nil || support != nil }
}

/// The settings screen: the account (email, sign out, delete account), the app language (the
/// system's per-app language page), help and legal links, and the app version.
///
/// Account actions go through the `SessionModel`, so the whole app sees them. The `is...`
/// properties are settable for alert bindings: setting one to false dismisses that alert.
@MainActor
@Observable
public final class SettingsModel {
    public let appVersion: AppVersionInfo
    public let links: SettingsLinks

    /// The sign-out confirmation is showing.
    public var isConfirmingSignOut = false

    private let session: SessionModel
    private let openLanguageSettings: @MainActor () -> Void

    /// - Parameters:
    ///   - session: the app's session.
    ///   - appVersion: version and build for the about section.
    ///   - links: privacy policy, terms of use and support; rows without a link are hidden.
    ///   - openLanguageSettings: opens the system settings page of this app, where iOS lets the
    ///     user pick the app's language.
    public init(
        session: SessionModel,
        appVersion: AppVersionInfo,
        links: SettingsLinks = SettingsLinks(),
        openLanguageSettings: @escaping @MainActor () -> Void
    ) {
        self.session = session
        self.appVersion = appVersion
        self.links = links
        self.openLanguageSettings = openLanguageSettings
    }

    // MARK: - Account

    /// The account's address; nil while signed out.
    public var email: String? { session.user?.email }

    public var deletion: SessionModel.DeletionState { session.deletion }

    /// The account is being deleted: the screen shows progress and accepts no other action.
    public var isDeleting: Bool { deletion == .deleting }

    /// Asks before signing out (signing in again needs a new emailed code).
    public func requestSignOut() {
        guard session.isSignedIn, !isDeleting else { return }
        isConfirmingSignOut = true
    }

    /// Signs out; the app returns to the sign-in screen.
    public func confirmSignOut() async {
        isConfirmingSignOut = false
        await session.signOut()
    }

    /// Shows the deletion confirmation.
    public func requestAccountDeletion() {
        session.requestAccountDeletion()
    }

    /// The deletion confirmation is showing.
    public var isConfirmingDeletion: Bool {
        get { deletion == .confirming }
        set {
            if newValue {
                session.requestAccountDeletion()
            } else if deletion == .confirming {
                session.cancelAccountDeletion()
            }
        }
    }

    /// Deletes the account on the server and everything on this phone, then signs out.
    public func confirmAccountDeletion() async {
        await session.confirmAccountDeletion()
    }

    /// Why the last deletion failed, while its alert shows.
    public var deletionIssue: AuthIssue? {
        if case .failed(let issue) = deletion {
            return issue
        }
        return nil
    }

    /// The deletion failure alert is showing.
    public var isShowingDeletionError: Bool {
        get { deletionIssue != nil }
        set {
            if !newValue, deletionIssue != nil {
                session.cancelAccountDeletion()
            }
        }
    }

    // MARK: - Language

    /// Opens the system page where the user picks the app's language.
    public func openLanguage() {
        openLanguageSettings()
    }
}
