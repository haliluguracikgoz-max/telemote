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
        // No silence limit: a quiet TV is no dead TV (#21).
        #expect(request.idleTimeout == nil)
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
        let tv = try SamsungTestTV()
        let controller = tv.controller
        let pairing = tv.pairing
        let task = Task { try await controller.connect(pairing: pairing) }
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

    @Test func aFailedCredentialWriteFailsThePairing() async throws {
        let tv = try SamsungTestTV()
        tv.configuration.update { $0.failsCredentialWrites = true }
        let controller = tv.controller
        let pairing = tv.pairing
        let connect = try SamsungFixtures.tvFrame("ws-connect-token-new", event: "ms.channel.connect")
        let task = Task { try await controller.connect(pairing: pairing) }
        let socket = try await tv.socket()
        socket.receive(.text(connect))
        // Reported at once, not at the next reconnect, and with a static text: never the token.
        await #expect(throws: TVError.protocolViolation("Credentials unavailable")) {
            try await tv.finish(task)
        }
        let state = await controller.state
        #expect(state.connection == .failed(.protocolViolation("Credentials unavailable")))
        #expect(!String(describing: state).contains(SamsungTestTV.token))
        #expect(socket.closed)
        #expect(socket.sentText.isEmpty)
        #expect(await pairing.finishCount == 1)
        #expect(try await tv.storedCredentials() == nil)
    }
}

/// A TV we paired with stays paired: a reconnect waits for its answer, and only a refusal or an
/// unanswered prompt ends the pairing; the adapter never deletes what it stored (#21).
@Suite("Samsung reconnect", .timeLimit(.minutes(1)))
struct SamsungReconnectTests {
    @Test func aSlowAnswerToTheStoredTokenIsNoPrompt() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let controller = tv.controller
        let frames = try SamsungFixtures.handshakeFrames(SamsungFixtures.load("ws-connect-token-reuse"))
        let task = Task { try await controller.connect(pairing: nil) }
        let socket = try await tv.socket()
        try await tv.waitForSleepers(1)
        // Well past the first-pairing heuristic: still connecting, no prompt, the socket open.
        tv.clock.advance(by: .seconds(3))
        // Gives a timer that fired by mistake the time to show it.
        try await Task.sleep(for: .milliseconds(50))
        #expect(await controller.state.connection == .connecting)
        #expect(!socket.closed)
        for frame in frames {
            socket.receive(.text(frame))
        }
        try await tv.finish(task)
        #expect(await controller.state.connection == .connected)
        #expect(try await tv.storedCredentials() == SamsungTestTV.pairedCredentials)
    }

    @Test func aPromptOnReconnectWaitsForTheAnswer() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let controller = tv.controller
        let connect = try SamsungFixtures.tvFrame("ws-connect-token-rotated", event: "ms.channel.connect")
        let task = Task { try await controller.connect(pairing: nil) }
        let socket = try await tv.socket()
        try await tv.waitForSleepers(1)
        tv.clock.advance(by: SamsungTiming.pairedPromptShown)
        // No pairing screen, yet the state says so and the attempt keeps waiting.
        try await tv.waitForConnection(.pairing(.acceptOnTV))
        #expect(!socket.closed)
        socket.receive(.text(connect))
        try await tv.finish(task)
        #expect(await controller.state.connection == .connected)
        #expect(try await tv.storedCredentials()?.token == SamsungTestTV.rotatedToken)
    }

    @Test func aPromptTheTVEndsOnReconnectTimesOut() async throws {
        // "Access Notification" asks every time and nobody answered: the TV ends its own prompt.
        // `.pairingTimedOut` is not retried, so no retry brings the prompt back (decision 10).
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let controller = tv.controller
        let timeout = try SamsungFixtures.tvFrame("ws-timeout-prompt", event: "ms.channel.timeOut")
        let task = Task { try await controller.connect(pairing: nil) }
        let socket = try await tv.socket()
        try await tv.waitForSleepers(1)
        tv.clock.advance(by: SamsungTiming.pairedPromptShown)
        try await tv.waitForConnection(.pairing(.acceptOnTV))
        socket.receive(.text(timeout))
        await #expect(throws: TVError.pairingTimedOut) {
            try await tv.finish(task)
        }
        #expect(await controller.state.connection == .failed(.pairingTimedOut))
        #expect(socket.closed)
        #expect(try await tv.storedCredentials() == SamsungTestTV.pairedCredentials)
    }

    @Test func aSilentTVOnReconnectLooksAsleep() async throws {
        // No answer at all until our own limit, not even the time-out that ends a real prompt: a TV in
        // standby that took the socket, for example. Asleep, so the session keeps trying (#21).
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let controller = tv.controller
        let task = Task { try await controller.connect(pairing: nil) }
        try await tv.waitForSleepers(1)
        tv.clock.advance(by: SamsungTiming.pairedPromptShown)
        try await tv.waitForConnection(.pairing(.acceptOnTV))
        try await tv.waitForSleepers(1)
        tv.clock.advance(by: SamsungTiming.pairing)
        await #expect(throws: TVError.timedOut) {
            try await tv.finish(task)
        }
        #expect(await controller.state.connection == .asleep)
        #expect(try await tv.socket().closed)
        #expect(try await tv.storedCredentials() == SamsungTestTV.pairedCredentials)
    }

    @Test func aRefusedTokenMeansThePairingIsRevoked() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let controller = tv.controller
        let denial = try SamsungFixtures.tvFrame("ws-unauthorized-deny", event: "ms.channel.unauthorized")
        let task = Task { try await controller.connect(pairing: nil) }
        try await tv.socket().receive(.text(denial))
        await #expect(throws: TVError.unauthorized) {
            try await tv.finish(task)
        }
        #expect(await controller.state.connection == .failed(.unauthorized))
        #expect(try await tv.storedCredentials() == SamsungTestTV.pairedCredentials)
    }

    @Test func anInstantTimeoutLooksAsleep() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let controller = tv.controller
        let timeout = try SamsungFixtures.tvFrame("ws-timeout-instant", event: "ms.channel.timeOut")
        let task = Task { try await controller.connect(pairing: nil) }
        try await tv.socket().receive(.text(timeout))
        await #expect(throws: TVError.timedOut) {
            try await tv.finish(task)
        }
        #expect(await controller.state.connection == .asleep)
        #expect(try await tv.storedCredentials() == SamsungTestTV.pairedCredentials)
    }

    @Test func aSocketClosedBeforeTheResultIsWorthAnotherAttempt() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let controller = tv.controller
        let task = Task { try await controller.connect(pairing: nil) }
        try await tv.socket().close()
        await #expect(throws: TVError.protocolViolation("Closed before the pairing result")) {
            try await tv.finish(task)
        }
        #expect(try await tv.storedCredentials() == SamsungTestTV.pairedCredentials)
    }

    @Test func aStoredTokenNeverFallsBackToPort8001() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        tv.configuration.update { $0.secureFailure = .timedOut }
        await #expect(throws: TVError.timedOut) {
            try await tv.controller.connect(pairing: nil)
        }
        #expect(tv.connector.requests.map(\.url.absoluteString) == [ChannelURL.secure + "&token=48213750"])
        #expect(await tv.controller.state.connection == .asleep)
        #expect(try await tv.storedCredentials() == SamsungTestTV.pairedCredentials)
    }

    @Test func aReconnectWithNothingNewWritesNothing() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        tv.configuration.update { $0.failsCredentialWrites = true }
        try await tv.connectPaired()
        #expect(await tv.controller.state.connection == .connected)
    }

    @Test func aFailedWriteOfARotatedTokenFailsTheReconnect() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        tv.configuration.update { $0.failsCredentialWrites = true }
        await #expect(throws: TVError.protocolViolation("Credentials unavailable")) {
            try await tv.connectPaired(fixture: "ws-connect-token-rotated")
        }
        #expect(try await tv.socket().closed)
        #expect(try await tv.storedCredentials() == SamsungTestTV.pairedCredentials)
    }

    @Test func aFailedCredentialReadIsReported() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        tv.configuration.update { $0.failsCredentialReads = true }
        await #expect(throws: TVError.protocolViolation("Credentials unavailable")) {
            try await tv.controller.connect(pairing: nil)
        }
        // Neither "never paired" nor "asleep", and nothing reached the network.
        #expect(await tv.controller.state.connection == .failed(.protocolViolation("Credentials unavailable")))
        #expect(tv.http.requests.isEmpty)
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

    @Test func aTokenTVNeverUsesPort8001() async throws {
        // Not even when 8002 fails on a first pairing: a TV paired on 8001 has no token, so it would
        // ask again at its next connection (#21). The 8002 failure is the answer.
        let tv = try SamsungTestTV()
        tv.configuration.update { $0.secureFailure = .connectionRefused }
        let controller = tv.controller
        let pairing = tv.pairing
        await #expect(throws: TVError.connectionRefused) {
            try await controller.connect(pairing: pairing)
        }
        #expect(tv.connector.requests.map(\.url.absoluteString) == [ChannelURL.secure])
        #expect(await controller.state.connection == .asleep)
        #expect(await pairing.prompts.isEmpty)
        #expect(await pairing.finishCount == 1)
        #expect(try await tv.storedCredentials() == nil)
    }

    @Test func aTokenTVPairedOnPort8001EarlierMovesToPort8002() async throws {
        // Builds before #21 could pair a token TV on 8001: "paired", but no token and no pin. Its next
        // connection goes to 8002, where the TV asks once more; the token it hands out then stays.
        let tv = try SamsungTestTV(credentials: DeviceCredentials(extras: ["paired": "1"]))
        try await tv.connectPaired(fixture: "ws-connect-token-new")
        #expect(await tv.controller.state.connection == .connected)
        let request = try #require(tv.connector.requests.first)
        #expect(tv.connector.requests.count == 1)
        #expect(request.url.absoluteString == ChannelURL.secure)
        #expect(request.trust == .trustOnFirstUse(pinnedSHA256: nil))
        let stored = try #require(try await tv.storedCredentials())
        #expect(stored.token == SamsungTestTV.token)
        #expect(stored.pinnedCertificateSHA256 == SamsungTestTV.certificate.sha256)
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
        // Token and old pin stay: replacing the pin is the user's decision, never the adapter's.
        #expect(try await tv.storedCredentials() == SamsungTestTV.pairedCredentials)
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
        // A dead socket: TCP keep-alive gave up.
        socket.fail(TransportError.timedOut)
        try await tv.waitForConnection(.disconnected)
        #expect(await tv.controller.state.capabilities == [.powerOn])
        await #expect(throws: TVError.unreachable) {
            try await tv.controller.perform(.key(.home, .tap))
        }
        // A drop is no lost pairing: everything stored stays (#21).
        #expect(try await tv.storedCredentials() == SamsungTestTV.pairedCredentials)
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
