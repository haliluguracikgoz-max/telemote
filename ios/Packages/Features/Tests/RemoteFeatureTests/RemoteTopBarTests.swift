import Foundation
import RemoteCore
import Testing

@testable import RemoteFeature

@MainActor
@Suite("Remote top bar", .timeLimit(.minutes(1)))
struct RemoteTopBarTests: RemoteModelTesting {
    let sink = RecordingSink()
    let scheduler = ManualScheduler()

    @Test func theTVMenuListsTheSavedTVsInTheirOrder() {
        let model = makeModel()
        model.savedTVs = [Fixtures.wakeableDevice, Fixtures.device]
        #expect(model.tvChoices.map(\.id) == [Fixtures.wakeableDevice.id, Fixtures.device.id])
        #expect(model.selectedTVID == Fixtures.device.id)
    }

    @Test func theTVMenuShowsThisTVAsItIsNow() {
        var renamed = Fixtures.device
        renamed.customName = "Den"
        let model = makeModel(device: renamed)
        model.savedTVs = [Fixtures.wakeableDevice, Fixtures.device]
        #expect(model.tvChoices.last?.displayName == "Den")
    }

    @Test func aTVThatIsNotSavedComesFirst() {
        let model = makeModel()
        #expect(model.tvChoices == [Fixtures.device])
        model.savedTVs = [Fixtures.wakeableDevice]
        #expect(model.tvChoices == [Fixtures.device, Fixtures.wakeableDevice])
    }

    @Test func pickingAnotherTVSwitchesToIt() {
        let routes = RouteRecorder()
        let model = makeModel()
        model.savedTVs = [Fixtures.device, Fixtures.wakeableDevice]
        model.onRoute = { routes.record($0) }
        model.selectTV(Fixtures.wakeableDevice.id)
        #expect(routes.routes == [.switchTV(Fixtures.wakeableDevice)])
    }

    @Test func aPickerSelectionSwitchesButFollowsThisTV() {
        let routes = RouteRecorder()
        let model = makeModel()
        model.savedTVs = [Fixtures.device, Fixtures.wakeableDevice]
        model.onRoute = { routes.record($0) }
        model.selectedTVID = Fixtures.wakeableDevice.id
        #expect(routes.routes == [.switchTV(Fixtures.wakeableDevice)])
        #expect(model.selectedTVID == Fixtures.device.id)
    }

    @Test func pickingThisTVOrAnUnsavedOneDoesNothing() {
        let routes = RouteRecorder()
        let model = makeModel()
        model.savedTVs = [Fixtures.device]
        model.onRoute = { routes.record($0) }
        model.selectTV(Fixtures.device.id)
        model.selectTV(Fixtures.wakeableDevice.id)
        #expect(routes.routes.isEmpty)
    }

    @Test func addsATVAndOpensSettingsWithoutTouchingTheTV() async {
        let routes = RouteRecorder()
        let model = makeModel(connection: .failed(.unreachable))
        model.onRoute = { routes.record($0) }
        model.addTV()
        model.openSettings()
        #expect(routes.routes == [.addTV, .settings])
        #expect(await sink.calls.isEmpty)
    }
}
