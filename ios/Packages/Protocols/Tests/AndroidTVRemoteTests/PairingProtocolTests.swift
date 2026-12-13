import Foundation
import RemoteCore
import Testing

@testable import AndroidTVRemote

@Suite("Android TV pairing code and secret")
struct PairingSecretTests {
    @Test func everyVectorGivesTheFixtureSecret() throws {
        let file = try AndroidTVFixtures.secretVectors()
        #expect(file.vectors.count == 4)
        for vector in file.vectors {
            let normalized = try #require(CodeFormat.sixHex.normalized(vector.code))
            let code = try PairingCode(normalized)
            let secret = try PairingSecret.secret(
                for: code,
                clientCertificate: vector.clientCertificate,
                serverCertificate: vector.serverCertificate
            )
            #expect(Hex.string(secret) == vector.secretHex, "\(vector.id)")
            #expect(Hex.string(Framing.frame(PoloOuterMessage.secret(secret).serialized)) == vector.secretFrameHex)
        }
    }

    @Test func invalidCodesFailWithTheFixtureErrors() throws {
        let file = try AndroidTVFixtures.secretVectors()
        let vector = try AndroidTVFixtures.vector("telemote_client__shield_style_tv")
        for invalid in file.invalidCodes {
            do {
                let code = try PairingCode(invalid.code)
                _ = try PairingSecret.secret(
                    for: code,
                    clientCertificate: vector.clientCertificate,
                    serverCertificate: vector.serverCertificate
                )
                Issue.record("\(invalid.code) was accepted")
            } catch let error as PairingCodeError {
                #expect(error.rawValue == invalid.error, "\(invalid.code)")
            }
        }
    }

    @Test func codesSplitIntoCheckByteAndNonce() throws {
        let code = try PairingCode("fcA1b2")
        #expect(code.checkByte == 0xFC)
        #expect(code.nonce == [0xA1, 0xB2])
        #expect(throws: PairingCodeError.notHex) {
            try PairingCode("\u{FF26}CA1B2")
        }
        #expect(CodeFormat.sixHex.normalized(" fc-a1 b2 ") == "FCA1B2")
    }

    @Test func malformedCertificatesAreProtocolViolations() throws {
        let vector = try AndroidTVFixtures.vector("telemote_client__shield_style_tv")
        let truncated = try vector.serverCertificate.prefix(100)
        #expect(throws: TVError.protocolViolation("Unsupported certificate")) {
            try PairingSecret.alpha(
                clientCertificate: vector.clientCertificate,
                serverCertificate: truncated,
                nonce: [1, 2]
            )
        }
    }
}

@Suite("Android TV pairing handshake")
struct PairingHandshakeTests {
    private static func message(_ id: String) throws -> PoloOuterMessage {
        try PoloOuterMessage(serialized: AndroidTVFixtures.pairingMessage(id).payload)
    }

    @Test func theFixtureConversationPairs() throws {
        var handshake = PairingHandshake()
        let afterAck = try handshake.receive(Self.message("tv2c_pairing_request_ack"))
        #expect(afterAck == .send(.options()))
        let afterOptions = try handshake.receive(Self.message("tv2c_options"))
        #expect(afterOptions == .send(.configuration()))
        let afterConfiguration = try handshake.receive(Self.message("tv2c_configuration_ack"))
        #expect(afterConfiguration == .enterCode)
        #expect(handshake.step == .awaitingCode)
        _ = handshake.secret(Array(repeating: 0xAB, count: 32))
        let afterSecret = try handshake.receive(Self.message("tv2c_secret_ack"))
        #expect(afterSecret == .paired)
    }

    @Test func statusesMapToErrors() throws {
        let expected: [(String, TVError)] = [
            ("tv2c_status_error", .pairingRejected),
            ("tv2c_status_bad_configuration", .protocolViolation("Pairing configuration rejected")),
            ("tv2c_status_bad_secret", .invalidPairingCode),
        ]
        for (id, error) in expected {
            let message = try Self.message(id)
            #expect(throws: error) {
                var handshake = PairingHandshake()
                return try handshake.receive(message)
            }
        }
    }

    @Test func messagesOutOfOrderAreProtocolViolations() throws {
        let message = try Self.message("tv2c_secret_ack")
        #expect(throws: TVError.protocolViolation("Unexpected pairing message")) {
            var handshake = PairingHandshake()
            return try handshake.receive(message)
        }
    }
}

@Suite("Message inbox", .timeLimit(.minutes(1)))
struct MessageInboxTests {
    @Test func messagesComeOutInOrderEvenAfterClose() async throws {
        let inbox = MessageInbox<Int>(clock: ManualClock())
        inbox.deliver(1)
        inbox.deliver(2)
        inbox.close(.unreachable)
        inbox.deliver(3)
        #expect(try await inbox.next(timeout: nil) == 1)
        #expect(try await inbox.next(timeout: .seconds(1)) == 2)
        await #expect(throws: TVError.unreachable) {
            try await inbox.next(timeout: nil)
        }
    }

    @Test func aWaitingReaderGetsTheNextMessage() async throws {
        let inbox = MessageInbox<String>(clock: ManualClock())
        let reader = Task {
            try await inbox.next(timeout: nil)
        }
        await Task.yield()
        inbox.deliver("hello")
        let message = try await reader.value
        #expect(message == "hello")
    }

    @Test func waitingTimesOut() async throws {
        let clock = ManualClock()
        let inbox = MessageInbox<Int>(clock: clock)
        let reader = Task {
            try await inbox.next(timeout: .seconds(10))
        }
        await clock.waitForSleepers(1)
        clock.advance(by: .seconds(10))
        await #expect(throws: TVError.timedOut) {
            try await reader.value
        }
        inbox.deliver(5)
        #expect(try await inbox.next(timeout: nil) == 5)
    }

    @Test func cancellingAReadKeepsTheMessageForTheNextOne() async throws {
        let inbox = MessageInbox<Int>(clock: ManualClock())
        let reader = Task {
            try await inbox.next(timeout: nil)
        }
        await Task.yield()
        reader.cancel()
        await #expect(throws: TVError.cancelled) {
            try await reader.value
        }
        inbox.deliver(9)
        #expect(try await inbox.next(timeout: nil) == 9)
    }

    @Test func tooManyBufferedMessagesCloseTheInbox() async throws {
        let inbox = MessageInbox<Int>(clock: ManualClock())
        for value in 0...MessageInbox<Int>.maximumBufferedMessages {
            inbox.deliver(value)
        }
        for value in 0..<MessageInbox<Int>.maximumBufferedMessages {
            #expect(try await inbox.next(timeout: nil) == value)
        }
        await #expect(throws: TVError.protocolViolation("Too many messages")) {
            try await inbox.next(timeout: nil)
        }
    }
}
