import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import LGWebOS

@Suite("LG pairing", .timeLimit(.minutes(1)))
struct LGPairingTests {
    @Test func pairsWhenTheUserAccepts() async throws {
        let tv = try FakeLGTV()
        let controller = tv.controller()
        let pairing = RecordingPairing()
        let updates = await controller.stateUpdates()
        try await controller.connect(pairing: pairing)
        var seen: [ConnectionState] = []
        for await state in updates {
            seen.append(state.connection)
            if state.connection == .connected {
                break
            }
        }
        #expect(seen == [.disconnected, .connecting, .pairing(.acceptOnTV), .connecting, .connected])
        #expect(pairing.events == ["show", "finish"])
        let register = try #require(tv.core.frames(ofType: "register").first)
        #expect(try register == LGFixtures.request("handshake.json", "register.prompt-accepted"))
    }

    @Test func storesTheKeyAndThePin() async throws {
        let tv = try FakeLGTV()
        try await tv.controller().connect(pairing: RecordingPairing())
        let credentials = try #require(await tv.credentials)
        #expect(credentials.clientKey == FakeLGTV.issuedKey)
        #expect(credentials.pinnedCertificateSHA256 == FakeLGTV.pin)
        #expect(credentials.extras[LGCredentialKey.transport] == "wss")
        #expect(credentials.extras[LGCredentialKey.deviceUUID] == LGFixtures.deviceUUID)
    }

    @Test func reportsADeclinedPrompt() async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.promptAnswer = .decline
        let tv = try FakeLGTV(options)
        let controller = tv.controller()
        let pairing = RecordingPairing()
        await #expect(throws: TVError.pairingRejected) {
            try await controller.connect(pairing: pairing)
        }
        #expect(pairing.events == ["show", "finish"])
        let state = await controller.state
        #expect(state.connection == .failed(.pairingRejected))
        #expect(await tv.credentials == nil)
        #expect(tv.core.latestMain?.closed == true)
    }

    @Test func aCancelAfterTheTVGaveUpIsATimeout() async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.promptAnswer = .decline
        var timing = LGTiming()
        timing.promptExpiry = .zero
        let tv = try FakeLGTV(options)
        await #expect(throws: TVError.pairingTimedOut) {
            try await tv.controller(timing: timing).connect(pairing: RecordingPairing())
        }
    }

    @Test func stopsWaitingForAnAnswer() async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.promptAnswer = .later
        var timing = LGTiming()
        timing.promptTimeout = .milliseconds(100)
        let tv = try FakeLGTV(options)
        let controller = tv.controller(timing: timing)
        let pairing = RecordingPairing()
        await #expect(throws: TVError.pairingTimedOut) {
            try await controller.connect(pairing: pairing)
        }
        #expect(pairing.events == ["show", "finish"])
        let state = await controller.state
        #expect(state.connection == .failed(.pairingTimedOut))
    }

    @Test func waitsForTheUserOnTheTV() async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.promptAnswer = .later
        let tv = try FakeLGTV(options)
        let controller = tv.controller()
        async let connecting: Void = controller.connect(pairing: RecordingPairing())
        let prompted = await waitForState(controller) { $0.connection == .pairing(.acceptOnTV) }
        #expect(prompted != nil)
        tv.core.answerPrompt(accepting: true)
        try await connecting
        let state = await controller.state
        #expect(state.connection == .connected)
        #expect(await tv.credentials?.clientKey == FakeLGTV.issuedKey)
    }

    @Test func cancellingTheTaskStopsPairing() async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.promptAnswer = .later
        let tv = try FakeLGTV(options)
        let controller = tv.controller()
        let pairing = RecordingPairing()
        let connecting = Task { try await controller.connect(pairing: pairing) }
        _ = await waitForState(controller) { $0.connection == .pairing(.acceptOnTV) }
        connecting.cancel()
        let result = await connecting.result
        #expect(throws: TVError.cancelled) { try result.get() }
        #expect(pairing.events == ["show", "finish"])
        #expect(await controller.state.connection == .disconnected)
        #expect(tv.core.latestMain?.closed == true)
        #expect(await tv.credentials?.clientKey == nil)
    }

    @Test func disconnectingStopsPairing() async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.promptAnswer = .later
        let tv = try FakeLGTV(options)
        let controller = tv.controller()
        let pairing = RecordingPairing()
        let connecting = Task { try await controller.connect(pairing: pairing) }
        _ = await waitForState(controller) { $0.connection == .pairing(.acceptOnTV) }
        await controller.disconnect()
        let result = await connecting.result
        #expect(throws: TVError.cancelled) { try result.get() }
        #expect(pairing.events == ["show", "finish"])
        #expect(await controller.state.connection == .disconnected)
        #expect(tv.core.latestMain?.closed == true)
    }

    @Test func needsAPairingScreenWithoutAKey() async throws {
        let tv = try FakeLGTV()
        let controller = tv.controller()
        await #expect(throws: TVError.pairingRequired) {
            try await controller.connect(pairing: nil)
        }
        #expect(tv.core.frames(ofType: "register").isEmpty)
        let state = await controller.state
        #expect(state.connection == .failed(.pairingRequired))
    }

    @Test func neverSendsAKeyToAnotherTV() async throws {
        var credentials = FakeLGTV.paired()
        credentials.extras[LGCredentialKey.deviceUUID] = "c0ffee00-0000-4000-8000-000000000002"
        let tv = try FakeLGTV(credentials: credentials)
        let controller = tv.controller()
        // Another TV at the paired TV's address: not reachable as the paired TV, no lost pairing.
        await #expect(throws: TVError.unreachable) {
            try await controller.connect(pairing: nil)
        }
        #expect(tv.core.frames(ofType: "register").isEmpty)
        #expect(await tv.credentials == credentials)
        // With a pairing screen the TV prompts, and its key replaces the other TV's.
        try await controller.connect(pairing: RecordingPairing())
        let register = try #require(tv.core.frames(ofType: "register").first)
        #expect(register["payload"]?["client-key"] == nil)
        let stored = try #require(await tv.credentials)
        #expect(stored.clientKey == FakeLGTV.issuedKey)
        #expect(stored.extras[LGCredentialKey.deviceUUID] == LGFixtures.deviceUUID)
    }

    @Test func anUnknownKeyNeedsThePairingScreen() async throws {
        let tv = try FakeLGTV(credentials: FakeLGTV.paired(key: LGFixtures.unknownKey))
        let controller = tv.controller()
        await #expect(throws: TVError.pairingRequired) {
            try await controller.connect(pairing: nil)
        }
        let register = try #require(tv.core.frames(ofType: "register").first)
        #expect(register["payload"]?["client-key"]?.stringValue == LGFixtures.unknownKey)
        #expect(tv.core.latestMain?.closed == true)
        // The refused key stays stored until a new pairing replaces it, marked as refused.
        #expect(await tv.credentials == FakeLGTV.refused(key: LGFixtures.unknownKey))
        // Until the user pairs again, connects without a pairing screen leave the TV alone.
        await #expect(throws: TVError.pairingRequired) {
            try await controller.connect(pairing: nil)
        }
        #expect(tv.core.mainCount == 1)
    }

    @Test func aKeyRefusedAtRegistrationStaysStored() async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.refusedKeys = [LGFixtures.clientKey]
        let tv = try FakeLGTV(options, credentials: FakeLGTV.paired())
        let controller = tv.controller()
        await #expect(throws: TVError.unauthorized) {
            try await controller.connect(pairing: nil)
        }
        #expect(await controller.state.connection == .failed(.unauthorized))
        #expect(await tv.credentials == FakeLGTV.refused())
        await #expect(throws: TVError.pairingRequired) {
            try await controller.connect(pairing: nil)
        }
        #expect(tv.core.frames(ofType: "register").count == 1)
    }

    @Test func aKeyRefusedWhileTheUserPairsIsReplaced() async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.refusedKeys = [LGFixtures.clientKey]
        let tv = try FakeLGTV(options, credentials: FakeLGTV.refused())
        let pairing = RecordingPairing()
        try await tv.controller().connect(pairing: pairing)
        #expect(pairing.events == ["show", "finish"])
        let sentKeys = tv.core.frames(ofType: "register").map { $0["payload"]?["client-key"]?.stringValue }
        #expect(sentKeys == [LGFixtures.clientKey, nil])
        let stored = try #require(await tv.credentials)
        #expect(stored.clientKey == FakeLGTV.issuedKey)
        #expect(stored.extras[LGCredentialKey.keyRefused] == nil)
    }

    @Test func aTVThatDoesNotAnswerIsNoPairingProblem() async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.ignoresRegister = true
        var timing = LGTiming()
        timing.handshakeTimeout = .milliseconds(100)
        let tv = try FakeLGTV(options, credentials: FakeLGTV.paired())
        let controller = tv.controller(timing: timing)
        await #expect(throws: TVError.timedOut) {
            try await controller.connect(pairing: nil)
        }
        #expect(await controller.state.connection == .failed(.timedOut))
        #expect(await tv.credentials == FakeLGTV.paired())
    }

    @Test func anUnknownKeyIsReplacedAfterTheUserAccepts() async throws {
        let tv = try FakeLGTV(credentials: FakeLGTV.refused(key: LGFixtures.unknownKey))
        let pairing = RecordingPairing()
        try await tv.controller().connect(pairing: pairing)
        #expect(pairing.events == ["show", "finish"])
        // The user's pairing still sends the stored key first; the TV prompts because it does not know it.
        let register = try #require(tv.core.frames(ofType: "register").first)
        #expect(register["payload"]?["client-key"]?.stringValue == LGFixtures.unknownKey)
        let stored = try #require(await tv.credentials)
        #expect(stored.clientKey == FakeLGTV.issuedKey)
        #expect(stored.pinnedCertificateSHA256 == FakeLGTV.pin)
        #expect(stored.extras[LGCredentialKey.keyRefused] == nil)
    }

    @Test func keepsTheStoredKeyWhenTheTVSendsNone() throws {
        let payload = try LGFixtures.replyPayload("handshake.json", "register.registered-without-key")
        #expect(try LGClientKey.parse(payload) == nil)
        let hello = LGHelloInfo(payload: ["deviceUUID": .string(LGFixtures.deviceUUID)])
        let credentials = FakeLGTV.paired()
        #expect(LGWebOSController.usableKey(in: credentials, for: hello) == LGFixtures.clientKey)
        #expect(LGWebOSController.usableKey(in: credentials, for: LGHelloInfo(payload: [:])) == LGFixtures.clientKey)
        #expect(LGWebOSController.usableKey(in: FakeLGTV.paired(key: "bad key"), for: hello) == nil)
    }
}
