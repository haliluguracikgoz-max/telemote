import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import SamsungTizen

/// A supported model year as the tests connect to it: its info fixture, what pairing stored, the
/// session fixture whose handshake the TV answers with, and the port it is reached on.
struct SamsungModelYear: CustomTestStringConvertible, Sendable {
    var info: String
    var credentials: DeviceCredentials
    var handshake: String
    var port: Int

    var testDescription: String { info }
}

/// The Source key (#27, docs/protocols/samsung.md §4.6): `.input` sends `KEY_SOURCE` alone on every
/// supported model year, and there is no input list, because no local API offers one.
@Suite("Samsung Source key", .timeLimit(.minutes(1)))
struct SamsungSourceKeyTests {
    /// 2016 sets are paired by name on port 8001; later sets keep a token for port 8002 (§4.1).
    static let years = [
        SamsungModelYear(
            info: "rest-device-info-2016",
            credentials: DeviceCredentials(extras: ["paired": "1"]),
            handshake: "ws-key-source",
            port: SamsungMessages.plainPort
        ),
        SamsungModelYear(
            info: "rest-device-info-2017",
            credentials: SamsungTestTV.pairedCredentials,
            handshake: "ws-connect-token-reuse",
            port: SamsungMessages.securePort
        ),
        SamsungModelYear(
            info: "rest-device-info-2020",
            credentials: SamsungTestTV.pairedCredentials,
            handshake: "ws-connect-token-reuse",
            port: SamsungMessages.securePort
        ),
        SamsungModelYear(
            info: "rest-device-info-frame-2022",
            credentials: SamsungTestTV.pairedCredentials,
            handshake: "ws-connect-pre-events",
            port: SamsungMessages.securePort
        ),
    ]

    /// What the app sends for the Source key (`ws-key-source.json`).
    static func sourceFrames() throws -> [JSONValue?] {
        try SamsungFixtures.frames(SamsungFixtures.load("ws-key-source"), from: "app").map(SamsungFixtures.json)
    }

    @Test(arguments: years)
    func theSourceKeyGoesOutOnEverySupportedYear(_ year: SamsungModelYear) async throws {
        let tv = try SamsungTestTV(info: year.info, credentials: year.credentials)
        let socket = try await tv.connectPaired(fixture: year.handshake)
        let state = await tv.controller.state
        #expect(state.connection == .connected)
        #expect(tv.connector.requests.compactMap(\.url.port) == [year.port])
        #expect(state.supportedKeys.contains(.input))
        #expect(!state.capabilities.contains(.inputList))
        try await tv.controller.perform(.key(.input, .tap))
        // After the app list request that every connection starts with: one KEY_SOURCE click and
        // nothing else, no arrows or Enter to pick an input.
        let expected = try Self.sourceFrames()
        #expect(socket.sentText.dropFirst().map(SamsungFixtures.json) == expected)
    }

    @Test func aHeldSourceKeyIsPressedAndReleased() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired()
        try await tv.controller.perform(.key(.input, .down))
        try await tv.controller.perform(.key(.input, .up))
        let expected = try [SamsungMessages.key("KEY_SOURCE", .press), SamsungMessages.key("KEY_SOURCE", .release)]
        #expect(Array(socket.sentText.dropFirst()) == expected)
    }

    @Test func thereIsNoInputListToReadOrSwitch() async throws {
        let tv = try SamsungTestTV(info: "rest-device-info-2020", credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired()
        await #expect(throws: TVError.unsupported) {
            try await tv.controller.perform(.switchInput(id: "HDMI1"))
        }
        await #expect(throws: TVError.unsupported) {
            _ = try await tv.controller.inputs()
        }
        // Nothing went to the TV for either: only the app list request of the connection.
        #expect(socket.sentText.count == 1)
    }
}
