import AuthFeature
import Entitlements
import Foundation
import Testing

@testable import SettingsFeature

/// One access state and what the plan section shows for it.
struct PlanCase: Sendable, CustomTestStringConvertible {
    let state: AccessState
    let premium: PremiumStatus?
    let remaining: TimeInterval?
    let expected: PlanStatus

    var testDescription: String { "\(state) -> \(expected)" }
}

/// One access state and the store actions the plan section offers for it.
struct ActionCase: Sendable, CustomTestStringConvertible {
    let state: AccessState
    let canSubscribe: Bool
    let showsRestore: Bool
    let canManage: Bool

    var testDescription: String { "\(state)" }
}

private struct UnrelatedError: Error {}

@Suite("Settings plan")
@MainActor
struct SettingsPlanTests {
    nonisolated static let periodEnd = Date(timeIntervalSince1970: 1_830_000_000)
    nonisolated static let windowEnd = Date(timeIntervalSince1970: 1_800_086_400)

    nonisolated static let planCases: [PlanCase] = [
        PlanCase(state: .unknown, premium: nil, remaining: nil, expected: .checking),
        PlanCase(
            state: .freeWindow(endsAt: windowEnd),
            premium: nil,
            remaining: 5 * 3_600 + 120,
            expected: .freeWindow(timeLeft: .hours(5))
        ),
        PlanCase(
            state: .freeWindow(endsAt: windowEnd),
            premium: nil,
            remaining: 90,
            expected: .freeWindow(timeLeft: .minutes(2))
        ),
        PlanCase(
            state: .freeWindow(endsAt: windowEnd),
            premium: nil,
            remaining: nil,
            expected: .freeWindow(timeLeft: nil)
        ),
        PlanCase(
            state: .subscribed,
            premium: PremiumStatus(isActive: true, expiresAt: periodEnd, willRenew: true),
            remaining: nil,
            expected: .subscribed(SubscriptionDetails(periodEndsAt: periodEnd, willRenew: true))
        ),
        PlanCase(
            state: .subscribed,
            premium: PremiumStatus(isActive: true, expiresAt: periodEnd, willRenew: true, hasBillingIssue: true),
            remaining: nil,
            expected: .subscribed(SubscriptionDetails(periodEndsAt: periodEnd, willRenew: true, hasBillingIssue: true))
        ),
        PlanCase(
            state: .subscribed,
            premium: PremiumStatus(isActive: true, expiresAt: periodEnd, willRenew: false),
            remaining: nil,
            expected: .subscribed(SubscriptionDetails(periodEndsAt: periodEnd, willRenew: false))
        ),
        PlanCase(state: .subscribed, premium: nil, remaining: nil, expected: .subscribed(SubscriptionDetails())),
        PlanCase(state: .locked(.freeWindowEnded), premium: nil, remaining: nil, expected: .locked(.freeWindowEnded)),
        PlanCase(
            state: .locked(.subscriptionEnded),
            premium: .inactive(),
            remaining: nil,
            expected: .locked(.subscriptionEnded)
        ),
    ]

    nonisolated static let actionCases: [ActionCase] = [
        ActionCase(state: .unknown, canSubscribe: false, showsRestore: true, canManage: false),
        ActionCase(state: .freeWindow(endsAt: windowEnd), canSubscribe: true, showsRestore: true, canManage: false),
        ActionCase(state: .subscribed, canSubscribe: false, showsRestore: false, canManage: true),
        ActionCase(state: .locked(.freeWindowEnded), canSubscribe: true, showsRestore: true, canManage: false),
    ]

    nonisolated static let restoreFailures: [PurchaseError] = [.network, .ownedByAnotherAccount, .unavailable]

    private let auth = FakeAuthService()
    private let source = FakePlanSource()
    private let store = StoreRecorder()

    private func makeModel(hasPlan: Bool = true, hasStore: Bool = true) -> SettingsModel {
        SettingsModel(
            session: SessionModel(auth: auth),
            appVersion: AppVersionInfo(version: "1.0.0", build: "42"),
            plan: hasPlan ? source : nil,
            subscription: hasStore ? store.actions() : nil
        ) {}
    }

    @Test func withoutAPlanSourceTheSectionIsHidden() {
        let model = makeModel(hasPlan: false)

        #expect(model.plan == nil)
        #expect(!model.canSubscribe)
        #expect(!model.showsRestore)
        #expect(!model.canManageSubscription)
    }

    @Test(arguments: SettingsPlanTests.planCases)
    func theAccessStateBecomesThePlanShown(_ planCase: PlanCase) {
        source.state = planCase.state
        source.premium = planCase.premium
        source.freeTimeRemaining = planCase.remaining

        #expect(makeModel().plan == planCase.expected)
    }

    @Test func thePlanFollowsTheAccessService() {
        let model = makeModel()
        source.state = .freeWindow(endsAt: Self.windowEnd)
        source.freeTimeRemaining = 600
        #expect(model.plan == .freeWindow(timeLeft: .minutes(10)))

        source.state = .subscribed
        source.premium = PremiumStatus(isActive: true, expiresAt: Self.periodEnd, willRenew: true)
        #expect(model.plan == .subscribed(SubscriptionDetails(periodEndsAt: Self.periodEnd, willRenew: true)))
    }

    @Test(arguments: SettingsPlanTests.actionCases)
    func eachStateOffersItsStoreActions(_ actionCase: ActionCase) {
        source.state = actionCase.state
        let model = makeModel()

        #expect(model.canSubscribe == actionCase.canSubscribe)
        #expect(model.showsRestore == actionCase.showsRestore)
        #expect(model.canRestore == actionCase.showsRestore)
        #expect(model.canManageSubscription == actionCase.canManage)
    }

    @Test func withoutStoreActionsOnlyTheStatusShows() {
        source.state = .locked(.freeWindowEnded)
        let model = makeModel(hasStore: false)

        #expect(model.plan == .locked(.freeWindowEnded))
        #expect(!model.canSubscribe)
        #expect(!model.showsRestore)
        #expect(!model.canManageSubscription)
    }

    @Test func subscribeOpensThePaywall() {
        source.state = .freeWindow(endsAt: Self.windowEnd)
        let model = makeModel()

        model.subscribe()
        #expect(store.paywallOpens == 1)

        source.state = .subscribed
        model.subscribe()
        #expect(store.paywallOpens == 1)
    }

    @Test(arguments: [true, false])
    func aRestoreReportsWhatItFound(foundSubscription: Bool) async {
        let active = PremiumStatus(isActive: true, expiresAt: Self.periodEnd, willRenew: true)
        let expected: PlanMessage = foundSubscription ? .restored : .nothingToRestore
        source.state = .locked(.freeWindowEnded)
        store.restoreStatus = foundSubscription ? active : .inactive()
        let model = makeModel()

        await model.restorePurchases()

        #expect(store.restoreCalls == 1)
        #expect(model.planMessage == expected)
        #expect(!model.isRestoring)
    }

    @Test(arguments: SettingsPlanTests.restoreFailures)
    func aFailedRestoreIsExplained(error: PurchaseError) async {
        source.state = .locked(.freeWindowEnded)
        store.restoreError = error
        let model = makeModel()

        await model.restorePurchases()

        #expect(model.planMessage == .failed(error))
    }

    @Test func otherErrorsAreUnknownAndCancellationIsQuiet() async {
        source.state = .freeWindow(endsAt: Self.windowEnd)
        let model = makeModel()

        store.restoreError = UnrelatedError()
        await model.restorePurchases()
        #expect(model.planMessage == .failed(.unknown))

        store.restoreError = CancellationError()
        await model.restorePurchases()
        #expect(model.planMessage == nil)
    }

    @Test func oneRestoreRunsAtATime() async {
        source.state = .locked(.freeWindowEnded)
        store.restoreStatus = PremiumStatus(isActive: true, expiresAt: Self.periodEnd, willRenew: true)
        let gate = Gate()
        store.restoreGate = gate
        let model = makeModel()

        let first = Task { await model.restorePurchases() }
        #expect(await waitUntil { model.isRestoring })
        #expect(!model.canRestore)
        await model.restorePurchases()
        #expect(store.restoreCalls == 1)

        await gate.open()
        await first.value
        #expect(!model.isRestoring)
        #expect(model.planMessage == .restored)
    }

    @Test func manageSubscriptionOpensAppleManagement() async {
        source.state = .subscribed
        let model = makeModel()

        await model.manageSubscription()
        #expect(store.manageCalls == 1)
        #expect(model.planMessage == nil)

        store.manageError = PurchaseError.unavailable
        await model.manageSubscription()
        #expect(store.manageCalls == 2)
        #expect(model.planMessage == .failed(.unavailable))

        model.dismissPlanMessage()
        #expect(model.planMessage == nil)
    }

    @Test func manageSubscriptionNeedsAnActiveSubscription() async {
        source.state = .locked(.subscriptionEnded)
        let model = makeModel()

        await model.manageSubscription()

        #expect(store.manageCalls == 0)
    }
}
