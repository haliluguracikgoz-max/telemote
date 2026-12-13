import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import LGWebOS

@Suite("LG connection", .timeLimit(.minutes(1)))
struct LGConnectionTests {
    static let webOS26Capabilities: Set<Capability> = [
        .volume, .mute, .power, .keyboard, .dpad, .numberPad, .mediaTransport, .colorKeys, .channel, .pointer,
        .touchpad, .absoluteVolume, .screenOff, .appList, .appLaunch, .deepLink, .appIcons, .inputList,
        .inputSwitch, .channelList,
    ]

    static let pointerKeys: Set<RemoteKey> = [
        .up, .down, .left, .right, .select, .back, .home, .menu, .exit, .info, .guide, .volumeUp, .volumeDown,
        .mute, .channelUp, .channelDown, .power, .powerOff, .digit0, .digit1, .digit2, .digit3, .digit4, .digit5,
        .digit6, .digit7, .digit8, .digit9, .play, .pause, .stop, .rewind, .fastForward, .record, .red, .green,
        .yellow, .blue, .input, .captions, .settings,
    ]

    @Test func adapterMakesAnLGController() throws {
        let tv = try FakeLGTV()
        let controller = LGWebOSAdapter.makeController(for: FakeLGTV.device(), dependencies: tv.dependencies())
        #expect(controller is LGWebOSController)
        #expect(controller.device.id == FakeLGTV.deviceID)
        #expect(LGWebOSAdapter.tvProtocol == .lgWebOS)
    }

    @Test func connectsWithTheStoredKey() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        #expect(await controller.state.connection == .connected)
        let request = try #require(tv.connector.requests.first)
        #expect(request.url.absoluteString == "wss://192.168.1.50:3001/")
        #expect(request.trust == .trustOnFirstUse(pinnedSHA256: FakeLGTV.pin))
        #expect(request.headers.isEmpty)
        let register = try #require(tv.core.frames(ofType: "register").first)
        #expect(try register == LGFixtures.request("handshake.json", "register.client-key-reuse"))
        #expect(tv.core.frames(ofType: "hello").count == 1)
    }

    @Test func reportsWhatTheTVOffers() async throws {
        let (_, controller) = try await FakeLGTV.connected()
        let state = await controller.state
        #expect(state.capabilities == Self.webOS26Capabilities)
        #expect(state.supportedKeys == Self.pointerKeys)
        #expect(state.holdableKeys.isEmpty)
        #expect(state.volume == VolumeState(level: 9, isMuted: false))
        #expect(state.foregroundAppID == LGForegroundApp.liveTV)
        #expect(!state.isTextInputFocused)
    }

    @Test func aKnownMACAddressAddsPowerOn() async throws {
        let device = FakeLGTV.device(macAddress: LGFixtures.wiredMAC)
        let (_, controller) = try await FakeLGTV.connected(device: device)
        let state = await controller.state
        #expect(state.capabilities.contains(.powerOn))
        #expect(state.supportedKeys.contains(.powerOn))
    }

    @Test func reportsTheModelAndAWakeAddress() async throws {
        let (_, controller) = try await FakeLGTV.connected()
        let refreshed = try #require(await controller.refreshedDevice())
        #expect(refreshed.model == "OLED65C25LB")
        #expect(refreshed.macAddress == MACAddress(LGFixtures.wiredMAC))
        #expect(refreshed.capabilities == Self.webOS26Capabilities)
        #expect(refreshed.name == FakeLGTV.device().name)
    }

    @Test func keepsTheWakeAddressChosenBefore() async throws {
        let device = FakeLGTV.device(macAddress: LGFixtures.wifiMAC)
        let (_, controller) = try await FakeLGTV.connected(device: device)
        let refreshed = try #require(await controller.refreshedDevice())
        #expect(refreshed.macAddress == MACAddress(LGFixtures.wifiMAC))
        await controller.disconnect()
        #expect(await controller.refreshedDevice() == nil)
    }

    @Test func remembersTheWakeAddresses() async throws {
        let (tv, _) = try await FakeLGTV.connected()
        let credentials = try #require(await tv.credentials)
        #expect(credentials.extras[LGCredentialKey.macAddresses] == "\(LGFixtures.wiredMAC),\(LGFixtures.wifiMAC)")
        #expect(credentials.clientKey == LGFixtures.clientKey)
    }

    @Test func fallsBackToPlainWebSocketsForOldTVs() async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.refusesSecurePort = true
        let tv = try FakeLGTV(options)
        let controller = tv.controller()
        try await controller.connect(pairing: RecordingPairing())
        let urls = tv.core.urls.prefix(2).map(\.absoluteString)
        #expect(urls == ["wss://192.168.1.50:3001/", "ws://192.168.1.50:3000/"])
        let credentials = try #require(await tv.credentials)
        #expect(credentials.clientKey == FakeLGTV.issuedKey)
        #expect(credentials.pinnedCertificateSHA256 == nil)
        #expect(credentials.extras[LGCredentialKey.transport] == nil)
    }

    @Test func neverFallsBackForATVSeenOverTLS() async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.refusesSecurePort = true
        let tv = try FakeLGTV(options, credentials: FakeLGTV.paired())
        let controller = tv.controller()
        await #expect(throws: TVError.connectionRefused) {
            try await controller.connect(pairing: nil)
        }
        #expect(tv.core.urls.map(\.absoluteString) == ["wss://192.168.1.50:3001/"])
        #expect(await controller.state.connection == .failed(.connectionRefused))
    }

    @Test func connectsOnlyToLocalAddresses() async throws {
        let tv = try FakeLGTV(credentials: FakeLGTV.paired())
        let controller = tv.controller(device: FakeLGTV.device(host: "203.0.113.7"))
        await #expect(throws: TVError.untrustedHost) {
            try await controller.connect(pairing: nil)
        }
        #expect(tv.connector.requests.isEmpty)
    }

    @Test func usesTheTLSPortDiscoveryFound() async throws {
        let tv = try FakeLGTV(credentials: FakeLGTV.paired())
        for port in [3_000, nil, 3_443] {
            let controller = tv.controller(device: FakeLGTV.device(port: port))
            try await controller.connect(pairing: nil)
            await controller.disconnect()
        }
        let mains = tv.core.urls.map(\.absoluteString).filter { !$0.contains("netinput") }
        #expect(mains == ["wss://192.168.1.50:3001/", "wss://192.168.1.50:3001/", "wss://192.168.1.50:3443/"])
    }

    @Test func retriesWhileTheTVBoots() async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.booting = 2
        var timing = LGTiming()
        timing.bootRetryDelay = .milliseconds(10)
        let (tv, controller) = try await FakeLGTV.connected(options, timing: timing)
        #expect(await controller.state.connection == .connected)
        #expect(tv.core.mainCount == 3)
        #expect(tv.core.frames(ofType: "register").count == 3)
    }

    @Test func givesUpOnATVThatKeepsBooting() async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.booting = 100
        var timing = LGTiming()
        timing.bootRetryDelay = .milliseconds(10)
        timing.bootRetries = 2
        let tv = try FakeLGTV(options, credentials: FakeLGTV.paired())
        let controller = tv.controller(timing: timing)
        await #expect(throws: TVError.connectionRefused) {
            try await controller.connect(pairing: nil)
        }
        #expect(tv.core.mainCount == 3)
        #expect(await tv.credentials == FakeLGTV.paired())
    }
}

@Suite("LG connection lifecycle", .timeLimit(.minutes(1)))
struct LGLifecycleTests {
    @Test func reportsADroppedConnection() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        tv.core.drop()
        let state = await waitForState(controller) { $0.connection == .disconnected }
        #expect(state?.capabilities.isEmpty == true)
        #expect(tv.core.latestPointer?.closed == true)
        await #expect(throws: TVError.unreachable) {
            try await controller.perform(.key(.volumeUp, .tap))
        }
    }

    @Test func reconnectsAndSubscribesAgain() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        tv.core.drop()
        _ = await waitForState(controller) { $0.connection == .disconnected }
        try await controller.connect(pairing: nil)
        #expect(await controller.state.connection == .connected)
        #expect(tv.core.mainCount == 2)
        #expect(tv.core.requests(LGURI.getVolume).count == 2)
        #expect(tv.core.pointerCount == 2)
    }

    @Test func connectingTwiceKeepsTheConnection() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        try await controller.connect(pairing: nil)
        #expect(tv.core.mainCount == 1)
    }

    @Test func disconnectClosesBothSockets() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        await controller.disconnect()
        #expect(await controller.state.connection == .disconnected)
        #expect(tv.core.latestMain?.closed == true)
        #expect(tv.core.latestPointer?.closed == true)
        await #expect(throws: TVError.unreachable) {
            _ = try await controller.apps()
        }
    }

    @Test func pingsATVThatAnswers() async throws {
        var timing = LGTiming()
        timing.keepAliveInterval = .milliseconds(50)
        // Long enough that a busy test runner cannot make the TV look silent.
        timing.keepAliveTimeout = .seconds(30)
        let (tv, controller) = try await FakeLGTV.connected(timing: timing)
        let before = tv.core.requests(LGURI.getPowerState).count
        while tv.core.requests(LGURI.getPowerState).count < before + 2 {
            try await Task.sleep(for: .milliseconds(20))
        }
        #expect(await controller.state.connection == .connected)
        #expect(tv.core.latestMain?.closed == false)
    }

    /// Whether a ping went out first depends on scheduling (the silence check comes before the
    /// ping); `pingsATVThatAnswers` covers the pings.
    @Test func closesASilentConnection() async throws {
        var timing = LGTiming()
        timing.keepAliveInterval = .milliseconds(50)
        timing.keepAliveTimeout = .milliseconds(200)
        let (tv, controller) = try await FakeLGTV.connected(timing: timing)
        tv.core.update { $0.silentURIs = [LGURI.getPowerState] }
        let state = await waitForState(controller) { $0.connection == .disconnected }
        #expect(state != nil)
        #expect(tv.core.latestMain?.closed == true)
    }

    /// The TV accepted the key when registering, so a later "not registered" is no refusal of it:
    /// the link ends like a drop, the key stays, and the reconnect's `register` decides.
    @Test func aRequestThatIsNotRegisteredKeepsTheKey() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        let before = await tv.credentials
        let notRegistered = try LGFixtures.reply("errors.json", "401.not-registered")
        tv.core.update { $0.replies[LGURI.volumeUp] = notRegistered }
        await #expect(throws: TVError.unreachable) {
            try await controller.perform(.key(.volumeUp, .tap))
        }
        #expect(await controller.state.connection == .disconnected)
        #expect(tv.core.latestMain?.closed == true)
        #expect(await tv.credentials == before)
        try await controller.connect(pairing: nil)
        #expect(await controller.state.connection == .connected)
        #expect(await tv.credentials == before)
    }

    @Test func needsAConnectionForCommands() async throws {
        let tv = try FakeLGTV(credentials: FakeLGTV.paired())
        let controller = tv.controller()
        await #expect(throws: TVError.unreachable) {
            try await controller.perform(.key(.home, .tap))
        }
        await #expect(throws: TVError.unreachable) {
            _ = try await controller.inputs()
        }
        #expect(tv.connector.requests.isEmpty)
    }
}
