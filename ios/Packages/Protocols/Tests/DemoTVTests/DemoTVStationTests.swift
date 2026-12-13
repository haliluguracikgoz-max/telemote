import Foundation
import RemoteCore
import Testing

@testable import DemoTV

@Suite("Demo TV station", .timeLimit(.minutes(1)))
struct DemoTVStationTests {
    private let demo = DemoTVController.makeDevice(name: "Demo TV")
    private let second = TVDevice(
        id: DeviceID(rawValue: "demo-second"),
        tvProtocol: .demo,
        name: "Second Demo TV",
        host: "demo.invalid"
    )

    @Test func theAdapterServesTheDemoProtocol() {
        #expect(DemoTVAdapter.tvProtocol == .demo)
        let shared = DemoTVStation.shared.controller(for: demo)
        #expect(DemoTVStation.shared.controller(for: demo) === shared)
    }

    @Test func keepsOneDemoTVPerDevice() {
        let station = DemoTVStation()
        let first = station.controller(for: demo)
        #expect(station.controller(for: demo) === first)
        #expect(station.controller(for: second) !== first)
        #expect(first.device == demo)
    }

    @Test func namesReachDemoTVsMadeBeforeAndAfter() async {
        let station = DemoTVStation()
        let early = station.controller(for: demo)
        await station.useNames(Fixtures.names)
        let earlyNames = await early.screen.names
        #expect(earlyNames == Fixtures.names)
        let late = station.controller(for: second)
        let lateNames = await late.screen.names
        #expect(lateNames == Fixtures.names)
    }

    @Test func newNamesReachTheScreen() async {
        let controller = DemoTVController(device: demo, names: DemoTVNames())
        var screens = controller.screenUpdates().makeAsyncIterator()
        let initial = await screens.next()
        #expect(initial?.names.name(of: DemoApp.music) == "music")
        await controller.setNames(Fixtures.names)
        let renamed = await screens.next()
        #expect(renamed?.names.name(of: DemoApp.music) == "Müzik")
        await controller.setNames(Fixtures.names)
        let unchanged = await controller.screen.names
        #expect(unchanged == Fixtures.names)
    }

    @Test func searchUsesTheNewNames() async throws {
        let controller = DemoTVController(device: demo, names: DemoTVNames())
        try await controller.connect(pairing: nil)
        await controller.setNames(Fixtures.names)
        try await controller.perform(.launchApp(id: DemoApp.search.rawValue, deepLink: nil))
        try await controller.perform(.text("müz"))
        let results = await controller.screen.searchResults
        #expect(results == [.music])
    }
}
