import Foundation
import RemoteCore
import Testing

@testable import RokuECP

/// The controller under hostile answers: mutated, cut, random, token-soup and oversized bodies,
/// while connecting and while connected. It never crashes or hangs. A bad device-info fails the
/// connect with `TVError.protocolViolation`; bad optional answers are skipped; a bad list or query
/// answer throws without dropping the connection; good answers afterwards work again. Seeded, so
/// a failure repeats exactly.
@Suite struct RokuECPHostileAnswerTests {
    /// The answers connect reads, and the fixture each one normally comes from.
    private static let connectAnswers = [
        ("GET /query/device-info", "device-info-tv"),
        ("GET /query/apps", "apps-tv"),
        ("GET /query/active-app", "active-app-home"),
        ("GET /query/tv-channels", "tv-channels"),
        ("GET /query/audio-device", "audio-device"),
    ]

    /// The answers lists and queries read while connected.
    private static let queryAnswers = [
        ("GET /query/apps", "apps-tv"),
        ("GET /query/tv-channels", "tv-channels"),
        ("GET /query/active-app", "active-app-home"),
        ("GET /query/media-player", "media-player-close"),
        ("GET /query/icon/12", "icon-app"),
    ]

    @Test(.timeLimit(.minutes(1)))
    func hostileAnswersWhileConnecting() async throws {
        let tv = try FixtureTV()
        let controller = tv.controller()
        var generator = SplitMix64(seed: 0x5EED_0009)
        for round in 0..<150 {
            let (request, fixture) = Self.connectAnswers[round % Self.connectAnswers.count]
            let kind = round / Self.connectAnswers.count
            let body = Self.hostileBody(from: try Self.body(of: fixture), kind: kind, using: &generator)
            tv.respond(to: request, with: .bytes(status: 200, body: Data(body)))
            if let failure = await Self.connectFailure(controller, request: request) {
                Issue.record("round \(round): \(failure) for \(Data(body).prefix(512).base64EncodedString())")
                return
            }
            tv.respond(to: request, with: .fixture(fixture))
            try await controller.connect(pairing: nil)
            try await controller.perform(.key(.home, .tap))
        }
    }

    @Test(.timeLimit(.minutes(1)))
    func hostileListAndQueryAnswersKeepTheConnection() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        var generator = SplitMix64(seed: 0x5EED_000A)
        for round in 0..<150 {
            let (request, fixture) = Self.queryAnswers[round % Self.queryAnswers.count]
            let kind = round / Self.queryAnswers.count
            let body = Self.hostileBody(from: try Self.body(of: fixture), kind: kind, using: &generator)
            tv.respond(to: request, with: .bytes(status: 200, body: Data(body)))
            if let failure = await Self.queryFailure(controller, request: request) {
                Issue.record("round \(round): \(failure) for \(Data(body).prefix(512).base64EncodedString())")
                return
            }
            guard await controller.state.connection == .connected else {
                Issue.record("round \(round): a bad answer to \(request) dropped the connection")
                return
            }
            tv.respond(to: request, with: .fixture(fixture))
        }
        try await controller.perform(.key(.home, .tap))
        let apps = try await controller.apps()
        #expect(!apps.isEmpty)
    }

    private static func body(of fixture: String) throws -> [UInt8] {
        Array(try RokuFixtures.manifest().httpCase(fixture).responseBody())
    }

    /// By `kind`, in turn: a mutation of the normal answer, a cut of it, random bytes, a soup of XML
    /// pieces, and the normal answer padded past every size limit. The rounds step through the
    /// answers first and the kinds second, so every answer meets every kind.
    private static func hostileBody(from normal: [UInt8], kind: Int, using generator: inout SplitMix64) -> [UInt8] {
        switch kind % 5 {
        case 0:
            return ECPFuzzTests.mutate(normal, using: &generator)
        case 1:
            return Array(normal.prefix(Int.random(in: 0..<max(1, normal.count), using: &generator)))
        case 2:
            var bytes: [UInt8] = []
            for _ in 0..<Int.random(in: 0...256, using: &generator) {
                bytes.append(UInt8.random(in: 0...255, using: &generator))
            }
            return bytes
        case 3:
            var bytes: [UInt8] = []
            for _ in 0..<Int.random(in: 1...48, using: &generator) {
                bytes += ECPFuzzTests.pick(ECPFuzzTests.tokens, using: &generator) ?? []
            }
            return bytes
        default:
            return normal + Array(repeating: UInt8(ascii: " "), count: ECPXML.maximumBytes)
        }
    }

    /// Nil when connect followed the rules: device-info that cannot be read fails it with a
    /// protocol violation; any other bad answer is optional and skipped. A mutation may leave an
    /// answer readable, so a connect that succeeds is always right, and so is `limitedMode` for a
    /// device-info that still reads and says control is refused.
    private static func connectFailure(_ controller: RokuECPController, request: String) async -> String? {
        do {
            try await controller.connect(pairing: nil)
            return nil
        } catch let error as TVError where request == "GET /query/device-info" && Self.isDeviceInfoFailure(error) {
            return nil
        } catch {
            return "connect threw \(error) with a bad answer to \(request)"
        }
    }

    private static func isDeviceInfoFailure(_ error: TVError) -> Bool {
        error.isProtocolViolation || error == .limitedMode
    }

    /// Nil when the list or query read the answer or refused it as a protocol violation.
    private static func queryFailure(_ controller: RokuECPController, request: String) async -> String? {
        do {
            switch request {
            case "GET /query/apps":
                _ = try await controller.apps()
                _ = try await controller.inputs()
            case "GET /query/tv-channels":
                _ = try await controller.channels()
            case "GET /query/active-app":
                // The input list reads active-app alongside: a bad answer there must not fail it.
                do {
                    _ = try await controller.inputs()
                } catch {
                    return "inputs() threw \(error) for a bad active-app answer"
                }
                _ = try await controller.activeApp()
            case "GET /query/media-player":
                _ = try await controller.mediaPlayer()
            default:
                _ = try await controller.iconData(forApp: "12")
            }
            return nil
        } catch let error as TVError where error.isProtocolViolation {
            return nil
        } catch {
            return "\(request) threw \(error)"
        }
    }
}
