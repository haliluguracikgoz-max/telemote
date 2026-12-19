import Testing

@testable import OnboardingFeature

@Suite("Local network permission")
struct LocalNetworkPermissionTests {
    @Test func startsUnknownAndAsksWhenAScanStarts() {
        var permission = LocalNetworkPermission()
        #expect(permission.status == .unknown)
        #expect(!permission.isBlocking)
        let restart = permission.handle(.scanStarted)
        #expect(!restart)
        #expect(permission.status == .requested)
    }

    @Test func anAnswerMeansGranted() {
        var permission = LocalNetworkPermission(status: .requested)
        permission.handle(.accessReported(.granted))
        #expect(permission.status == .granted)
    }

    @Test func theUndeterminedAScanStartsWithChangesNothing() {
        var permission = LocalNetworkPermission(status: .requested)
        permission.handle(.accessReported(.undetermined))
        #expect(permission.status == .requested)

        // A re-check keeps the recovery screen too: no flash of the list.
        permission.handle(.accessReported(.denied))
        permission.handle(.checkAgainTapped)
        permission.handle(.scanStarted)
        permission.handle(.accessReported(.undetermined))
        #expect(permission.status == .rechecking)
    }

    @Test func undeterminedAfterARefusalLeavesRecovery() {
        var permission = LocalNetworkPermission(status: .requested)
        permission.handle(.accessReported(.denied))
        #expect(permission.isBlocking)
        permission.handle(.accessReported(.undetermined))
        #expect(permission.status == .requested)
        #expect(!permission.isBlocking)
    }

    @Test func aRefusalShowsRecoveryAndSettingsLeadsToARecheck() {
        var permission = LocalNetworkPermission(status: .requested)
        permission.handle(.accessReported(.denied))
        #expect(permission.status == .denied)
        #expect(permission.isBlocking)

        permission.handle(.openSettingsTapped)
        #expect(permission.status == .inSettings)
        permission.handle(.accessReported(.denied))
        #expect(permission.status == .inSettings)

        let restart = permission.handle(.appBecameActive)
        #expect(restart)
        #expect(permission.status == .rechecking)
        #expect(permission.isBlocking)
    }

    @Test func aRecheckEndsWithTheAnswer() {
        var granted = LocalNetworkPermission(status: .rechecking)
        granted.handle(.accessReported(.granted))
        #expect(granted.status == .granted)

        var denied = LocalNetworkPermission(status: .rechecking)
        denied.handle(.accessReported(.denied))
        #expect(denied.status == .denied)

        var quiet = LocalNetworkPermission(status: .rechecking)
        quiet.handle(.recheckGracePassed)
        #expect(quiet.status == .requested)
        #expect(!quiet.isBlocking)
    }

    @Test func checkAgainRestartsOnlyFromRecovery() {
        var denied = LocalNetworkPermission(status: .denied)
        let first = denied.handle(.checkAgainTapped)
        #expect(first)
        #expect(denied.status == .rechecking)
        let second = denied.handle(.checkAgainTapped)
        #expect(!second)

        var granted = LocalNetworkPermission(status: .granted)
        let checkAgain = granted.handle(.checkAgainTapped)
        let cameBack = granted.handle(.appBecameActive)
        #expect(!checkAgain)
        #expect(!cameBack)
        #expect(granted.status == .granted)
    }

    @Test func aScanThatStartsOnTheRecoveryScreenChecksAgain() {
        var permission = LocalNetworkPermission(status: .denied)
        permission.handle(.scanStarted)
        #expect(permission.status == .rechecking)
        // The scan already runs, so nothing has to start it again.
        let restart = permission.handle(.appBecameActive)
        #expect(!restart)
        permission.handle(.recheckGracePassed)
        #expect(permission.status == .requested)
    }

    @Test func aLaterRefusalRevokesAccess() {
        var permission = LocalNetworkPermission(status: .granted)
        permission.handle(.accessReported(.denied))
        #expect(permission.status == .denied)
    }

    @Test func settingsAreOnlyRememberedFromRecovery() {
        var permission = LocalNetworkPermission(status: .requested)
        permission.handle(.openSettingsTapped)
        #expect(permission.status == .requested)
        permission.handle(.recheckGracePassed)
        #expect(permission.status == .requested)
    }
}

/// iOS's own prompt: while it is up, the app is not active and its connections are already blocked,
/// so discovery reports a refusal before the user has answered (#28).
@Suite("Local network permission under iOS's prompt")
struct LocalNetworkPromptTests {
    /// The first scan runs, the prompt is up, and discovery reported that connections are blocked.
    private func refusedUnderThePrompt() -> LocalNetworkPermission {
        var permission = LocalNetworkPermission()
        permission.handle(.scanStarted)
        permission.handle(.accessReported(.undetermined))
        permission.handle(.appBecameInactive)
        permission.handle(.accessReported(.denied))
        return permission
    }

    @Test func allowLeadsBackToTheSearch() {
        var permission = refusedUnderThePrompt()
        #expect(permission.status == .requested)

        let restart = permission.handle(.appBecameActive)
        #expect(!restart)
        permission.handle(.accessReported(.undetermined))
        permission.handle(.activationGracePassed)
        #expect(permission.status == .requested)
    }

    @Test func doNotAllowLeadsToRecovery() {
        var permission = refusedUnderThePrompt()
        permission.handle(.appBecameActive)
        #expect(!permission.isBlocking)
        permission.handle(.activationGracePassed)
        #expect(permission.status == .denied)
    }

    @Test func aRefusalJustAfterThePromptWaitsToo() {
        var permission = LocalNetworkPermission(status: .requested)
        permission.handle(.appBecameInactive)
        permission.handle(.appBecameActive)
        permission.handle(.accessReported(.denied))
        #expect(permission.status == .requested)
        permission.handle(.accessReported(.granted))
        permission.handle(.activationGracePassed)
        #expect(permission.status == .granted)

        // From then on a refusal counts at once.
        permission.handle(.accessReported(.denied))
        #expect(permission.status == .denied)
    }

    @Test func aNewScanForgetsTheOldOnesRefusal() {
        var permission = refusedUnderThePrompt()
        permission.handle(.scanStarted)
        permission.handle(.appBecameActive)
        permission.handle(.activationGracePassed)
        #expect(permission.status == .requested)
    }

    @Test func onTheRecoveryScreenARefusalCountsAtOnce() {
        var permission = LocalNetworkPermission(status: .rechecking)
        permission.handle(.appBecameInactive)
        permission.handle(.accessReported(.denied))
        #expect(permission.status == .denied)
    }
}
