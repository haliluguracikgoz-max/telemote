import Foundation
import RemoteCore
import Testing
import Transport

@testable import RokuECP

/// What the session manager relies on: the controller never connects on its own, a drop publishes
/// `.disconnected` and a refusal `.failed(.limitedMode)`, `connect` honours task cancellation, and
/// `disconnect` ends a `connect` still running.
@Suite struct RokuECPSessionRulesTests {
    @Test func commandsListsAndQueriesNeedAConnection() async throws {
        let tv = try FixtureTV()
        let controller = tv.controller()
        await #expect(throws: TVError.unreachable) { try await controller.perform(.key(.home, .tap)) }
        await #expect(throws: TVError.unreachable) { try await controller.apps() }
        await #expect(throws: TVError.unreachable) { try await controller.inputs() }
        await #expect(throws: TVError.unreachable) { try await controller.channels() }
        await #expect(throws: TVError.unreachable) { try await controller.iconData(forApp: "12") }
        await #expect(throws: TVError.unreachable) { try await controller.activeApp() }
        await #expect(throws: TVError.unreachable) { try await controller.mediaPlayer() }
        #expect(tv.log.isEmpty)
        #expect(await controller.state.connection == .disconnected)
    }

    @Test func aTVThatStopsAnsweringDropsTheConnection() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        tv.setMode(.unreachable)
        await #expect(throws: TVError.unreachable) { try await controller.perform(.key(.home, .tap)) }
        // A drop, not a failure: the session manager reconnects, or offers Wake TV.
        #expect(await controller.state.connection == .disconnected)
        await #expect(throws: TVError.unreachable) { try await controller.perform(.key(.home, .tap)) }
        await #expect(throws: TVError.unreachable) { try await controller.connect(pairing: nil) }
        #expect(await controller.state.connection == .disconnected)
        tv.setMode(.enabled)
        try await controller.connect(pairing: nil)
        #expect(await controller.state.connection == .connected)
    }

    @Test func limitedModeDuringASessionHidesTheControls() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        tv.setMode(.limited)
        await #expect(throws: TVError.limitedMode) { try await controller.perform(.key(.home, .tap)) }
        #expect(await controller.state == ControllerState(connection: .failed(.limitedMode)))
        #expect(await controller.controlMode == .limited)
        // Nothing goes out until a new connection (the session manager re-tests on foreground).
        tv.clearLog()
        await #expect(throws: TVError.unreachable) { try await controller.perform(.key(.home, .tap)) }
        #expect(tv.log.isEmpty)
        tv.setMode(.enabled)
        try await controller.connect(pairing: nil)
        try await controller.perform(.key(.home, .tap))
        #expect(await controller.state.connection == .connected)
        #expect(tv.log.first == "GET /query/device-info")
        #expect(tv.log.last == "POST /keypress/Home")
    }

    @Test(.timeLimit(.minutes(1)))
    func connectHonoursCancellation() async throws {
        let tv = try FixtureTV(.init(latency: .seconds(30)))
        let controller = tv.controller()
        let connecting = Task {
            try await controller.connect(pairing: nil)
        }
        while tv.log.isEmpty {
            try await Task.sleep(for: .milliseconds(2))
        }
        connecting.cancel()
        await #expect(throws: TVError.cancelled) { try await connecting.value }
        #expect(await controller.state.connection == .disconnected)
        #expect(tv.log == ["GET /query/device-info"])
    }

    @Test(.timeLimit(.minutes(1)))
    func disconnectEndsARunningConnect() async throws {
        let tv = try FixtureTV(.init(latency: .seconds(30)))
        let controller = tv.controller()
        let connecting = Task {
            try await controller.connect(pairing: nil)
        }
        while tv.log.isEmpty {
            try await Task.sleep(for: .milliseconds(2))
        }
        await controller.disconnect()
        await #expect(throws: TVError.cancelled) { try await connecting.value }
        #expect(await controller.state == ControllerState(connection: .disconnected))
        #expect(tv.log == ["GET /query/device-info"])
    }

    @Test func aConnectAfterDisconnectStartsAfresh() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        await controller.disconnect()
        await #expect(throws: TVError.unreachable) { try await controller.perform(.key(.home, .tap)) }
        try await controller.connect(pairing: nil)
        try await controller.perform(.key(.home, .tap))
        #expect(tv.log.last == "POST /keypress/Home")
    }
}
