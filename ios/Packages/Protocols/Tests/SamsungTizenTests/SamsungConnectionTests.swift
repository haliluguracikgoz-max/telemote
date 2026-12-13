import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import SamsungTizen

/// The channel URLs the fake TV sees (client name "Telemote").
private enum ChannelURL {
    static let path = "/api/v2/channels/samsung.remote.control?name=VGVsZW1vdGU%3D"
    static let secure = "wss://192.168.1.20:8002" + path
    static let plain = "ws://192.168.1.20:8001" + path
}

@Suite("Samsung pairing", .timeLimit(.minutes(1)))
struct SamsungPairingTests {
    @Test func pairsThroughTheAllowPrompt() async throws {
        let tv = try SamsungTestTV()
        let controller = tv.controller
        let pairing = tv.pairing
        let connect = try SamsungFixtures.tvFrame("ws-connect-token-new", event: "ms.channel.connect")
        let task = Task { try await controller.connect(pairing: pairing) }
        let socket = try await tv.socket()
        try await tv.waitForSleepers(1)
        tv.clock.advance(by: SamsungTiming.promptShown)
        try await tv.waitForConnection(.pairing(.acceptOnTV))
        socket.receive(.text(connect))
        try await tv.finish(task)
        #expect(await controller.state.connection == .connected)
        #expect(await pairing.prompts == [.acceptOnTV])
        #expect(await pairing.finishCount == 1)
        let stored = try #require(try await tv.storedCredentials())
        #expect(stored.token == SamsungTestTV.token)
        #expect(stored.pinnedCertificateSHA256 == SamsungTestTV.certificate.sha256)
        #expect(stored.extras == ["paired": "1", "mac": SamsungTestTV.mac])
        let request = try #require(tv.connector.requests.first)
        #expect(request.url.absoluteString == ChannelURL.secure)
        #expect(request.trust == .trustOnFirstUse(pinnedSHA256: nil))
        #expect(request.idleTimeout == SamsungTiming.channelIdle)
        let probe = try SamsungMessages.installedAppsRequest()
        #expect(socket.sentText == [probe])
    }

    @Test func reconnectsWithTheStoredTokenAndPin() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        try await tv.connectPaired()
        #expect(await tv.controller.state.connection == .connected)
        let request = try #require(tv.connector.requests.first)
        #expect(request.url.absoluteString == ChannelURL.secure + "&token=48213750")
        #expect(request.trust == .trustOnFirstUse(pinnedSHA256: SamsungTestTV.certificate.sha256))
        #expect(try await tv.storedCredentials() == SamsungTestTV.pairedCredentials)
        #expect(await tv.pairing.prompts.isEmpty)
    }

    @Test func storesARotatedToken() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        try await tv.connectPaired(fixture: "ws-connect-token-rotated")
        #expect(try await tv.storedCredentials()?.token == SamsungTestTV.rotatedToken)
    }

    @Test func aDeniedPromptIsRejected() async throws {
        let tv = try SamsungTestTV()
        let controller = tv.controller
        let pairing = tv.pairing
        let denial = try SamsungFixtures.tvFrame("ws-unauthorized-deny", event: "ms.channel.unauthorized")
        let task = Task { try await controller.connect(pairing: pairing) }
        let socket = try await tv.socket()
        try await tv.waitForSleepers(1)
        tv.clock.advance(by: SamsungTiming.promptShown)
        try await tv.waitForConnection(.pairing(.acceptOnTV))
        socket.receive(.text(denial))
        await #expect(throws: TVError.pairingRejected) {
            try await tv.finish(task)
        }
        #expect(await controller.state.connection == .failed(.pairingRejected))
        #expect(socket.closed)
        #expect(try await tv.storedCredentials() == nil)
        #expect(await pairing.finishCount == 1)
    }

    @Test func anUnansweredPromptTimesOut() async throws {
        let tv = try SamsungTestTV()
        let controller = tv.controller
        let pairing = tv.pairing
        let task = Task { try await controller.connect(pairing: pairing) }
        try await tv.waitForSleepers(1)
        tv.clock.advance(by: SamsungTiming.promptShown)
        try await tv.waitForSleepers(1)
        tv.clock.advance(by: SamsungTiming.pairing)
        await #expect(throws: TVError.pairingTimedOut) {
            try await tv.finish(task)
        }
        #expect(await controller.state.connection == .failed(.pairingTimedOut))
    }

    @Test func anInstantTimeoutShowsNoPrompt() async throws {
        let tv = try SamsungTestTV()
        let controller = tv.controller
        let pairing = tv.pairing
        let timeout = try SamsungFixtures.tvFrame("ws-timeout-instant", event: "ms.channel.timeOut")
        let task = Task { try await controller.connect(pairing: pairing) }
        try await tv.socket().receive(.text(timeout))
        await #expect(throws: TVError.pairingTimedOut) {
            try await tv.finish(task)
        }
        #expect(await pairing.prompts.isEmpty)
    }

    @Test func aSocketClosedBeforeTheResultMeansAccessDenied() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let controller = tv.controller
        let task = Task { try await controller.connect(pairing: nil) }
        try await tv.socket().close()
        await #expect(throws: TVError.pairingRejected) {
            try await tv.finish(task)
        }
    }

    @Test func aFloodOfEventsBeforeTheResultFails() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        await #expect(throws: TVError.protocolViolation("No pairing result")) {
            try await tv.connectPaired(fixture: "ws-connect-pre-event-flood")
        }
        #expect(try await tv.socket().closed)
    }

    @Test func pairingNeedsAScreenBeforeAnyNetworkAccess() async throws {
        let tv = try SamsungTestTV()
        await #expect(throws: TVError.pairingRequired) {
            try await tv.controller.connect(pairing: nil)
        }
        #expect(tv.http.requests.isEmpty)
        #expect(tv.socketCount == 0)
    }

    @Test func aPromptWithoutAScreenNeedsPairing() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let controller = tv.controller
        let task = Task { try await controller.connect(pairing: nil) }
        try await tv.waitForSleepers(1)
        tv.clock.advance(by: SamsungTiming.promptShown)
        await #expect(throws: TVError.pairingRequired) {
            try await tv.finish(task)
        }
        #expect(try await tv.socket().closed)
    }
}

@Suite("Samsung connection", .timeLimit(.minutes(1)))
struct SamsungConnectionTests {
    @Test func setsWithoutTokensUsePort8001() async throws {
        let tv = try SamsungTestTV(info: "rest-device-info-2016")
        let controller = tv.controller
        let pairing = tv.pairing
        let frames = try SamsungFixtures.handshakeFrames(SamsungFixtures.load("ws-connect-port8001"))
        let task = Task { try await controller.connect(pairing: pairing) }
        let socket = try await tv.socket()
        for frame in frames {
            socket.receive(.text(frame))
        }
        try await tv.finish(task)
        #expect(tv.connector.requests.map(\.url.absoluteString) == [ChannelURL.plain])
        let stored = try #require(try await tv.storedCredentials())
        #expect(stored.token == nil)
        #expect(stored.pinnedCertificateSHA256 == nil)
        #expect(stored.extras["paired"] == "1")
    }

    @Test func fallsBackToPort8001WhenPort8002Fails() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        tv.configuration.update { $0.secureFailure = .connectionRefused }
        try await tv.connectPaired(fixture: "ws-connect-port8001")
        let urls = tv.connector.requests.map(\.url.absoluteString)
        #expect(urls == [ChannelURL.secure + "&token=48213750", ChannelURL.plain])
        #expect(await tv.controller.state.connection == .connected)
        #expect(try await tv.storedCredentials() == SamsungTestTV.pairedCredentials)
    }

    @Test func aChangedCertificateStopsTheConnection() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let other = PeerCertificate(der: Data([0x30, 0x00]), sha256: Data(repeating: 0xCD, count: 32))
        tv.configuration.update { $0.certificate = other }
        await #expect(throws: TVError.certificateChanged) {
            try await tv.controller.connect(pairing: nil)
        }
        #expect(tv.connector.requests.count == 1)
        #expect(try await tv.socket().closed)
        #expect(await tv.controller.state.connection == .failed(.certificateChanged))
    }

    @Test func encryptedSeriesAreUnsupported() async throws {
        let tv = try SamsungTestTV(
            info: "rest-device-info-2015-unsupported",
            credentials: SamsungTestTV.pairedCredentials
        )
        await #expect(throws: TVError.unsupported) {
            try await tv.controller.connect(pairing: nil)
        }
        #expect(tv.socketCount == 0)
        #expect(await tv.controller.state.connection == .failed(.unsupported))
    }

    @Test func aTVInStandbyCountsAsAsleep() async throws {
        let tv = try SamsungTestTV(
            info: "rest-device-info-2020-standby",
            credentials: SamsungTestTV.pairedCredentials
        )
        await #expect(throws: TVError.unreachable) {
            try await tv.controller.connect(pairing: nil)
        }
        #expect(tv.socketCount == 0)
        #expect(await tv.controller.state.connection == .asleep)
        #expect(await tv.controller.state.capabilities == [.powerOn])
    }

    @Test func anUnreachableTVCountsAsAsleep() async throws {
        let tv = try SamsungTestTV(info: nil, credentials: SamsungTestTV.pairedCredentials)
        await #expect(throws: TVError.timedOut) {
            try await tv.controller.connect(pairing: nil)
        }
        #expect(tv.http.requests.count == SamsungTiming.deviceInfoAttempts)
        #expect(await tv.controller.state.connection == .asleep)
    }

    @Test func concurrentConnectsShareOneAttempt() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let controller = tv.controller
        let frames = try SamsungFixtures.handshakeFrames(SamsungFixtures.load("ws-connect-token-reuse"))
        let first = Task { try await controller.connect(pairing: nil) }
        let socket = try await tv.socket()
        let second = Task { try await controller.connect(pairing: nil) }
        for frame in frames {
            socket.receive(.text(frame))
        }
        try await tv.finish(first)
        try await tv.finish(second)
        #expect(tv.socketCount == 1)
    }

    @Test func disconnectClosesTheChannel() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired()
        await tv.controller.disconnect()
        #expect(socket.closed)
        #expect(await tv.controller.state.connection == .disconnected)
        await #expect(throws: TVError.unreachable) {
            try await tv.controller.perform(.key(.home, .tap))
        }
        try await tv.connectPaired()
        #expect(tv.socketCount == 2)
    }

    @Test func disconnectCancelsAPairingInProgress() async throws {
        let tv = try SamsungTestTV()
        let controller = tv.controller
        let pairing = tv.pairing
        let task = Task { try await controller.connect(pairing: pairing) }
        try await tv.waitForSleepers(1)
        tv.clock.advance(by: SamsungTiming.promptShown)
        try await tv.waitForConnection(.pairing(.acceptOnTV))
        await controller.disconnect()
        await #expect(throws: TVError.cancelled) {
            try await tv.finish(task)
        }
        #expect(await controller.state.connection == .disconnected)
        #expect(try await tv.socket().closed)
        #expect(await pairing.finishCount == 1)
    }

    @Test func aDroppedChannelDisconnects() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired()
        // What the transport reports once `idleTimeout` passes without a frame.
        socket.fail(TransportError.timedOut)
        try await tv.waitForConnection(.disconnected)
        #expect(await tv.controller.state.capabilities == [.powerOn])
        await #expect(throws: TVError.unreachable) {
            try await tv.controller.perform(.key(.home, .tap))
        }
    }

    @Test func publishesWhatTheTVSupports() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        try await tv.connectPaired()
        let state = await tv.controller.state
        #expect(state.capabilities == SamsungTizenController.baseCapabilities.union([.powerOn]))
        #expect(state.supportedKeys == SamsungKeys.supported)
        #expect(state.holdableKeys == SamsungKeys.supported)
        #expect(!state.isTextInputFocused)
    }

    @Test func theRefreshedDeviceCarriesWhatTheTVReported() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        #expect(await tv.controller.refreshedDevice() == nil)
        try await tv.connectPaired()
        let refreshed = try #require(await tv.controller.refreshedDevice())
        #expect(refreshed.id == SamsungTestTV.deviceID)
        #expect(refreshed.name == "[TV] Samsung 6 Series (55)")
        #expect(refreshed.manufacturer == "Samsung")
        #expect(refreshed.model == "UE55MU6400")
        #expect(refreshed.macAddress == MACAddress(SamsungTestTV.mac))
        #expect(refreshed.hardwareIDs == ["uuid:3f688ac0-3687-4145-b4ff-da4c40c6eb6d"])
        #expect(refreshed.capabilities == SamsungTizenController.baseCapabilities.union([.powerOn]))
    }

    @Test func theAdapterMakesASamsungController() {
        let device = TVDevice(tvProtocol: .samsungTizen, name: "TV", host: SamsungTestTV.host)
        let dependencies = AdapterDependencies(
            webSockets: FakeWebSocketConnector { _ in throw TransportError.connectionRefused },
            http: FakeHTTPClient { _ in throw TransportError.connectionRefused },
            streams: FakeStreamConnector { _ in throw TransportError.connectionRefused },
            datagrams: FakeDatagramSender(),
            clientIdentities: FakeClientIdentityProvider { _, _ in throw TransportError.connectionRefused },
            credentials: InMemoryCredentialStore(),
            clientName: "Telemote"
        )
        let controller = SamsungTizenAdapter.makeController(for: device, dependencies: dependencies)
        #expect(SamsungTizenAdapter.tvProtocol == .samsungTizen)
        #expect(controller is SamsungTizenController)
        #expect(controller.device == device)
    }
}
