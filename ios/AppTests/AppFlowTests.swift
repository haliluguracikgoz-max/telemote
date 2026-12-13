import RemoteCore
import Testing

@testable import Telemote

@Suite("App flow")
struct AppFlowTests {
    private let livingRoom = TVDevice(tvProtocol: .samsungTizen, name: "Living room", host: "192.168.1.20")
    private let bedroom = TVDevice(tvProtocol: .lgWebOS, name: "Bedroom", host: "192.168.1.21")
    private let demo = TVDevice(tvProtocol: .demo, name: "Demo TV", host: "demo")

    // MARK: - Launch

    @Test func aFreshInstallStartsAtTheWelcomeScreen() {
        #expect(AppFlow(isSignedIn: false, lastDevice: nil).screen == .welcome)
    }

    @Test func aReturningUserGoesStraightToTheRemote() {
        #expect(AppFlow(isSignedIn: true, lastDevice: livingRoom).screen == .remote(livingRoom))
    }

    @Test func aSignedInUserWithoutTVsSetsUpATV() {
        #expect(AppFlow(isSignedIn: true, lastDevice: nil).screen == .setup)
    }

    @Test func aSignedOutUserSignsInEvenWithSavedTVs() {
        #expect(AppFlow(isSignedIn: false, lastDevice: livingRoom).screen == .welcome)
    }

    // MARK: - First run

    @Test func firstRunGoesFromWelcomeToTheRemote() {
        var flow = AppFlow(isSignedIn: false, lastDevice: nil)
        flow.handle(.welcomeFinished)
        #expect(flow.screen == .signIn)
        flow.handle(.signedIn)
        #expect(flow.screen == .setup)
        flow.handle(.deviceChosen(livingRoom))
        #expect(flow.screen == .pairing(livingRoom))
        flow.handle(.paired(livingRoom))
        #expect(flow.screen == .remote(livingRoom))
        #expect(flow.lastDevice == livingRoom)
    }

    @Test func theDemoTVWorksFromAFreshInstall() {
        var flow = AppFlow(isSignedIn: false, lastDevice: nil)
        flow.handle(.welcomeFinished)
        flow.handle(.signedIn)
        flow.handle(.demoChosen(demo))
        #expect(flow.screen == .remote(demo))
        #expect(flow.lastDevice == demo)
    }

    @Test func cancellingPairingReturnsToTheList() {
        var flow = AppFlow(isSignedIn: true, lastDevice: nil)
        flow.handle(.deviceChosen(livingRoom))
        flow.handle(.pairingCancelled)
        #expect(flow.screen == .setup)
        #expect(flow.lastDevice == nil)
    }

    @Test func setupCannotBeCancelledWithoutATV() {
        var flow = AppFlow(isSignedIn: true, lastDevice: nil)
        flow.handle(.setupCancelled)
        #expect(flow.screen == .setup)
    }

    // MARK: - Adding a TV

    @Test func addingATVCanBeCancelled() {
        var flow = AppFlow(isSignedIn: true, lastDevice: livingRoom)
        flow.handle(.addTV)
        #expect(flow.screen == .setup)
        flow.handle(.setupCancelled)
        #expect(flow.screen == .remote(livingRoom))
    }

    @Test func pairingAnotherTVMakesItTheActiveOne() {
        var flow = AppFlow(isSignedIn: true, lastDevice: livingRoom)
        flow.handle(.addTV)
        flow.handle(.deviceChosen(bedroom))
        flow.handle(.paired(bedroom))
        #expect(flow.screen == .remote(bedroom))
        #expect(flow.lastDevice == bedroom)
    }

    // MARK: - Account

    @Test func signingOutKeepsTheTVsForTheNextSignIn() {
        var flow = AppFlow(isSignedIn: true, lastDevice: livingRoom)
        flow.handle(.signedOut)
        #expect(flow.screen == .welcome)
        flow.handle(.welcomeFinished)
        flow.handle(.signedIn)
        #expect(flow.screen == .remote(livingRoom))
    }

    @Test func deletingTheAccountForgetsTheTVs() {
        var flow = AppFlow(isSignedIn: true, lastDevice: livingRoom)
        flow.handle(.accountDeleted)
        #expect(flow.screen == .welcome)
        #expect(flow.lastDevice == nil)
        flow.handle(.welcomeFinished)
        flow.handle(.signedIn)
        #expect(flow.screen == .setup)
    }

    // MARK: - Robustness

    @Test func lateEventsNeverNavigate() {
        var flow = AppFlow(isSignedIn: false, lastDevice: nil)
        let stale: [AppEvent] = [
            .signedIn, .deviceChosen(livingRoom), .demoChosen(demo), .paired(livingRoom), .pairingCancelled,
            .addTV, .setupCancelled,
        ]
        for event in stale {
            flow.handle(event)
            #expect(flow.screen == .welcome, "\(event) must not leave the welcome screen")
        }
        #expect(flow.lastDevice == nil)
    }

    @Test func aPairingResultForAnotherScreenIsIgnored() {
        var flow = AppFlow(isSignedIn: true, lastDevice: livingRoom)
        flow.handle(.paired(bedroom))
        #expect(flow.screen == .remote(livingRoom))
        #expect(flow.lastDevice == livingRoom)
    }

    // MARK: - Paywall gate (ADR 0002)

    @Test func theGateCoversEveryScreenAfterSignIn() {
        var flow = AppFlow(isSignedIn: true, lastDevice: livingRoom)
        flow.isAccessAllowed = false
        #expect(flow.screen == .paywall)
        #expect(flow.route == .remote(livingRoom))
        flow.handle(.addTV)
        #expect(flow.screen == .paywall)
        flow.isAccessAllowed = true
        #expect(flow.screen == .setup)
    }

    @Test func theGateNeverBlocksSignIn() {
        var flow = AppFlow(isSignedIn: false, lastDevice: nil)
        flow.isAccessAllowed = false
        #expect(flow.screen == .welcome)
        flow.handle(.welcomeFinished)
        #expect(flow.screen == .signIn)
        flow.handle(.signedIn)
        #expect(flow.screen == .paywall)
    }

    @Test func signingOutFromBehindThePaywallWorks() {
        var flow = AppFlow(isSignedIn: true, lastDevice: livingRoom)
        flow.isAccessAllowed = false
        flow.handle(.signedOut)
        #expect(flow.screen == .welcome)
    }
}
