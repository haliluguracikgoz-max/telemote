import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import TransportTesting

@testable import LGWebOS

/// One entry of `fuzz-messages.json`, with its generator expanded.
struct FuzzMessage: Sendable {
    var name: String
    var text: String
    var expect: String

    static func corpus() throws -> [FuzzMessage] {
        try LGFixtures.cases("fuzz-messages.json").map { entry in
            let name = try #require(entry["name"]?.stringValue)
            let expect = try #require(entry["expect"]?.stringValue, "\(name)")
            if let text = entry["text"]?.stringValue {
                return FuzzMessage(name: name, text: text, expect: expect)
            }
            let generator = try #require(entry["generator"], "\(name)")
            let unit = try #require(generator["repeat"]?.stringValue, "\(name)")
            let count = try #require(generator["count"]?.intValue, "\(name)")
            let prefix = generator["prefix"]?.stringValue ?? ""
            let suffix = generator["suffix"]?.stringValue ?? ""
            let text = prefix + String(repeating: unit, count: count) + suffix
            return FuzzMessage(name: name, text: text, expect: expect)
        }
    }
}

/// Serialized, a minute per test at most, with a bounded number of rounds that yield now and then:
/// on a small CI runner several CPU-bound fuzz loops at once leave the controller tests (5 s
/// timeouts) without a thread.
@Suite("LG fuzzing", .serialized, .timeLimit(.minutes(1)))
struct LGFuzzTests {
    static let main = LGEndpoint(usesTLS: true, port: 3_001)
    /// Rounds of each generated fuzz test (fixed seeds, so every run sees the same inputs).
    static let rounds = 1_000
    /// A fuzz loop lets other tasks run after this many rounds.
    static let yieldInterval = 50

    @Test func theCorpusIsHandledAsDocumented() throws {
        let corpus = try FuzzMessage.corpus()
        #expect(corpus.count >= 35)
        for message in corpus {
            check(message, decoded: try? SSAPCodec.decode(message.text))
        }
    }

    @Test func mutatedFixtureFramesNeverCrash() async throws {
        let frames = try SSAPCodecTests.mainFrames(from: "tv").map { $0.frame.jsonText }
        try #require(frames.count >= 120)
        var generator = SplitMix64(seed: 0x4C47_5753_5341_5000)
        var decoded = 0
        for round in 0..<Self.rounds {
            if round.isMultiple(of: Self.yieldInterval) {
                await Task.yield()
            }
            let mutated = Self.mutate(frames[round % frames.count], using: &generator)
            guard let inbound = try? SSAPCodec.decode(mutated) else { continue }
            decoded += 1
            Self.exercise(inbound)
        }
        #expect(decoded > 0)
    }

    @Test func randomTextNeverCrashes() async {
        var generator = SplitMix64(seed: 2_026)
        let alphabet = Array(#"{}[]":,.-+eE0123456789truefalsnl \"#.unicodeScalars)
        var overlongNames = 0
        for round in 0..<Self.rounds {
            if round.isMultiple(of: Self.yieldInterval) {
                await Task.yield()
            }
            var view = String.UnicodeScalarView()
            for _ in 0..<Int.random(in: 0...96, using: &generator) {
                if Bool.random(using: &generator), let scalar = alphabet.randomElement(using: &generator) {
                    view.append(scalar)
                } else {
                    view.append(Self.latin1Scalar(using: &generator))
                }
            }
            let text = String(view)
            if let inbound = try? SSAPCodec.decode(text) {
                Self.exercise(inbound)
            }
            if let name = LGText.displayName(text), name.count > LGText.maximumNameLength {
                overlongNames += 1
            }
            _ = LGText.identifier(text)
            _ = LGHelloInfo.majorVersion(text)
            _ = SSAPError(errorString: text)
            _ = LGPointerSocket.isValidPath(text)
            _ = LGIcons.url(text, tvHost: LGFixtures.tvHost)
            _ = LGHost.isSame(text, as: LGFixtures.tvHost)
            _ = LGClientKey.isUsable(text)
        }
        #expect(overlongNames == 0)
    }

    @Test func pointerPathsStayOnTheTV() async {
        var generator = SplitMix64(seed: 0x5054_5253)
        var escapes: [String] = []
        for round in 0..<Self.rounds {
            if round.isMultiple(of: Self.yieldInterval) {
                await Task.yield()
            }
            let path = Self.mutate(LGPointerTests.socketPath, using: &generator)
            guard let url = LGPointerSocket.url(socketPath: path, tvHost: LGFixtures.tvHost, main: Self.main) else {
                continue
            }
            if !Self.staysOnTheTV(url) {
                escapes.append(path)
            }
        }
        #expect(escapes.isEmpty, "\(escapes.prefix(5))")
    }

    @Test func theControllerSurvivesTheCorpus() async throws {
        // The reply to the command below waits behind the corpus, whose megabyte entries take a
        // debug build on a small runner several seconds to parse: allow more than the usual 5 s.
        var timing = LGTiming()
        timing.commandTimeout = .seconds(30)
        let (tv, controller) = try await FakeLGTV.connected(timing: timing)
        for message in try FuzzMessage.corpus() {
            tv.core.send(message.text)
        }
        try await controller.perform(.setMute(false))
        let state = await controller.state
        #expect(state.connection == .connected)
        #expect(state.volume == VolumeState(level: 9, isMuted: false))
        #expect(tv.core.latestMain?.closed == false)
    }

    @Test func anUnusableReplyFailsTheRequest() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        let unusable: FixtureJSON = ["type": "response", "id": "0", "payload": "yes"]
        tv.core.update { $0.replies[LGURI.setMute] = unusable }
        await #expect(throws: TVError.protocolViolation("SSAP request failed")) {
            try await controller.perform(.setMute(true))
        }
        let state = await controller.state
        #expect(state.connection == .connected)
    }

    // MARK: - Helpers

    /// The URL names the TV, a WebSocket scheme and a pointer socket path, and nothing else.
    static func staysOnTheTV(_ url: URL) -> Bool {
        guard let components = URLComponents(url: url, resolvingAgainstBaseURL: false),
            components.host == LGFixtures.tvHost,
            components.scheme == "wss" || components.scheme == "ws",
            components.user == nil, components.password == nil,
            components.query == nil, components.fragment == nil
        else { return false }
        return LGPointerSocket.isValidPath(components.path)
    }

    /// What `expect` promises for one corpus entry, checked on the decoded frame.
    private func check(_ message: FuzzMessage, decoded: SSAPInbound?) {
        let comment = Comment(rawValue: message.name)
        let payload = decoded?.testPayload ?? [:]
        switch message.expect {
        case "ignore-frame":
            switch decoded {
            case nil, .ignored?:
                break
            case .response(let id, _)?:
                #expect(Int(id) == nil, comment)  // an id this client never uses
            default:
                Issue.record(comment)
            }
        case "ignore-frame-or-parse":
            #expect(decoded == nil || decoded?.testID == "1", comment)
        case "fail-request":
            #expect(decoded?.testID == "1", comment)
            #expect(Self.isFailure(decoded), comment)
        case "treat-payload-as-empty":
            #expect(decoded == .response(id: "1", payload: [:]), comment)
        case "reject-field-values":
            #expect(decoded?.testID == "1", comment)
            #expect(LGVolumeStatus(payload: payload) == nil, comment)
            #expect(LGForegroundApp.appID(from: payload) == nil, comment)
        case "refuse-to-connect":
            let path = payload["socketPath"]?.stringValue ?? ""
            #expect(!path.isEmpty, comment)
            #expect(LGPointerSocket.url(socketPath: path, tvHost: LGFixtures.tvHost, main: Self.main) == nil, comment)
        case "fail-pairing":
            #expect(decoded?.testID == LGLink.registerID, comment)
            #expect(throws: TVError.self, comment) { try LGClientKey.parse(payload) }
        case "cap-list":
            let apps = LGLaunchPoints.apps(from: payload, tvHost: LGFixtures.tvHost)
            #expect(apps?.map(\.id) == ["a"], comment)
        case "close-1009":
            #expect(message.text.utf8.count > SSAPCodec.limits.maximumBytes, comment)
            #expect(decoded == nil, comment)
        case "parse-deterministically":
            #expect(decoded == (try? SSAPCodec.decode(message.text)), comment)
        case "sanitize-display":
            let title = LGText.displayName(payload["title"]?.stringValue)
            #expect(title.map(Self.isClean) != false, comment)
        default:
            Issue.record("Unknown expectation \(message.expect) in \(message.name)")
        }
    }

    static func isFailure(_ inbound: SSAPInbound?) -> Bool {
        guard case .failure? = inbound?.outcome else { return false }
        return true
    }

    /// No control characters, bidirectional controls or line separators.
    static func isClean(_ text: String) -> Bool {
        text.unicodeScalars.allSatisfy { scalar in
            switch scalar.properties.generalCategory {
            case .control, .surrogate, .lineSeparator, .paragraphSeparator:
                return false
            default:
                return !(0x202A...0x202E).contains(scalar.value) && !(0x2066...0x2069).contains(scalar.value)
            }
        }
    }

    /// Runs every payload decoder on a frame and checks the bounds they promise.
    static func exercise(_ inbound: SSAPInbound) {
        _ = inbound.outcome
        guard let payload = inbound.testPayload else { return }
        let host = LGFixtures.tvHost
        if let level = LGVolumeStatus(payload: payload)?.level {
            #expect((0...100).contains(level))
        }
        _ = LGPowerState(payload: payload)
        _ = LGForegroundApp.appID(from: payload)
        _ = LGServices.names(from: payload)
        _ = LGNetworkInfo.macAddresses(from: payload)
        _ = LGKeyboard.isFocused(payload)
        _ = LGLaunchPoints.change(from: payload, tvHost: host)
        _ = LGInputs.inputs(from: payload)
        _ = LGChannels.channels(from: payload)
        _ = try? LGClientKey.parse(payload)
        _ = LGHelloInfo(payload: payload)
        if let apps = LGLaunchPoints.apps(from: payload, tvHost: host) {
            #expect(apps.count <= LGLaunchPoints.maximumCount)
            #expect(apps.allSatisfy { $0.name.count <= LGText.maximumNameLength && isClean($0.name) })
        }
        if let path = payload["socketPath"]?.stringValue {
            _ = LGPointerSocket.url(socketPath: path, tvHost: host, main: main)
        }
    }

    /// One to four random edits: a replaced character, a deleted or repeated run, an inserted JSON
    /// token or a cut.
    static func mutate(_ text: String, using generator: inout SplitMix64) -> String {
        let tokens = ["{", "}", "[", "]", "\"", "\\", ":", ",", "null", "-1", "1e999", "\\u0000", "\\ud800", "true"]
        var scalars = Array(text.unicodeScalars)
        for _ in 0..<Int.random(in: 1...4, using: &generator) {
            guard !scalars.isEmpty else { break }
            let index = Int.random(in: 0..<scalars.count, using: &generator)
            switch Int.random(in: 0..<5, using: &generator) {
            case 0:
                scalars[index] = latin1Scalar(using: &generator)
            case 1:
                let end = min(scalars.count, index + Int.random(in: 1...16, using: &generator))
                scalars.removeSubrange(index..<end)
            case 2:
                let end = min(scalars.count, index + Int.random(in: 1...32, using: &generator))
                let run = Array(scalars[index..<end])
                scalars.insert(contentsOf: run, at: index)
            case 3:
                let token = tokens.randomElement(using: &generator) ?? "{"
                scalars.insert(contentsOf: Array(token.unicodeScalars), at: index)
            default:
                scalars.removeSubrange(index...)
            }
        }
        var view = String.UnicodeScalarView()
        view.append(contentsOf: scalars)
        return String(view)
    }

    static func latin1Scalar(using generator: inout SplitMix64) -> Unicode.Scalar {
        Unicode.Scalar(UInt8.random(in: 0...255, using: &generator))
    }
}
