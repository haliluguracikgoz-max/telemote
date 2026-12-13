import AuthFeature
import BackendClient
import Foundation
import Observation

/// The app's name and version as the about section shows them.
public struct AppVersionInfo: Hashable, Sendable {
    /// The name under the Home Screen icon, e.g. `Telemote`, for the "Rate <app>" row. Empty hides
    /// that row.
    public var name: String
    /// `CFBundleShortVersionString`, e.g. `1.0.0`.
    public var version: String
    /// `CFBundleVersion`, e.g. `42`.
    public var build: String

    public init(name: String = "", version: String, build: String) {
        self.name = name
        self.version = version
        self.build = build
    }
}

/// Links for help and legal text, and the App Store review page. A row shows only when its link
/// is configured.
public struct SettingsLinks: Hashable, Sendable {
    public var privacyPolicy: URL?
    public var termsOfUse: URL?
    /// A `mailto:` URL for the support address.
    public var support: URL?
    /// The App Store page where the user rates and reviews the app
    /// (`https://apps.apple.com/app/id<id>?action=write-review`), for the about section's
    /// "Rate <app>" row.
    public var writeReview: URL?

    public init(
        privacyPolicy: URL? = nil,
        termsOfUse: URL? = nil,
        support: URL? = nil,
        writeReview: URL? = nil
    ) {
        self.privacyPolicy = privacyPolicy
        self.termsOfUse = termsOfUse
        self.support = support
        self.writeReview = writeReview
    }

    /// True when at least one help or legal link is configured. The review page is not one: its
    /// row is in the about section.
    public var hasAny: Bool { privacyPolicy != nil || termsOfUse != nil || support != nil }
}

/// The settings screen: the plan (ADR 0002: free window, subscription or locked, with Subscribe,
/// Restore purchases and Manage subscription), the account (email, sign out, delete account), the
/// app language (the system's per-app language page), the usage and diagnostics switch and the
/// Apple Ads measurement switch, help and legal links, the App Store review page, and the app
/// version.
///
/// Account actions go through the `SessionModel`, so the whole app sees them. The `is...`
/// properties are settable for alert bindings: setting one to false dismisses that alert. The
/// locked paywall reuses the same model for its Sign out and Delete account buttons.
@MainActor
@Observable
public final class SettingsModel {
    public let appVersion: AppVersionInfo
    public let links: SettingsLinks

    /// The sign-out confirmation is showing.
    public var isConfirmingSignOut = false
    /// Restore purchases is running.
    public internal(set) var isRestoring = false
    /// The outcome of the last store action, shown until dismissed or the next action starts.
    public internal(set) var planMessage: PlanMessage?

    /// The access service, for the plan section; nil hides the section.
    let planSource: (any PlanStatusSource)?
    /// Subscribe, Restore purchases and Manage subscription; nil hides them.
    let subscription: SubscriptionActions?
    /// The usage and diagnostics switch; nil hides it.
    let usageSharing: UsageSharingSetting?
    /// Counts the usage and diagnostics switch changes made on this screen, as
    /// `measurementChanges` does for the other switch.
    private var usageSharingChanges = 0
    /// The Apple Ads measurement switch; nil hides it.
    let measurement: MeasurementSetting?
    /// Counts the switch changes made on this screen, so that SwiftUI reads `isMeasurementOn`
    /// again. The value itself always comes from the shared store.
    private var measurementChanges = 0
    private let session: SessionModel
    private let openLanguageSettings: @MainActor () -> Void

    /// - Parameters:
    ///   - session: the app's session.
    ///   - appVersion: name, version and build for the about section.
    ///   - links: privacy policy, terms of use, support and the App Store review page; rows
    ///     without a link are hidden.
    ///   - plan: the access service (`AccessService`), for the plan section; nil hides it.
    ///   - subscription: the store actions of the plan section; nil hides them.
    ///   - usageSharing: the usage and diagnostics switch, backed by the app's consent store that
    ///     onboarding's consent step writes; nil hides it.
    ///   - measurement: the Apple Ads measurement switch, backed by the choice store that
    ///     onboarding's consent step writes; nil hides it.
    ///   - openLanguageSettings: opens the system settings page of this app, where iOS lets the
    ///     user pick the app's language.
    public init(
        session: SessionModel,
        appVersion: AppVersionInfo,
        links: SettingsLinks = SettingsLinks(),
        plan: (any PlanStatusSource)? = nil,
        subscription: SubscriptionActions? = nil,
        usageSharing: UsageSharingSetting? = nil,
        measurement: MeasurementSetting? = nil,
        openLanguageSettings: @escaping @MainActor () -> Void
    ) {
        self.session = session
        self.appVersion = appVersion
        self.links = links
        self.planSource = plan
        self.subscription = subscription
        self.usageSharing = usageSharing
        self.measurement = measurement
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

    // MARK: - Privacy

    /// The usage and diagnostics switch shows.
    public var showsUsageSharing: Bool { usageSharing != nil }

    /// Usage events and diagnostics are shared: the switch's binding. It is read from the app's
    /// consent store each time, so it always matches the answer to onboarding's consent step.
    /// Setting it stores the choice; turning it off stops sharing before the setter returns. False
    /// while the switch is hidden.
    public var isUsageSharingOn: Bool {
        get {
            _ = usageSharingChanges
            return usageSharing?.isOn() ?? false
        }
        set {
            guard let usageSharing, newValue != usageSharing.isOn() else { return }
            usageSharing.record(newValue)
            usageSharingChanges += 1
        }
    }

    /// The Apple Ads measurement switch shows.
    public var showsMeasurement: Bool { measurement != nil }

    /// Apple Ads measurement is on: the switch's binding. It is read from the shared choice store
    /// each time, so it always matches what onboarding's consent step stored. Setting it stores the
    /// choice: on is granted, off is declined. False while the switch is hidden.
    public var isMeasurementOn: Bool {
        get {
            _ = measurementChanges
            return measurement?.isOn() ?? false
        }
        set {
            guard let measurement, newValue != measurement.isOn() else { return }
            measurement.record(newValue)
            measurementChanges += 1
        }
    }

    // MARK: - About

    /// The App Store review page, for the "Rate <app>" row. nil hides the row: the build has no
    /// App Store id, or there is no app name for the row's text.
    public var writeReviewURL: URL? {
        appVersion.name.isEmpty ? nil : links.writeReview
    }
}
