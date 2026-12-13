import Foundation
import ProtocolSupport
import RemoteCore
import Synchronization
import Testing
import Transport
import TransportTesting

@testable import AndroidTVRemote

/// The labels the controller asked `clientIdentities` for.
private final class IdentityRequests: Sendable {
    private let labels = Mutex<[String]>([])

    var all: [String] { labels.withLock { $0 } }

    func record(_ label: String) {
        labels.withLock { $0.append(label) }
    }
}

/// A controller wired to a `FakeAndroidTV`, an in-memory credential store and a manual clock.
private struct Harness {
    let tv: FakeAndroidTV
    let clock: ManualClock
    let identityRequests: IdentityRequests
    let device: TVDevice
    let store: InMemoryCredentialStore
    let dependencies: AdapterDependencies
    let controller: AndroidTVRemoteController

    static let pin = Data(repeating: 0x5A, count: 32)
    static let paired = DeviceCredentials(pinnedCertificateSHA256: pin, extras: [CredentialKey.pairing: "polo-v2"])

    init(_ script: FakeAndroidTV.Script = FakeAndroidTV.Script(), credentials: DeviceCredentials? = nil) throws {
        let vector = try AndroidTVFixtures.vector("telemote_client__shield_style_tv")
        let tv = try FakeAndroidTV(vector: vector, script: script)
        let device = TVDevice(tvProtocol: .androidTVRemote, name: "Living room TV", host: "192.168.1.20", port: 6_466)
        let store = InMemoryCredentialStore(credentials.map { [device.id: $0] } ?? [:])
        let clientCertificate = try vector.clientCertificate
        let clock = ManualClock()
        let identityRequests = IdentityRequests()
        let dependencies = AdapterDependencies(
            webSockets: FakeWebSocketConnector { _ in throw TransportError.unsupportedOnThisPlatform },
            http: FakeHTTPClient { _ in throw TransportError.unsupportedOnThisPlatform },
            streams: FakeStreamConnector { request in try await tv.connect(request) },
            datagrams: FakeDatagramSender(),
            clientIdentities: FakeClientIdentityProvider { label, _ in
                identityRequests.record(label)
                return FakeClientIdentity(certificateDER: clientCertificate)
            },
            credentials: store,
            clientName: "Telemote",
            clock: clock
        )
        self.tv = tv
        self.clock = clock
        self.identityRequests = identityRequests
        self.device = device
        self.store = store
        self.dependencies = dependencies
        controller = AndroidTVRemoteController(device: device, dependencies: dependencies)
    }

    var connection: ConnectionState {
        get async { await controller.state.connection }
    }

    func storedCredentials() async throws -> DeviceCredentials? {
        try await store.credentials(for: device.id)
    }

    func control() throws -> FakeStreamConnection {
        try #require(tv.controlConnections.last)
    }
}

private func frame(_ hex: String) throws -> String {
    Hex.string(Framing.frame(try Hex.bytes(hex)))
}

@Suite("Android TV pairing", .timeLimit(.minutes(1)))
struct ControllerPairingTests {
    @Test func pairsWithTheCodeTheTVShows() async throws {
        let harness = try Harness()
        let pairing = ScriptedPairing(codes: ["fc a1 b2"])
        try await harness.controller.connect(pairing: pairing)
        #expect(await harness.connection == .connected)
        #expect(pairing.prompts == [.enterCode(.sixHex)])
        #expect(pairing.attempts == [1])
        #expect(pairing.finishCount == 1)
        let sent = try #require(harness.tv.pairingConnections.first).sent.map { Hex.string($0) }
        let expected = try ["c2tv_pairing_request", "c2tv_options", "c2tv_configuration", "c2tv_secret"].map {
            try AndroidTVFixtures.pairingMessage($0).frameHex
        }
        #expect(sent == expected)
        #expect(harness.tv.pairingConnections.first?.closed == true)
        #expect(harness.tv.ports == [6_467, 6_466])
        let clientCertificate = try AndroidTVFixtures.vector("telemote_client__shield_style_tv").clientCertificate
        for request in harness.tv.requests {
            #expect(request.tls == .trustOnFirstUse(pinnedSHA256: nil))
            #expect(request.clientIdentity?.certificateDER == clientCertificate)
        }
        let stored = try await harness.storedCredentials()
        #expect(stored?.pinnedCertificateSHA256 == harness.tv.certificate.sha256)
        #expect(stored?.extras[CredentialKey.pairing] == CredentialKey.pairingVersion)
        // The app deletes this identity on account deletion, under the public label.
        #expect(harness.identityRequests.all == [AndroidTVRemoteAdapter.clientIdentityLabel])
    }

    @Test func aCodeWithAWrongCheckByteIsAskedAgainLocally() async throws {
        let harness = try Harness()
        let pairing = ScriptedPairing(codes: ["FDA1B2", "12345", "FCA1B2"])
        try await harness.controller.connect(pairing: pairing)
        #expect(await harness.connection == .connected)
        #expect(pairing.attempts == [1, 2, 3])
        #expect(harness.tv.pairingConnections.count == 1)
        let connection = try #require(harness.tv.pairingConnections.first)
        #expect(connection.sent.count == 4)
    }

    @Test func aRefusedSecretStartsOverWithANewCode() async throws {
        let harness = try Harness(FakeAndroidTV.Script(secretReplies: [.badSecret, .accept]))
        let pairing = ScriptedPairing(codes: ["FCA1B2", "FCA1B2"])
        try await harness.controller.connect(pairing: pairing)
        #expect(await harness.connection == .connected)
        #expect(pairing.attempts == [1, 2])
        #expect(pairing.prompts.count == 2)
        #expect(harness.tv.pairingConnections.count == 2)
    }

    @Test func theTVClosingItsDialogShowsANewCode() async throws {
        let harness = try Harness()
        let pairing = ManualPairing()
        let connecting = Task {
            try await harness.controller.connect(pairing: pairing)
        }
        await eventually { pairing.pendingAttempt == 1 }
        #expect(await harness.connection == .pairing(.enterCode(.sixHex)))
        try #require(harness.tv.pairingConnections.first).fail(TransportError.closed)
        await eventually { pairing.pendingAttempt == 2 }
        #expect(harness.tv.pairingConnections.count == 2)
        pairing.submit("FCA1B2")
        try await connecting.value
        #expect(await harness.connection == .connected)
        #expect(pairing.finishCount == 1)
    }

    @Test func cancellingThePairingScreenStops() async throws {
        let harness = try Harness()
        let pairing = ScriptedPairing(codes: [])
        await #expect(throws: TVError.cancelled) {
            try await harness.controller.connect(pairing: pairing)
        }
        #expect(await harness.connection == .disconnected)
        #expect(pairing.finishCount == 1)
        #expect(try await harness.storedCredentials() == nil)
        #expect(harness.tv.pairingConnections.first?.closed == true)
    }

    @Test func disconnectEndsAConnectThatIsStillRunning() async throws {
        let harness = try Harness()
        let pairing = ManualPairing()
        let connecting = Task {
            try await harness.controller.connect(pairing: pairing)
        }
        await eventually { pairing.pendingAttempt == 1 }
        await harness.controller.disconnect()
        await #expect(throws: TVError.cancelled) {
            try await connecting.value
        }
        #expect(await harness.connection == .disconnected)
        #expect(harness.tv.pairingConnections.first?.closed == true)
    }

    @Test func cancellingTheConnectingTaskStopsIt() async throws {
        let harness = try Harness()
        let pairing = ManualPairing()
        let connecting = Task {
            try await harness.controller.connect(pairing: pairing)
        }
        await eventually { pairing.pendingAttempt == 1 }
        connecting.cancel()
        await #expect(throws: TVError.cancelled) {
            try await connecting.value
        }
        #expect(await harness.connection == .disconnected)
    }

    @Test func theTVRefusingPairingFails() async throws {
        let harness = try Harness(FakeAndroidTV.Script(pairingRequestStatus: .error))
        await #expect(throws: TVError.pairingRejected) {
            try await harness.controller.connect(pairing: ScriptedPairing(codes: ["FCA1B2"]))
        }
        #expect(await harness.connection == .failed(.pairingRejected))
    }

    @Test func tooManyWrongCodesFail() async throws {
        let harness = try Harness()
        let pairing = ScriptedPairing(codes: Array(repeating: "FDA1B2", count: 20))
        await #expect(throws: TVError.invalidPairingCode) {
            try await harness.controller.connect(pairing: pairing)
        }
        #expect(pairing.attempts == Array(1...PairingFlow.maximumCodeRequests))
    }

    @Test func withoutAPairingScreenAnUnpairedTVNeedsPairing() async throws {
        let harness = try Harness()
        await #expect(throws: TVError.pairingRequired) {
            try await harness.controller.connect(pairing: nil)
        }
        #expect(await harness.connection == .failed(.pairingRequired))
        #expect(harness.tv.requests.isEmpty)
    }
}

/// A TV that no longer knows this remote (reset, update, or the user removed it in the TV's settings)
/// must end in one clear state: "pairing required", then the re-pair flow, never a retry loop (§9).
@Suite("Android TV that forgot this remote", .timeLimit(.minutes(1)))
struct ControllerForgottenRemoteTests {
    /// Another TV's certificate, for a control port that does not show the pairing port's.
    private static func otherCertificate() throws -> PeerCertificate {
        let der = try AndroidTVFixtures.vector("tronikos_profile_client__dnqualifier_tv").serverCertificate
        return PeerCertificate(der: der, sha256: Data(repeating: 0xC3, count: 32))
    }

    /// Control connections before the controller gives up: an alert ends it at once, and a silent
    /// end is tried once more, since the TV's service may have been restarting.
    private static func refusedPorts(_ refusal: FakeAndroidTV.Refusal) -> [UInt16] {
        switch refusal {
        case .alertInHandshake, .alertAfterHandshake: [6_466]
        case .resetInHandshake, .closeAfterHandshake, .resetAfterHandshake: [6_466, 6_466]
        }
    }

    @Test(arguments: FakeAndroidTV.Refusal.allCases)
    func everyRefusalEndsInPairingRequired(_ refusal: FakeAndroidTV.Refusal) async throws {
        let harness = try Harness(FakeAndroidTV.Script(refusal: refusal), credentials: Harness.paired)
        await #expect(throws: TVError.pairingRequired) {
            try await harness.controller.connect(pairing: nil)
        }
        let refused = Self.refusedPorts(refusal)
        #expect(await harness.connection == .failed(.pairingRequired))
        #expect(harness.tv.ports == refused)
        // Nothing is left that could try again: no timer and no open connection.
        #expect(harness.clock.sleeperCount == 0)
        let stillOpen = harness.tv.controlConnections.filter { !$0.closed }
        #expect(stillOpen.isEmpty)
        // The re-pair flow: refused again, then a new code, and the pin is taken anew.
        try await harness.controller.connect(pairing: ScriptedPairing(codes: ["FCA1B2"]))
        #expect(await harness.connection == .connected)
        #expect(harness.tv.ports == refused + refused + [6_467, 6_466])
        #expect(harness.tv.requests.last?.tls == .trustOnFirstUse(pinnedSHA256: nil))
        #expect(try await harness.storedCredentials()?.pinnedCertificateSHA256 == harness.tv.certificate.sha256)
    }

    @Test func oneSilentCloseIsRetried() async throws {
        var script = FakeAndroidTV.Script(knowsClient: true)
        script.silentControlCloses = 1
        let harness = try Harness(script, credentials: Harness.paired)
        try await harness.controller.connect(pairing: nil)
        #expect(await harness.connection == .connected)
        #expect(harness.tv.ports == [6_466, 6_466])
    }

    @Test func disconnectingDuringTheHandshakeCancels() async throws {
        var script = FakeAndroidTV.Script(knowsClient: true)
        script.holdsControlConnect = true
        let harness = try Harness(script, credentials: Harness.paired)
        let connecting = Task {
            try await harness.controller.connect(pairing: nil)
        }
        await eventually { harness.tv.requests.count == 1 }
        await harness.controller.disconnect()
        // Not taken for a dropped connection: no second try, and no pairing lost.
        await #expect(throws: TVError.cancelled) {
            try await connecting.value
        }
        #expect(await harness.connection == .disconnected)
        #expect(harness.tv.ports == [6_466])
    }

    @Test func aRemoteForgottenWhileConnectedNeedsPairing() async throws {
        let harness = try Harness(FakeAndroidTV.Script(knowsClient: true), credentials: Harness.paired)
        try await harness.controller.connect(pairing: nil)
        harness.tv.forgetClient()
        try harness.control().fail(TransportError.tlsHandshakeFailed)
        await eventually { await harness.connection == .disconnected }
        // The session manager reconnects; the TV refuses, so the user is asked to pair again.
        await #expect(throws: TVError.pairingRequired) {
            try await harness.controller.connect(pairing: nil)
        }
        #expect(await harness.connection == .failed(.pairingRequired))
        #expect(harness.tv.ports == [6_466, 6_466])
    }

    @Test(arguments: [false, true])
    func theControlPortsOwnCertificateIsPinned(differentFromPairing: Bool) async throws {
        var script = FakeAndroidTV.Script()
        if differentFromPairing {
            script.controlCertificate = try Self.otherCertificate()
        }
        let harness = try Harness(script)
        try await harness.controller.connect(pairing: ScriptedPairing(codes: ["FCA1B2"]))
        let pin = (script.controlCertificate ?? harness.tv.certificate).sha256
        #expect(try await harness.storedCredentials()?.pinnedCertificateSHA256 == pin)
        // The next connection requires that pin.
        await harness.controller.disconnect()
        try await harness.controller.connect(pairing: nil)
        #expect(await harness.connection == .connected)
        #expect(harness.tv.requests.last?.tls == .trustOnFirstUse(pinnedSHA256: pin))
    }

    @Test func aNewCertificateNeedsTheUserBeforePairingAgain() async throws {
        // A factory reset: a new certificate, and the TV no longer knows this remote.
        var script = FakeAndroidTV.Script()
        script.controlCertificate = try Self.otherCertificate()
        let harness = try Harness(script, credentials: Harness.paired)
        let pairing = ScriptedPairing(codes: ["FCA1B2"])
        await #expect(throws: TVError.certificateChanged) {
            try await harness.controller.connect(pairing: pairing)
        }
        #expect(await harness.connection == .failed(.certificateChanged))
        // Never a silent re-pair past a changed certificate: the old pin stays until the user decides.
        #expect(harness.tv.ports == [6_466])
        #expect(pairing.prompts.isEmpty)
        #expect(try await harness.storedCredentials() == Harness.paired)
        // The user chose to pair again, so the app forgot the TV's credentials.
        try await harness.store.setCredentials(nil, for: harness.device.id)
        try await harness.controller.connect(pairing: pairing)
        #expect(await harness.connection == .connected)
        #expect(try await harness.storedCredentials()?.pinnedCertificateSHA256 == script.controlCertificate?.sha256)
    }
}

@Suite("Android TV control", .timeLimit(.minutes(1)))
struct ControllerControlTests {
    private static func connected(features: Int32 = 639) async throws -> Harness {
        let script = FakeAndroidTV.Script(knowsClient: true, features: features)
        let harness = try Harness(script, credentials: Harness.paired)
        try await harness.controller.connect(pairing: nil)
        return harness
    }

    @Test func aPairedTVConnectsWithItsPin() async throws {
        let harness = try await Self.connected()
        #expect(harness.tv.ports == [6_466])
        let request = try #require(harness.tv.requests.first)
        #expect(request.tls == .trustOnFirstUse(pinnedSHA256: Harness.pin))
        #expect(request.host == "192.168.1.20")
        let sent = try harness.control().sent.map { Hex.string($0) }
        let expected = try ["c2tv_configure", "c2tv_set_active"].map {
            try AndroidTVFixtures.controlMessage($0).frameHex
        }
        #expect(sent == expected)
        let state = await harness.controller.state
        #expect(state.connection == .connected)
        #expect(state.capabilities.contains(.dpad))
        #expect(state.capabilities.contains(.keyboard))
        #expect(state.holdableKeys == AndroidKeyCode.supportedKeys)
        #expect(state.volume == VolumeState(level: 10, isMuted: false))
    }

    @Test func pingsGetPongs() async throws {
        let harness = try await Self.connected()
        try harness.tv.send(RemoteMessage(pingRequest: RemotePingRequest(val1: 25, val2: 1_234_567)))
        let control = try harness.control()
        let pong = try frame("4a020819")
        await eventually { control.sent.last.map { Hex.string($0) } == pong }
    }

    @Test func commandsBecomeFrames() async throws {
        let harness = try await Self.connected()
        let control = try harness.control()
        let up = try frame("520408131003")
        let delete = try frame("520408431003")
        try await harness.controller.perform(.key(.up, .tap))
        #expect(control.sent.last.map { Hex.string($0) } == up)
        // Both deletes go out in one write.
        try await harness.controller.perform(.deleteBackward(count: 2))
        #expect(control.sent.last.map { Hex.string($0) } == delete + delete)
        let before = control.sent.count
        try await harness.controller.perform(.powerOn)
        #expect(control.sent.count == before)
        await #expect(throws: TVError.unsupported) {
            try await harness.controller.perform(.setVolume(20))
        }
        await #expect(throws: TVError.unsupported) {
            try await harness.controller.perform(.key(.input, .tap))
        }
    }

    @Test func reportsFromTheTVUpdateTheState() async throws {
        let harness = try await Self.connected()
        let field = try RemoteMessage(
            serialized: AndroidTVFixtures.controlMessage("tv2c_ime_key_inject_text_field").payload
        )
        try harness.tv.send(field, RemoteMessage(setVolumeLevel: RemoteSetVolumeLevel(volumeMax: 50, volumeLevel: 25)))
        await eventually { await harness.controller.state.isTextInputFocused }
        let state = await harness.controller.state
        #expect(state.volume == VolumeState(level: 50, isMuted: false))
        #expect(state.foregroundAppID == "com.google.android.katniss")
        try await harness.controller.perform(.text("stranger"))
        let edit = try AndroidTVFixtures.controlMessage("c2tv_ime_batch_edit").frameHex
        #expect(try harness.control().sent.last.map { Hex.string($0) } == edit)
    }

    @Test func voiceIsNeitherOfferedNorAnswered() async throws {
        let harness = try await Self.connected()
        let control = try harness.control()
        var decoder = FrameDecoder()
        let handshake = try control.sent.flatMap { try decoder.append($0) }.map { try RemoteMessage(serialized: $0) }
        // The TV announces VOICE (639). Telemote never offers it: voice search is speech-to-text on
        // the phone, typed into the TV (spec §6.4, §8).
        let configure = try #require(handshake.compactMap(\.configure).first)
        let setActive = try #require(handshake.compactMap(\.setActive).first)
        #expect(!RemoteFeatures(rawValue: configure.code1).contains(.voice))
        #expect(!RemoteFeatures(rawValue: setActive.active).contains(.voice))
        // Voice messages from the TV decode and change nothing; only the ping after them is answered.
        let voice = try ["tv2c_voice_begin", "tv2c_voice_payload_end_of_speech"].map {
            try AndroidTVFixtures.controlMessage($0).payload
        }
        let decoded = try voice.map { try RemoteMessage(serialized: $0) }
        #expect(decoded.first?.voiceBegin != nil)
        #expect(decoded.last?.voicePayload != nil)
        let before = control.sent.count
        control.receive(Framing.frames(voice + [RemoteMessage(pingRequest: RemotePingRequest(val1: 7)).serialized]))
        let pong = Hex.string(Framing.frame(RemoteMessage(pingResponse: RemotePingResponse(val1: 7)).serialized))
        await eventually { control.sent.last.map { Hex.string($0) } == pong }
        #expect(control.sent.count == before + 1)
        let state = await harness.controller.state
        #expect(state.connection == .connected)
        #expect(!state.capabilities.contains(.voiceSearch))
    }

    @Test func undecodableMessagesAreSkipped() async throws {
        let harness = try await Self.connected()
        let control = try harness.control()
        control.receive(Framing.frames([[0x56], RemoteMessage(pingRequest: RemotePingRequest(val1: 3)).serialized]))
        let pong = Hex.string(Framing.frame(RemoteMessage(pingResponse: RemotePingResponse(val1: 3)).serialized))
        await eventually { control.sent.last.map { Hex.string($0) } == pong }
        #expect(await harness.connection == .connected)
    }

    @Test func aFramingErrorEndsTheConnection() async throws {
        let harness = try await Self.connected()
        try harness.control().receive(Data([0x81, 0x80, 0x04]))
        await eventually { await harness.connection == .failed(.protocolViolation("frame_too_large")) }
        #expect(try harness.control().closed)
    }

    @Test func theTVClosingTheConnectionPublishesDisconnected() async throws {
        let harness = try await Self.connected()
        try harness.control().fail(TransportError.closed)
        await eventually { await harness.connection == .disconnected }
        await #expect(throws: TVError.unreachable) {
            try await harness.controller.perform(.key(.up, .tap))
        }
        let state = await harness.controller.state
        #expect(state.capabilities.contains(.dpad))
    }

    @Test func silenceDisconnects() async throws {
        let harness = try await Self.connected()
        for _ in 0..<8 {
            await harness.clock.waitForSleepers(1)
            harness.clock.advance(by: AndroidTVRemoteController.silenceCheckInterval)
        }
        await eventually { await harness.connection == .disconnected }
        #expect(try harness.control().closed)
    }

    @Test func aTVWithoutPingsIsNotWatchedForSilence() async throws {
        let harness = try await Self.connected(features: 622)
        #expect(await harness.connection == .connected)
        #expect(harness.clock.sleeperCount == 0)
    }

    @Test func disconnectClosesEverything() async throws {
        let harness = try await Self.connected()
        await harness.controller.disconnect()
        #expect(await harness.connection == .disconnected)
        #expect(try harness.control().closed)
        try await harness.controller.connect(pairing: nil)
        #expect(await harness.connection == .connected)
        #expect(harness.tv.controlConnections.count == 2)
    }

    @Test func commandsBeforeConnectingFail() async throws {
        let harness = try Harness(credentials: Harness.paired)
        await #expect(throws: TVError.unreachable) {
            try await harness.controller.perform(.key(.up, .tap))
        }
        await #expect(throws: TVError.unsupported) {
            try await harness.controller.perform(.pointerClick)
        }
    }

    @Test func stateUpdatesStreamEveryChange() async throws {
        let harness = try Harness(FakeAndroidTV.Script(knowsClient: true), credentials: Harness.paired)
        let updates = await harness.controller.stateUpdates()
        try await harness.controller.connect(pairing: nil)
        var phases: [ConnectionState] = []
        for await state in updates {
            phases.append(state.connection)
            if state.connection == .connected {
                break
            }
        }
        #expect(phases == [.disconnected, .connecting, .connected])
    }

    @Test func theAdapterMakesDisconnectedControllers() async throws {
        let harness = try Harness()
        let controller = AndroidTVRemoteAdapter.makeController(for: harness.device, dependencies: harness.dependencies)
        #expect(AndroidTVRemoteAdapter.tvProtocol == .androidTVRemote)
        // Changing the label would make every paired TV ask to pair again.
        #expect(AndroidTVRemoteAdapter.clientIdentityLabel == "androidtv")
        #expect(controller is AndroidTVRemoteController)
        #expect(controller.device == harness.device)
        #expect(await controller.state == ControllerState())
        #expect(harness.tv.requests.isEmpty)
    }
}
