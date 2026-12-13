import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import RokuECP

/// Connecting, "Control by mobile apps", power and the state the controller publishes.
@Suite struct RokuECPControllerTests {
    static let rokuTVCapabilities: Set<Capability> = [
        .dpad, .touchpad, .mediaTransport, .keyboard, .volume, .mute, .power, .powerOn, .appList, .appLaunch,
        .appIcons, .deepLink, .inputList, .inputSwitch, .channel, .channelList,
    ]

    @Test func connectsToARokuTV() async throws {
        let tv = try FixtureTV()
        let controller = tv.controller()
        try await controller.connect(pairing: nil)
        let state = await controller.state
        #expect(state.connection == .connected)
        #expect(state.capabilities == Self.rokuTVCapabilities)
        let holdable: Set<RemoteKey> = [
            .up, .down, .left, .right, .volumeUp, .volumeDown, .channelUp, .channelDown, .rewind, .fastForward,
        ]
        #expect(state.holdableKeys == holdable)
        let basics: Set<RemoteKey> = [.select, .back, .home, .power, .mute]
        #expect(state.supportedKeys.isSuperset(of: holdable.union(basics)))
        let absent: Set<RemoteKey> = [.search, .digit1, .red, .menu, .stop, .pause, .buttonA]
        #expect(state.supportedKeys.isDisjoint(with: absent))
        #expect(state.volume == VolumeState(level: 23, isMuted: false))
        #expect(state.foregroundAppID == nil)
        #expect(await controller.controlMode == .enabled)
        // device-info first; the mode is known, so no icon probe.
        #expect(tv.log.first == "GET /query/device-info")
        let expected: Set<String> = [
            "GET /query/device-info", "GET /query/apps", "GET /query/active-app", "GET /query/tv-channels",
            "GET /query/audio-device",
        ]
        #expect(Set(tv.log) == expected)
    }

    @Test func streamingStickOffersWhatHDMICECAllows() async throws {
        let tv = try FixtureTV(.init(profile: .stick))
        let controller = tv.controller()
        try await controller.connect(pairing: nil)
        let state = await controller.state
        let expected: Set<Capability> = [
            .dpad, .touchpad, .mediaTransport, .keyboard, .volume, .mute, .power, .powerOn, .appList, .appLaunch,
            .appIcons, .deepLink,
        ]
        #expect(state.capabilities == expected)
        #expect(!state.supportedKeys.contains(.channelUp))
        #expect(state.volume == nil)
        // A player is not a TV, and Roku OS 15.2 has no audio-device query.
        let expectedLog: Set<String> = ["GET /query/device-info", "GET /query/apps", "GET /query/active-app"]
        #expect(Set(tv.log) == expectedLog)
        await #expect(throws: TVError.unsupported) { try await controller.inputs() }
        await #expect(throws: TVError.unsupported) { try await controller.channels() }
    }

    @Test func playerWithoutCECFlagsHasNoVolumeOrPower() async throws {
        let tv = try FixtureTV(.init(profile: .stick))
        let body = "<device-info><is-tv>false</is-tv><ecp-setting-mode>enabled</ecp-setting-mode></device-info>"
        tv.respond(to: "GET /query/device-info", with: .body(status: 200, body: body))
        let controller = tv.controller()
        try await controller.connect(pairing: nil)
        let state = await controller.state
        let hidden: Set<Capability> = [.volume, .mute, .power, .powerOn]
        #expect(state.capabilities.isDisjoint(with: hidden))
        tv.clearLog()
        await #expect(throws: TVError.unsupported) { try await controller.perform(.key(.volumeUp, .tap)) }
        await #expect(throws: TVError.unsupported) { try await controller.perform(.powerOff) }
        #expect(tv.log.isEmpty)
    }

    @Test func limitedModeFailsWithTheGuideAndIsTestedAgain() async throws {
        let tv = try FixtureTV(.init(mode: .limited))
        let controller = tv.controller()
        await #expect(throws: TVError.limitedMode) { try await controller.connect(pairing: nil) }
        let state = await controller.state
        #expect(state == ControllerState(connection: .failed(.limitedMode)))
        #expect(await controller.controlMode == .limited)
        // device-info says so: nothing is sent that the TV would refuse.
        #expect(tv.log == ["GET /query/device-info"])
        // The user switches the setting to Enabled; "Test again" connects.
        tv.setMode(.enabled)
        try await controller.connect(pairing: nil)
        #expect(await controller.state.connection == .connected)
        #expect(await controller.controlMode == .enabled)
    }

    @Test func disabledControlIsReportedAsLimitedMode() async throws {
        let tv = try FixtureTV(.init(mode: .disabled))
        let controller = tv.controller()
        await #expect(throws: TVError.limitedMode) { try await controller.connect(pairing: nil) }
        #expect(await controller.controlMode == .disabled)
        #expect(await controller.state.connection == .failed(.limitedMode))
    }

    @Test func bareForbiddenIsReportedAsLimitedMode() async throws {
        let tv = try FixtureTV()
        tv.respond(to: "GET /query/device-info", with: .fixture("device-info-hostname-host-header"))
        let controller = tv.controller()
        await #expect(throws: TVError.limitedMode) { try await controller.connect(pairing: nil) }
        #expect(await controller.controlMode == .unknown)
    }

    @Test func firmwareWithoutTheModeFieldIsProbed() async throws {
        let tv = try FixtureTV(.init(mode: .enabledWithoutModeField))
        let controller = tv.controller()
        try await controller.connect(pairing: nil)
        #expect(await controller.state.connection == .connected)
        #expect(await controller.controlMode == .enabled)
        // The probe reads the first app's icon, which changes nothing on the TV.
        #expect(tv.log.last == "GET /query/icon/12")
        #expect(!tv.log.contains { $0.hasPrefix("POST") })
    }

    @Test func firmwareWithoutTheModeFieldInLimitedMode() async throws {
        let tv = try FixtureTV(.init(mode: .limitedWithoutModeField))
        let controller = tv.controller()
        await #expect(throws: TVError.limitedMode) { try await controller.connect(pairing: nil) }
        #expect(await controller.controlMode == .limited)
        #expect(!tv.log.contains { $0.hasPrefix("POST") })
    }

    @Test func refusedIconProbeMeansLimitedMode() async throws {
        let tv = try FixtureTV(.init(mode: .enabledWithoutModeField))
        tv.respond(to: "GET /query/icon/12", with: .fixture("icon-limited"))
        let controller = tv.controller()
        await #expect(throws: TVError.limitedMode) { try await controller.connect(pairing: nil) }
        #expect(await controller.controlMode == .limited)
    }

    @Test func limitedModeDuringASessionHidesTheControls() async throws {
        let tv = try FixtureTV()
        let controller = tv.controller()
        try await controller.connect(pairing: nil)
        tv.setMode(.limited)
        await #expect(throws: TVError.limitedMode) { try await controller.perform(.key(.home, .tap)) }
        #expect(await controller.state == ControllerState(connection: .failed(.limitedMode)))
        #expect(await controller.controlMode == .limited)
        tv.setMode(.enabled)
        tv.clearLog()
        // The next command connects first.
        try await controller.perform(.key(.home, .tap))
        #expect(await controller.state.connection == .connected)
        #expect(tv.log.first == "GET /query/device-info")
        #expect(tv.log.last == "POST /keypress/Home")
    }

    @Test func aTVThatDoesNotAnswerIsAsleep() async throws {
        let tv = try FixtureTV()
        let controller = tv.controller()
        try await controller.connect(pairing: nil)
        tv.setMode(.unreachable)
        await #expect(throws: TVError.unreachable) { try await controller.perform(.key(.home, .tap)) }
        #expect(await controller.state.connection == .asleep)
        await #expect(throws: TVError.unreachable) { try await controller.connect(pairing: nil) }
        #expect(await controller.state.connection == .asleep)
        tv.setMode(.enabled)
        try await controller.connect(pairing: nil)
        #expect(await controller.state.connection == .connected)
    }

    @Test func malformedDeviceInfoFailsTheConnection() async throws {
        let tv = try FixtureTV()
        tv.respond(to: "GET /query/device-info", with: .body(status: 200, body: "<html><body>Error</body></html>"))
        let controller = tv.controller()
        let error = await #expect(throws: TVError.self) { try await controller.connect(pairing: nil) }
        #expect(error?.isProtocolViolation == true)
        guard case .failed(let failure) = await controller.state.connection else {
            Issue.record("Expected a failed connection")
            return
        }
        #expect(failure.isProtocolViolation)
    }

    @Test func invalidHostIsUnreachableWithoutARequest() async throws {
        let http = FakeHTTPClient { _ in HTTPResponse(status: 200) }
        let device = TVDevice(tvProtocol: .rokuECP, name: "Roku", host: "bad host/")
        let controller = RokuECPController(device: device, http: http)
        await #expect(throws: TVError.unreachable) { try await controller.connect(pairing: nil) }
        #expect(http.requests.isEmpty)
    }

    @Test func ipv6HostsAreBracketedAndPortsKept() async throws {
        let http = FakeHTTPClient { _ in throw TransportError.connectionRefused }
        let device = TVDevice(tvProtocol: .rokuECP, name: "Roku", host: "fd00::1", port: 8_061)
        let controller = RokuECPController(device: device, http: http)
        await #expect(throws: TVError.connectionRefused) { try await controller.connect(pairing: nil) }
        #expect(http.requests.first?.url.absoluteString == "http://[fd00::1]:8061/query/device-info")
        #expect(await controller.state.connection == .asleep)
    }

    @Test(.timeLimit(.minutes(1)))
    func publishesEachStateChange() async throws {
        let tv = try FixtureTV()
        let controller = tv.controller()
        let updates = await controller.stateUpdates()
        try await controller.connect(pairing: nil)
        var connections: [ConnectionState] = []
        for await state in updates {
            connections.append(state.connection)
            if state.connection == .connected {
                break
            }
        }
        #expect(connections.first == .disconnected)
        #expect(connections.contains(.connecting))
        #expect(connections.last == .connected)
    }

    @Test func refreshedDeviceCarriesTheTVsOwnData() async throws {
        let tv = try FixtureTV()
        let controller = tv.controller()
        #expect(await controller.refreshedDevice() == nil)
        try await controller.connect(pairing: nil)
        let refreshed = await controller.refreshedDevice()
        let device = try #require(refreshed)
        #expect(device.name == "Living Room & Den")
        #expect(device.manufacturer == "Roku")
        #expect(device.model == "Roku TV")
        #expect(device.macAddress == MACAddress("02:1a:2b:3c:4d:5e"))
        let hardwareIDs: Set<String> = ["uuid:roku:ecp:X01900ABC123"]
        #expect(device.hardwareIDs == hardwareIDs)
        #expect(device.capabilities == Self.rokuTVCapabilities)
        #expect(device.host == FixtureTV.host)
        #expect(device.id == controller.device.id)
    }

    @Test func powerKeyFollowsThePowerMode() async throws {
        let tv = try FixtureTV(.init(isStandby: true))
        let controller = tv.controller()
        try await controller.connect(pairing: nil)
        tv.clearLog()
        // Standby (power-mode Ready): the power key turns the TV on.
        try await controller.perform(.key(.power, .tap))
        #expect(tv.log == ["GET /query/device-info", "POST /keypress/PowerOn"])
        tv.setStandby(false)
        tv.clearLog()
        try await controller.perform(.key(.power, .tap))
        #expect(tv.log == ["GET /query/device-info", "POST /keypress/PowerOff"])
        tv.clearLog()
        try await controller.perform(.powerOn)
        try await controller.perform(.key(.powerOff, .tap))
        #expect(tv.log == ["POST /keypress/PowerOn", "POST /keypress/PowerOff"])
    }

    @Test func adapterMakesARokuController() {
        let device = TVDevice(tvProtocol: .rokuECP, name: "Roku", host: FixtureTV.host)
        let dependencies = AdapterDependencies(
            webSockets: FakeWebSocketConnector { _ in throw TransportError.unsupportedOnThisPlatform },
            http: FakeHTTPClient { _ in HTTPResponse(status: 200) },
            streams: FakeStreamConnector { _ in throw TransportError.unsupportedOnThisPlatform },
            datagrams: FakeDatagramSender(),
            clientIdentities: FakeClientIdentityProvider { _, _ in throw TransportError.unsupportedOnThisPlatform },
            credentials: InMemoryCredentialStore(),
            clientName: "Telemote"
        )
        let controller = RokuECPAdapter.makeController(for: device, dependencies: dependencies)
        #expect(controller is RokuECPController)
        #expect(controller.device == device)
        #expect(RokuECPAdapter.tvProtocol == .rokuECP)
    }
}
