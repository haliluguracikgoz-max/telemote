import AuthFeature
import DesignSystem
import SwiftUI
import UIKit

extension AuthIssue {
    /// The text the sign-in and account screens show for this issue.
    var message: LocalizedStringResource {
        switch self {
        case .invalidEmail:
            return L10n.Auth.Issue.invalidEmail
        case .invalidCode(let attemptsRemaining):
            guard let attemptsRemaining, attemptsRemaining > 0 else { return L10n.Auth.Issue.invalidCode }
            return L10n.Auth.Issue.invalidCodeAttempts(attemptsRemaining)
        case .codeExpired:
            return L10n.Auth.Issue.codeExpired
        case .tooManyAttempts:
            return L10n.Auth.Issue.tooManyAttempts
        case .rateLimited(let retryAfterSeconds):
            return L10n.Auth.Issue.rateLimited(Self.waitText(seconds: retryAfterSeconds))
        case .emailUnavailable:
            return L10n.Auth.Issue.emailUnavailable
        case .offline:
            return L10n.Auth.Issue.offline
        case .sessionExpired:
            return L10n.Auth.Issue.sessionExpired
        case .server:
            return L10n.Auth.Issue.server
        }
    }

    /// A wait in words, such as "1 minute, 30 seconds", in the app's language.
    static func waitText(seconds: Int) -> String {
        Duration.seconds(max(seconds, 1))
            .formatted(.units(allowed: [.hours, .minutes, .seconds], width: .wide, maximumUnitCount: 2))
    }

    /// Plays the error haptic and has VoiceOver read the issue.
    @MainActor
    func announce() {
        HapticEngine.shared.play(.error)
        UIAccessibility.post(notification: .announcement, argument: String(localized: message))
    }
}

/// An issue shown inline under the field it is about.
struct AuthIssueText: View {
    let issue: AuthIssue

    var body: some View {
        Label {
            Text(issue.message)
                .fixedSize(horizontal: false, vertical: true)
        } icon: {
            Image(systemName: "exclamationmark.circle.fill")
                .accessibilityHidden(true)
        }
        .font(Tokens.Typography.footnote.font)
        .foregroundStyle(Tokens.Color.danger.color)
        .accessibilityElement(children: .combine)
    }
}
