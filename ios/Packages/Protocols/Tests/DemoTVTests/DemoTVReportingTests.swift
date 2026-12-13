import Foundation
import RemoteCore
import Testing

@testable import DemoTV

/// Commands and the names they leave in `DemoTVState.lastCommand`.
private let commandNames: [(Command, String)] = [
    (.key(.channelUp, .down), "key.channelUp"),
    (.setVolume(30), "setVolume.30"),
    (.setMute(true), "setMute.true"),
    (.switchInput(id: "hdmi1"), "switchInput.hdmi1"),
    (.openChannel(id: "news"), "openChannel.news"),
    (.deleteBackward(count: 2), "deleteBackward"),
    (.submitText, "submitText"),
    (.powerOff, "powerOff"),
    (.pointerClick, "pointerClick"),
]

@Suite("Demo TV reporting", .timeLimit(.minutes(1)))
struct DemoTVReportingTests {
    @Test func remembersTheLastCommandWithoutTheTypedText() throws {
        var tv = DemoTVState.make()
        #expect(tv.lastCommand == nil)
        try tv.send(.volumeUp)
        #expect(tv.lastCommand == "key.volumeUp")
        try tv.perform(.launchApp(id: DemoApp.search.rawValue, deepLink: nil), at: Fixtures.start)
        #expect(tv.lastCommand == "launchApp.search")
        try tv.perform(.text("living room"), at: Fixtures.start)
        #expect(tv.lastCommand == "text")
    }

    @Test(arguments: commandNames)
    func namesEveryCommand(command: Command, name: String) {
        #expect(command.demoName == name)
    }

    @Test func anIgnoredCommandIsStillTheLastOne() throws {
        var tv = DemoTVState.make()
        try tv.send(.power)
        try tv.send(.home)
        #expect(!tv.isOn)
        #expect(tv.lastCommand == "key.home")
    }

    @Test func aCancelledConnectThrowsAndStaysDisconnected() async {
        let controller = DemoTVController(device: DemoTVController.makeDevice(name: "Demo TV"), names: Fixtures.names)
        let result = await Task {
            withUnsafeCurrentTask { task in
                if let task {
                    task.cancel()
                }
            }
            try await controller.connect(pairing: nil)
        }.result
        #expect(throws: TVError.cancelled) { try result.get() }
        #expect(await controller.state.connection == .disconnected)
        await #expect(throws: TVError.unreachable) {
            try await controller.perform(.key(.home, .tap))
        }
    }
}
