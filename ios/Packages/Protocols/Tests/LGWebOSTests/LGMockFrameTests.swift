#if os(macOS)
import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import LGWebOS

/// Malformed and oversized WebSocket frames from the TV, the tv-to-client cases of
/// `fuzz-frames.json`, through the real Network.framework transport with the app's 8 MiB message
/// limit. They run in the serialized mock TV suite. Reading frames is the transport's work, and it
/// never delivers a message over the limit (`HostileServerTests` in Transport). The adapter's work
/// is what follows: the link ends with `.disconnected`, or the frame is ignored and the link keeps
/// working. A transport that stalls on a frame gets no further: the keep-alive, shortened here,
/// ends the link. Either way nothing hangs, the key stays, and the next automatic connect uses it
/// without a prompt.
extension LGMockTVIntegrationTests {
    /// The tv-to-client cases of `fuzz-frames.json`, in the fixture's order.
    static let malformedFrames = [
        "tv.masked-frame",
        "tv.reserved-opcode",
        "tv.rsv1-set",
        "tv.control-too-long",
        "tv.fragmented-ping",
        "tv.continuation-without-start",
        "tv.new-message-inside-fragmented",
        "tv.invalid-utf8",
        "tv.binary-frame",
        "tv.length-64bit-msb",
        "tv.length-not-minimal",
        "tv.truncated-header",
        "tv.truncated-payload",
        "tv.close-invalid-code",
        "tv.close-1byte-payload",
        "tv.oversized-announced",
        "tv.unsolicited-pong",
        "tv.ping-with-payload",
    ]

    /// After these no client can go on: the TV closes the TCP connection in the middle of a frame.
    static let framesThatEndTheLink: Set = [
        "tv.truncated-header",
        "tv.truncated-payload",
    ]

    @Test func theMalformedFramesAreTheFixtureCases() throws {
        let cases = try LGFixtures.cases("fuzz-frames.json").filter { $0["direction"]?.stringValue == "tv-to-client" }
        #expect(cases.compactMap { $0["name"]?.stringValue } == Self.malformedFrames)
    }

    @Test(arguments: LGMockTVIntegrationTests.malformedFrames)
    func aMalformedFrameEndsTheLinkOrIsIgnored(frame: String) async throws {
        let mock = try await MockLGTV.start()
        defer { mock.stop() }
        let store = InMemoryCredentialStore()
        var timing = LGTiming()
        timing.commandTimeout = .seconds(3)
        timing.keepAliveInterval = .milliseconds(500)
        timing.keepAliveTimeout = .seconds(2)
        let controller = mock.controller(credentials: store, timing: timing)
        try await controller.connect(pairing: RecordingPairing())
        let paired = try #require(try await store.credentials(for: MockLGTV.deviceID))
        let keys = try await mock.state()["clientKeyCount"]?.intValue

        let injected = try await mock.control("inject", ["frame": .string(frame), "to": "registered"])
        #expect(injected["sentTo"]?.intValue == 1)
        let alive = await Self.answers(controller)
        let expected: ConnectionState = alive ? .connected : .disconnected
        let state = try await MockLGTV.settledState(of: controller) { $0.connection == expected }
        #expect(state.connection == expected)
        if Self.framesThatEndTheLink.contains(frame) {
            #expect(!alive, "The link outlived \(frame)")
        }

        // The key stays, and the next automatic connect uses it: no prompt, no new key.
        if !alive {
            try await controller.connect(pairing: nil)
        }
        #expect(await Self.answers(controller))
        #expect(try await store.credentials(for: MockLGTV.deviceID) == paired)
        #expect(try await mock.state()["clientKeyCount"]?.intValue == keys)
        await controller.disconnect()
    }

    /// True when the TV answers a command on the controller's link.
    static func answers(_ controller: LGWebOSController) async -> Bool {
        do {
            try await controller.perform(.setMute(false))
            return true
        } catch {
            return false
        }
    }
}
#endif
