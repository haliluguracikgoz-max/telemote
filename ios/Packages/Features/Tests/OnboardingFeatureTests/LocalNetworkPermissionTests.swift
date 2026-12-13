import Testing

@testable import OnboardingFeature

@Suite("Local network permission")
struct LocalNetworkPermissionTests {
    @Test func startsUnknownAndAsksWhenAScanStarts() {
        var permission = LocalNetworkPermission()
        #expect(permission.status == .unknown)
        #expect(!permission.isBlocking)
        #expect(permission.handle(.scanStarted) == false)
        #expect(permission.status == .requested)
    }

    @Test func aTVThatAnswersMeansGranted() {
        var permission = LocalNetworkPermission(status: .requested)
        permission.handle(.devicesFound)
        #expect(permission.status == .granted)
    }

    @Test func anUndeterminedAnswerChangesNothing() {
        var permission = LocalNetworkPermission(status: .requested)
        permission.handle(.accessReported(.undetermined))
        #expect(permission.status == .requested)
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

        #expect(permission.handle(.appBecameActive))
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
        #expect(denied.handle(.checkAgainTapped))
        #expect(denied.status == .rechecking)
        #expect(denied.handle(.checkAgainTapped) == false)

        var granted = LocalNetworkPermission(status: .granted)
        #expect(granted.handle(.checkAgainTapped) == false)
        #expect(granted.handle(.appBecameActive) == false)
        #expect(granted.status == .granted)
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
