import BackendClient
import Foundation
import Observation

/// The email-code sign-in flow: enter an email, receive a code, enter the code. On success it
/// signs the `SessionModel` in. Create one each time the sign-in screen is shown.
@MainActor
@Observable
public final class SignInModel {
    public enum Step: Hashable, Sendable {
        case email
        case code
    }

    public private(set) var step: Step = .email
    /// Shown above the email field until the user acts: why they must sign in again.
    public private(set) var notice: AuthIssue?

    // MARK: - Email step

    /// The address being typed.
    public var email: String {
        get { emailText }
        set {
            emailText = newValue
            emailIssue = nil
            notice = nil
        }
    }

    public private(set) var emailIssue: AuthIssue?
    public private(set) var isSendingCode = false

    // MARK: - Code step

    /// The address the code was sent to.
    public private(set) var sentToEmail = ""
    /// Digits in the code (from the server; 6).
    public private(set) var codeLength = SignInCode.defaultLength

    /// Typed or pasted text, kept as at most `codeLength` ASCII digits (`SignInCode.sanitized`).
    public var code: String {
        get { codeText }
        set {
            let sanitized = SignInCode.sanitized(newValue, length: codeLength, previous: codeText)
            guard sanitized != codeText else { return }
            codeText = sanitized
            codeIssue = nil
            didResendCode = false
        }
    }

    public private(set) var codeIssue: AuthIssue?
    public private(set) var isVerifying = false
    public private(set) var isResending = false
    /// When "Resend code" becomes available (the server's cooldown).
    public private(set) var resendAvailableAt: Date?
    /// True after a new code was sent from the code step, until the code is edited.
    public private(set) var didResendCode = false

    private var emailText = ""
    private var codeText = ""
    private let session: SessionModel
    private let locale: String?
    private let now: @Sendable () -> Date

    /// - Parameters:
    ///   - session: signed in when the code is accepted.
    ///   - locale: the app's language, for the email (`Bundle.main.preferredLocalizations.first`).
    ///   - now: the clock for the resend cooldown.
    public init(session: SessionModel, locale: String?, now: @escaping @Sendable () -> Date = { Date() }) {
        self.session = session
        self.locale = locale
        self.now = now
        if session.signOutReason == .sessionExpired {
            notice = .sessionExpired
        }
    }

    // MARK: - Email step actions

    public var canSubmitEmail: Bool {
        !isSendingCode && !emailText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    /// Checks the address, asks the server to email a code, and moves to the code step.
    public func submitEmail() async {
        guard !isSendingCode else { return }
        notice = nil
        guard let address = EmailAddress.validated(emailText) else {
            emailIssue = .invalidEmail
            return
        }
        emailIssue = nil
        if address == sentToEmail, resendCooldown(at: now()) > 0 {
            // Back from the code step with the same address: the code sent moments ago still works
            // (a new request would replace it, and the server would refuse it this early anyway).
            step = .code
            return
        }
        isSendingCode = true
        defer { isSendingCode = false }
        do {
            let delivery = try await session.auth.startEmailSignIn(email: address, locale: locale)
            showCodeStep(for: address, delivery: delivery)
        } catch {
            emailIssue = AuthIssue(error)
        }
    }

    // MARK: - Code step actions

    /// True once all digits are there; the code screen then verifies on its own.
    public var isCodeComplete: Bool { codeText.count == codeLength }

    public var canSubmitCode: Bool { step == .code && isCodeComplete && !isVerifying }

    /// Verifies the code; on success the session model signs in. A wrong, expired or burned code
    /// is cleared so the next one can be typed.
    public func submitCode() async {
        guard canSubmitCode, let code = SignInCode.normalized(codeText, length: codeLength) else { return }
        codeIssue = nil
        isVerifying = true
        defer { isVerifying = false }
        do {
            let result = try await session.auth.verifyEmailCode(email: sentToEmail, code: code)
            session.completeSignIn(result)
        } catch {
            guard step == .code, let issue = AuthIssue(error) else { return }
            codeIssue = issue
            switch issue {
            case .invalidCode, .codeExpired, .tooManyAttempts:
                codeText = ""
            default:
                break
            }
        }
    }

    /// Seconds until "Resend code" is available; 0 when it is.
    public func resendCooldown(at date: Date) -> Int {
        guard let resendAvailableAt else { return 0 }
        return max(0, Int(resendAvailableAt.timeIntervalSince(date).rounded(.up)))
    }

    public func canResendCode(at date: Date) -> Bool {
        step == .code && !isResending && !isVerifying && resendCooldown(at: date) == 0
    }

    /// Emails a new code to the same address once the cooldown is over.
    public func resendCode() async {
        guard canResendCode(at: now()) else { return }
        codeIssue = nil
        didResendCode = false
        isResending = true
        defer { isResending = false }
        do {
            let delivery = try await session.auth.startEmailSignIn(email: sentToEmail, locale: locale)
            guard step == .code else { return }
            codeLength = delivery.codeLength
            codeText = ""
            resendAvailableAt = now().addingTimeInterval(TimeInterval(delivery.resendAfterSeconds))
            didResendCode = true
        } catch {
            guard step == .code, let issue = AuthIssue(error) else { return }
            if case .rateLimited(let seconds) = issue {
                resendAvailableAt = now().addingTimeInterval(TimeInterval(seconds))
            }
            codeIssue = issue
        }
    }

    /// Back to the email step to correct the address (it stays filled in).
    public func changeEmail() {
        step = .email
        codeText = ""
        codeIssue = nil
        didResendCode = false
    }

    /// For navigation bindings: true while the code step shows; setting false goes back.
    public var isShowingCodeStep: Bool {
        get { step == .code }
        set {
            if !newValue, step == .code {
                changeEmail()
            }
        }
    }

    private func showCodeStep(for address: String, delivery: EmailCodeDelivery) {
        sentToEmail = address
        codeLength = delivery.codeLength
        codeText = ""
        codeIssue = nil
        didResendCode = false
        resendAvailableAt = now().addingTimeInterval(TimeInterval(delivery.resendAfterSeconds))
        step = .code
    }
}
