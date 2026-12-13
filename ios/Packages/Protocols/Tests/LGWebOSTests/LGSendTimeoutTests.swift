import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import LGWebOS

/// A send that does not complete ends as `.timedOut` once `PendingReplies` bounds it (issue #21).
/// That is no refusal by the TV: the key stays, nothing marks it refused, and the next automatic
/// connect registers with it.
@Suite("LG send time-outs", .timeLimit(.minutes(1)))
struct LGSendTimeoutTests {
    @Test(arguments: ["hello", "register"])
    func aSendThatTimesOutKeepsThePairing(frameType: String) async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.sendTimesOut = [frameType]
        let tv = try FakeLGTV(options, credentials: FakeLGTV.paired())
        let controller = tv.controller()
        await #expect(throws: TVError.timedOut) {
            try await controller.connect(pairing: nil)
        }
        #expect(await controller.state.connection == .failed(.timedOut))
        #expect(await tv.credentials == FakeLGTV.paired())

        tv.core.update { $0.sendTimesOut = [] }
        try await controller.connect(pairing: nil)
        #expect(await controller.state.connection == .connected)
        let sentKeys = tv.core.frames(ofType: "register").map { $0["payload"]?["client-key"]?.stringValue }
        #expect(sentKeys == [LGFixtures.clientKey])
        let stored = try #require(await tv.credentials)
        #expect(stored.clientKey == LGFixtures.clientKey)
        #expect(stored.extras[LGCredentialKey.keyRefused] == nil)
    }

    @Test func aRegisterThatTimesOutBeforeThePromptIsNoPairingTimeOut() async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.sendTimesOut = ["register"]
        let tv = try FakeLGTV(options)
        let controller = tv.controller()
        let pairing = RecordingPairing()
        await #expect(throws: TVError.timedOut) {
            try await controller.connect(pairing: pairing)
        }
        #expect(await controller.state.connection == .failed(.timedOut))
        #expect(pairing.events.isEmpty)
        #expect(await tv.credentials == nil)
    }
}

/// A main socket whose sends of some SSAP frame types fail with `.timedOut`, the way
/// `PendingReplies` reports a send that does not complete in time.
final class TimingOutSendConnection: WebSocketConnection {
    private let base: FakeWebSocketConnection
    private let frameTypes: Set<String>

    init(_ base: FakeWebSocketConnection, timingOut frameTypes: Set<String>) {
        self.base = base
        self.frameTypes = frameTypes
    }

    var peerCertificate: PeerCertificate? {
        base.peerCertificate
    }

    var messages: AsyncThrowingStream<WebSocketMessage, any Error> {
        base.messages
    }

    func send(_ message: WebSocketMessage) async throws {
        if case .text(let text) = message, let type = Self.frameType(of: text), frameTypes.contains(type) {
            throw TVError.timedOut
        }
        try await base.send(message)
    }

    func close() async {
        await base.close()
    }

    private static func frameType(of text: String) -> String? {
        let object = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any]
        return object?["type"] as? String
    }
}
