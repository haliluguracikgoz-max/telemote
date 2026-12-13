import BackendClient
import Foundation
import Testing

@testable import AuthFeature

@Suite("Sign-in model")
@MainActor
struct SignInModelTests {
    private let auth = FakeAuthService()
    private let clock = TestClock()

    private func makeModel(session: SessionModel? = nil) -> SignInModel {
        let clock = self.clock
        return SignInModel(session: session ?? SessionModel(auth: auth), locale: "tr", now: { clock.now })
    }

    /// A model on the code step for `user@example.com`.
    private func modelOnCodeStep(session: SessionModel? = nil) async -> SignInModel {
        let model = makeModel(session: session)
        model.email = "user@example.com"
        await model.submitEmail()
        return model
    }

    // MARK: - Email step

    @Test func anImplausibleAddressIsCaughtWithoutARequest() async {
        let model = makeModel()
        #expect(!model.canSubmitEmail)
        model.email = "user@example"
        #expect(model.canSubmitEmail)

        await model.submitEmail()

        #expect(model.emailIssue == .invalidEmail)
        #expect(model.step == .email)
        #expect(auth.starts.isEmpty)
        model.email = "user@example.com"
        #expect(model.emailIssue == nil)
    }

    @Test func aCodeIsRequestedInTheAppLanguageAndTheCodeStepShows() async {
        auth.update { $0.start = .success(EmailCodeDelivery(resendAfterSeconds: 45, expiresInSeconds: 600)) }
        let model = makeModel()
        model.email = "  user@example.com \n"

        await model.submitEmail()

        #expect(auth.starts == [StartCall(email: "user@example.com", locale: "tr")])
        #expect(model.step == .code)
        #expect(model.isShowingCodeStep)
        #expect(model.sentToEmail == "user@example.com")
        #expect(model.resendAvailableAt == TestData.start.addingTimeInterval(45))
        #expect(model.resendCooldown(at: TestData.start) == 45)
    }

    @Test func theEmailStepShowsWhileSending() async {
        let model = makeModel()
        model.email = "user@example.com"
        let gate = auth.hold(.start)
        let sending = Task { await model.submitEmail() }

        #expect(await waitUntil { model.isSendingCode })
        #expect(!model.canSubmitEmail)
        await gate.open()
        await sending.value

        #expect(!model.isSendingCode)
        #expect(model.step == .code)
    }

    nonisolated static let emailFailures: [(BackendError, AuthIssue?)] = [
        (.emailUnavailable, .emailUnavailable),
        (.rateLimited(retryAfterSeconds: 42), .rateLimited(retryAfterSeconds: 42)),
        (.invalidEmail, .invalidEmail),
        (.offline, .offline),
        (.cancelled, nil),
    ]

    @Test(arguments: SignInModelTests.emailFailures)
    func requestFailuresShowOnTheEmailStep(error: BackendError, issue: AuthIssue?) async {
        auth.update { $0.start = .failure(error) }
        let model = makeModel()
        model.email = "user@example.com"

        await model.submitEmail()

        #expect(model.emailIssue == issue)
        #expect(model.step == .email)
    }

    @Test func anExpiredSessionIsExplainedUntilTheUserTypes() async {
        let auth = FakeAuthService.signedIn()
        auth.update { $0.refresh = .failure(.sessionExpired) }
        let session = SessionModel(auth: auth)
        await session.refreshRestoredSession()

        let model = makeModel(session: session)

        #expect(model.notice == .sessionExpired)
        model.email = "u"
        #expect(model.notice == nil)
    }

    // MARK: - Code step

    @Test func theCodeFieldKeepsOnlyDigits() async {
        let model = await modelOnCodeStep()
        model.code = "Your code: ٤٨٢٩١٣."
        #expect(model.code == "482913")
        #expect(model.isCodeComplete)
        model.code = "12a"
        #expect(model.code == "12")
        #expect(!model.isCodeComplete)
        #expect(!model.canSubmitCode)
    }

    @Test func aCompleteCodeSignsTheSessionIn() async {
        let session = SessionModel(auth: auth)
        let model = await modelOnCodeStep(session: session)
        model.code = "123456"
        let gate = auth.hold(.verify)
        let verifying = Task { await model.submitCode() }

        #expect(await waitUntil { model.isVerifying })
        #expect(!model.canSubmitCode)
        #expect(!model.canResendCode(at: clock.now.addingTimeInterval(600)))
        await gate.open()
        await verifying.value

        #expect(auth.verifies == [VerifyCall(email: "user@example.com", code: "123456")])
        #expect(session.state == .signedIn(TestData.user))
        #expect(!model.isVerifying)
    }

    @Test func anIncompleteCodeIsNotSent() async {
        let model = await modelOnCodeStep()
        model.code = "123"
        await model.submitCode()
        #expect(auth.verifies.isEmpty)
    }

    nonisolated static let clearingFailures: [(BackendError, AuthIssue)] = [
        (.invalidCode(attemptsRemaining: 3), .invalidCode(attemptsRemaining: 3)),
        (.codeExpired, .codeExpired),
        (.tooManyAttempts, .tooManyAttempts),
    ]

    @Test(arguments: SignInModelTests.clearingFailures)
    func aRejectedCodeIsClearedAndExplained(error: BackendError, issue: AuthIssue) async {
        auth.update { $0.verify = .failure(error) }
        let session = SessionModel(auth: auth)
        let model = await modelOnCodeStep(session: session)
        model.code = "000000"

        await model.submitCode()

        #expect(model.codeIssue == issue)
        #expect(model.code.isEmpty)
        #expect(!session.isSignedIn)
        model.code = "1"
        #expect(model.codeIssue == nil)
    }

    @Test func anOfflineVerificationKeepsTheCodeForARetry() async {
        auth.update { $0.verify = .failure(.offline) }
        let model = await modelOnCodeStep()
        model.code = "123456"

        await model.submitCode()

        #expect(model.codeIssue == .offline)
        #expect(model.code == "123456")
        #expect(model.canSubmitCode)
    }

    // MARK: - Resend and going back

    @Test func aNewCodeWaitsForTheCooldown() async {
        let model = await modelOnCodeStep()
        #expect(model.resendCooldown(at: clock.now) == 60)
        #expect(!model.canResendCode(at: clock.now))
        await model.resendCode()
        #expect(auth.starts.count == 1)

        clock.advance(by: 60)
        #expect(model.canResendCode(at: clock.now))
        model.code = "12"
        await model.resendCode()

        #expect(auth.starts.count == 2)
        #expect(model.didResendCode)
        #expect(model.code.isEmpty)
        #expect(model.resendAvailableAt == clock.now.addingTimeInterval(60))
        model.code = "4"
        #expect(!model.didResendCode)
    }

    @Test func aRateLimitedResendRestartsTheCooldown() async {
        let model = await modelOnCodeStep()
        clock.advance(by: 60)
        auth.update { $0.start = .failure(.rateLimited(retryAfterSeconds: 120)) }

        await model.resendCode()

        #expect(model.codeIssue == .rateLimited(retryAfterSeconds: 120))
        #expect(model.resendCooldown(at: clock.now) == 120)
        #expect(!model.didResendCode)
    }

    @Test func goingBackKeepsTheAddressAndReusesAFreshCode() async {
        let model = await modelOnCodeStep()
        model.code = "12"

        model.isShowingCodeStep = false

        #expect(model.step == .email)
        #expect(model.email == "user@example.com")
        #expect(model.code.isEmpty)
        await model.submitEmail()
        #expect(model.step == .code)
        #expect(auth.starts.count == 1)

        model.changeEmail()
        clock.advance(by: 60)
        await model.submitEmail()
        #expect(auth.starts.count == 2)

        model.changeEmail()
        model.email = "other@example.com"
        await model.submitEmail()
        #expect(auth.starts.last == StartCall(email: "other@example.com", locale: "tr"))
        #expect(model.sentToEmail == "other@example.com")
    }
}
