import Entitlements
import Foundation
import RemoteCore
import Testing

@testable import Telemote

@Suite("App flow")
struct AppFlowTests {
    private let livingRoom = TVDevice(tvProtocol: .samsungTizen, name: "Living room", host: "192.168.1.20")
    private let bedroom = TVDevice(tvProtocol: .lgWebOS, name: "Bedroom", host: "192.168.1.21")
    private let demo = TVDevice(tvProtocol: .demo, name: "Demo TV", host: "demo")

    // MARK: - Launch

    @Test func aFreshInstallStartsWithOnboarding() {
        #expect(AppFlow(isSignedIn: false, lastDevice: nil, isOnboardingComplete: false).screen == .onboarding)
    }

    @Test func aReturningUserGoesStraightToTheRemote() {
        let flow = AppFlow(isSignedIn: true, lastDevice: livingRoom, isOnboardingComplete: true)
        #expect(flow.screen == .remote(livingRoom))
    }

    @Test func aSignedInUserWithoutTVsSetsUpATV() {
        #expect(AppFlow(isSignedIn: true, lastDevice: nil, isOnboardingComplete: true).screen == .setup)
    }

    @Test func anOnboardingCutShortGoesOnWhereItStopped() {
        #expect(AppFlow(isSignedIn: true, lastDevice: nil, isOnboardingComplete: false).screen == .onboarding)
        #expect(AppFlow(isSignedIn: false, lastDevice: nil, isOnboardingComplete: false).screen == .onboarding)
    }

    @Test func aSignedOutUserSignsInDirectlyAfterOnboarding() {
        let flow = AppFlow(isSignedIn: false, lastDevice: livingRoom, isOnboardingComplete: true)
        #expect(flow.screen == .signIn)
    }

    // MARK: - First run

    @Test func firstRunPairsATVFromOnboarding() {
        var flow = AppFlow(isSignedIn: false, lastDevice: nil, isOnboardingComplete: false)
        flow.handle(.signedIn)
        #expect(flow.screen == .onboarding)
        #expect(flow.isSignedIn)
        flow.handle(.deviceChosen(livingRoom))
        #expect(flow.screen == .pairing(livingRoom))
        flow.handle(.paired(livingRoom))
        #expect(flow.screen == .remote(livingRoom))
        #expect(flow.lastDevice == livingRoom)
        #expect(flow.isOnboardingComplete)
    }

    @Test func theDemoTVWorksFromAFreshInstall() {
        var flow = AppFlow(isSignedIn: false, lastDevice: nil, isOnboardingComplete: false)
        flow.handle(.signedIn)
        flow.handle(.demoChosen(demo))
        #expect(flow.screen == .remote(demo))
        #expect(flow.lastDevice == demo)
        #expect(!flow.isOnboardingComplete)
    }

    @Test func cancellingPairingDuringOnboardingReturnsToOnboarding() {
        var flow = AppFlow(isSignedIn: true, lastDevice: nil, isOnboardingComplete: false)
        flow.handle(.deviceChosen(livingRoom))
        flow.handle(.pairingCancelled)
        #expect(flow.screen == .onboarding)
        #expect(flow.lastDevice == nil)
    }

    @Test func setupCannotBeCancelledWithoutATV() {
        var flow = AppFlow(isSignedIn: true, lastDevice: nil, isOnboardingComplete: true)
        flow.handle(.setupCancelled)
        #expect(flow.screen == .setup)
    }

    // MARK: - Adding a TV

    @Test func addingATVCanBeCancelled() {
        var flow = AppFlow(isSignedIn: true, lastDevice: livingRoom, isOnboardingComplete: true)
        flow.handle(.addTV)
        #expect(flow.screen == .setup)
        flow.handle(.setupCancelled)
        #expect(flow.screen == .remote(livingRoom))
    }

    @Test func cancellingPairingFromSetupReturnsToSetup() {
        var flow = AppFlow(isSignedIn: true, lastDevice: livingRoom, isOnboardingComplete: true)
        flow.handle(.addTV)
        flow.handle(.deviceChosen(bedroom))
        flow.handle(.pairingCancelled)
        #expect(flow.screen == .setup)
        #expect(flow.lastDevice == livingRoom)
    }

    @Test func pairingAnotherTVMakesItTheActiveOne() {
        var flow = AppFlow(isSignedIn: true, lastDevice: livingRoom, isOnboardingComplete: true)
        flow.handle(.addTV)
        flow.handle(.deviceChosen(bedroom))
        flow.handle(.paired(bedroom))
        #expect(flow.screen == .remote(bedroom))
        #expect(flow.lastDevice == bedroom)
    }

    @Test func pairingTheTVAgainReturnsToItsRemoteWhenCancelled() {
        var flow = AppFlow(isSignedIn: true, lastDevice: livingRoom, isOnboardingComplete: true)
        flow.handle(.pairAgain(livingRoom))
        #expect(flow.screen == .pairing(livingRoom))
        flow.handle(.pairingCancelled)
        #expect(flow.screen == .remote(livingRoom))

        flow.handle(.pairAgain(livingRoom))
        flow.handle(.paired(livingRoom))
        #expect(flow.screen == .remote(livingRoom))
    }

    @Test func theRemoteSwitchesToAnotherSavedTV() {
        var flow = AppFlow(isSignedIn: true, lastDevice: livingRoom, isOnboardingComplete: true)
        flow.handle(.tvSelected(bedroom))
        #expect(flow.screen == .remote(bedroom))
        #expect(flow.lastDevice == bedroom)

        // Only the remote switches TVs: a late pick during setup does nothing.
        flow.handle(.addTV)
        flow.handle(.tvSelected(livingRoom))
        #expect(flow.screen == .setup)
    }

    // MARK: - Account

    @Test func signingOutKeepsTheTVsForTheNextSignIn() {
        var flow = AppFlow(isSignedIn: true, lastDevice: livingRoom, isOnboardingComplete: true)
        flow.handle(.signedOut)
        #expect(flow.screen == .signIn)
        #expect(!flow.isSignedIn)
        flow.handle(.signedIn)
        #expect(flow.screen == .remote(livingRoom))
    }

    @Test func signingOutDuringOnboardingReturnsToOnboarding() {
        var flow = AppFlow(isSignedIn: true, lastDevice: nil, isOnboardingComplete: false)
        flow.handle(.signedOut)
        #expect(flow.screen == .onboarding)
        #expect(!flow.isSignedIn)
    }

    @Test func deletingTheAccountStartsOver() {
        var flow = AppFlow(isSignedIn: true, lastDevice: livingRoom, isOnboardingComplete: true)
        flow.handle(.accountDeleted)
        #expect(flow.screen == .onboarding)
        #expect(flow.lastDevice == nil)
        #expect(!flow.isOnboardingComplete)
        flow.handle(.signedIn)
        #expect(flow.screen == .onboarding)
    }

    // MARK: - Robustness

    @Test func lateEventsNeverNavigate() {
        var flow = AppFlow(isSignedIn: false, lastDevice: nil, isOnboardingComplete: false)
        let stale: [AppEvent] = [
            .deviceChosen(livingRoom), .demoChosen(demo), .paired(livingRoom), .pairingCancelled, .addTV,
            .setupCancelled,
        ]
        for event in stale {
            flow.handle(event)
            #expect(flow.screen == .onboarding, "\(event) must not leave onboarding")
        }
        #expect(flow.lastDevice == nil)
        #expect(!flow.isSignedIn)
    }

    @Test func aPairingResultForAnotherScreenIsIgnored() {
        var flow = AppFlow(isSignedIn: true, lastDevice: livingRoom, isOnboardingComplete: true)
        flow.handle(.paired(bedroom))
        #expect(flow.screen == .remote(livingRoom))
        #expect(flow.lastDevice == livingRoom)
    }

    // MARK: - Paywall gate (ADR 0002)

    @Test func theGateCoversEveryScreenAfterSignIn() {
        var flow = AppFlow(isSignedIn: true, lastDevice: livingRoom, isOnboardingComplete: true)
        flow.access = .locked
        #expect(flow.screen == .paywall)
        #expect(flow.route == .remote(livingRoom))
        flow.handle(.addTV)
        #expect(flow.screen == .paywall)
        flow.access = .allowed
        #expect(flow.screen == .setup)
    }

    @Test func theGateCoversOnboardingOnceSignedIn() {
        var flow = AppFlow(isSignedIn: false, lastDevice: nil, isOnboardingComplete: false)
        flow.access = .locked
        #expect(flow.screen == .onboarding)
        flow.handle(.signedIn)
        #expect(flow.screen == .paywall)
    }

    @Test func theGateNeverBlocksSignIn() {
        var flow = AppFlow(isSignedIn: false, lastDevice: livingRoom, isOnboardingComplete: true)
        flow.access = .locked
        #expect(flow.screen == .signIn)
        flow.access = .checking
        #expect(flow.screen == .signIn)
    }

    @Test func anUnknownAccessShowsTheCheckUntilItIsDecided() {
        var flow = AppFlow(isSignedIn: true, lastDevice: livingRoom, isOnboardingComplete: true)
        flow.access = .checking
        #expect(flow.screen == .checkingAccess)
        flow.access = .locked
        #expect(flow.screen == .paywall)
        flow.access = .allowed
        #expect(flow.screen == .remote(livingRoom))
    }

    @Test func theAccessServiceDecidesTheGate() {
        let end = Date(timeIntervalSince1970: 1_797_242_400)
        #expect(AccessGate(.freeWindow(endsAt: end)) == .allowed)
        #expect(AccessGate(.subscribed) == .allowed)
        #expect(AccessGate(.unknown) == .checking)
        #expect(AccessGate(.locked(.freeWindowEnded)) == .locked)
        #expect(AccessGate(.locked(.subscriptionEnded)) == .locked)
    }

    @Test func signingOutFromBehindThePaywallWorks() {
        var flow = AppFlow(isSignedIn: true, lastDevice: livingRoom, isOnboardingComplete: true)
        flow.access = .locked
        flow.handle(.signedOut)
        #expect(flow.screen == .signIn)
    }
}
