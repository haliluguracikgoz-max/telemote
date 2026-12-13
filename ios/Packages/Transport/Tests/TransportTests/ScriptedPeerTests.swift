import Foundation
import Testing
import TransportTesting

@testable import Transport

@Suite("Scripted WebSocket peer", .timeLimit(.minutes(1)))
struct ScriptedWebSocketTests {
    @Test func followsTheScript() async throws {
        let connection = ScriptedWebSocketConnection([
            .expect(.jsonContaining(["method": "hello"])),
            .reply(.text(#"{"type":"welcome"}"#)),
            .expect(.text("bye")),
            .close,
        ])
        try await connection.send(.text(#"{"id":1,"method":"hello"}"#))
        var iterator = connection.messages.makeAsyncIterator()
        #expect(try await iterator.next() == .text(#"{"type":"welcome"}"#))
        try await connection.send(.text("bye"))
        #expect(try await iterator.next() == nil)
        await connection.waitUntilFinished()
        #expect(connection.violations.isEmpty)
        #expect(connection.closed)
        await #expect(throws: TransportError.closed) {
            try await connection.send(.text("late"))
        }
    }

    @Test func recordsMismatchesAndCarriesOn() async throws {
        let connection = ScriptedWebSocketConnection([.expect(.text("a")), .expect(.json(["x": 1]))])
        try await connection.send(.text("b"))
        try await connection.send(.text(#"{ "x": 1.0 }"#))
        await connection.waitUntilFinished()
        #expect(connection.violations == ["step 1: expected text a, got text b"])
        #expect(connection.sent == [.text("b"), .text(#"{ "x": 1.0 }"#)])
    }

    @Test func strictScriptsFlagExtraMessages() async throws {
        let connection = ScriptedWebSocketConnection([.reply(.text("hi"))])
        try await connection.send(.text("extra"))
        #expect(await connection.end() == ["after the script: unexpected text extra"])

        let lenient = ScriptedWebSocketConnection([.reply(.text("hi"))], strict: false)
        try await lenient.send(.text("extra"))
        #expect(await lenient.end().isEmpty)
    }

    @Test func anUnfinishedScriptIsAViolation() async {
        let connection = ScriptedWebSocketConnection([.expect(.binary(Data([1, 2])))])
        #expect(await connection.end() == ["step 1: expected binary 0102, but the adapter closed the connection"])
    }

    @Test func pausesThroughTheInjectedFunction() async throws {
        let pauses = Locked<[Duration]>([])
        let connection = ScriptedWebSocketConnection([.pause(.seconds(30)), .reply(.text("late"))]) { duration in
            pauses.withLock { $0.append(duration) }
        }
        var iterator = connection.messages.makeAsyncIterator()
        #expect(try await iterator.next() == .text("late"))
        #expect(pauses.value == [.seconds(30)])
    }

    @Test func failingDropsTheConnection() async throws {
        let connection = ScriptedWebSocketConnection([.fail(.connectionFailed)])
        await #expect(throws: TransportError.connectionFailed) {
            for try await _ in connection.messages {}
        }
        #expect(connection.closed)
    }
}

@Suite("WebSocket transcripts")
struct WebSocketTranscriptTests {
    @Test func convertsFramesToSteps() throws {
        let frames: [FixtureJSON] = [
            ["from": "tv", "json": ["event": "ms.channel.connect"], "evidence": "V2"],
            ["from": "app", "json": ["method": "ms.remote.control"], "minGapMs": 300],
            ["from": "tv", "none": true, "forMs": 20],
            ["from": "tv", "json": ["event": "x"], "repeat": 2, "delayMs": 5],
            ["from": "app", "ping": "00"],
            ["from": "mock", "expectState": ["power": "on"]],
            ["from": "tv", "eof": true],
        ]
        #expect(
            try summary(WebSocketTranscript.steps(frames)) == [
                #"reply {"event":"ms.channel.connect"}"#,
                #"expect JSON {"method":"ms.remote.control"}"#,
                "pause 20 ms",
                "pause 5 ms",
                #"reply {"event":"x"}"#,
                #"reply {"event":"x"}"#,
                "fail closed",
            ])
    }

    @Test func filtersOneChannel() throws {
        let frames: [FixtureJSON] = [
            ["from": "client", "on": "main", "json": ["type": "hello", "id": "0", "payload": [:]]],
            ["from": "client", "on": "pointer", "text": "type:button\nname:UP\n\n", "meaning": ["type": "button"]],
            ["from": "user", "action": "accept-prompt"],
            ["from": "clock", "ms": 1_000],
            ["from": "client", "on": "udp", "port": 9, "hex": "ff"],
            ["from": "tv", "on": "main", "silenceMs": 10],
            ["from": "tv", "on": "main", "closes": true],
        ]
        #expect(
            try summary(WebSocketTranscript.steps(frames, channel: "main")) == [
                #"expect JSON {"id":"0","payload":{},"type":"hello"}"#,
                "pause 1000 ms",
                "pause 10 ms",
                "close",
            ])
    }

    @Test func refusesWhatItCannotReplay() {
        #expect(throws: WebSocketTranscript.UnsupportedFrame(index: 0, reason: "unsupported key `expectState`")) {
            try WebSocketTranscript.steps([["from": "tv", "expectState": [:]]])
        }
        #expect(throws: WebSocketTranscript.UnsupportedFrame(index: 1, reason: "unknown side `remote`")) {
            try WebSocketTranscript.steps([["from": "tv", "text": "a"], ["from": "remote", "text": "b"]])
        }
        let reason = "an adapter frame needs `json` or `text`"
        let payloadless = WebSocketTranscript.UnsupportedFrame(index: 0, reason: reason)
        #expect(throws: payloadless) {
            try WebSocketTranscript.steps([["from": "app", "eof": true]])
        }
        #expect(throws: (any Error).self) {
            try WebSocketTranscript.steps([["from": "tv", "json": [:], "repeat": 0]])
        }
    }

    @Test func replaysEveryRecordedSession() throws {
        for file in ["ws-keys", "ws-connect-port8001", "ws-ping", "ws-power-frame", "ws-app-launch-no-ack"] {
            let fixture = try Fixtures.json("shared/protocol-fixtures/samsung/\(file).json")
            let frames = try #require(fixture["frames"]?.arrayValue, "\(file)")
            #expect(try !WebSocketTranscript.steps(frames).isEmpty, "\(file)")
        }
        for file in ["handshake", "ssap-power", "subscriptions", "errors"] {
            let fixture = try Fixtures.json("shared/protocol-fixtures/lg/\(file).json")
            for testCase in fixture["cases"]?.arrayValue ?? [] {
                let steps = testCase["steps"]?.arrayValue ?? []
                _ = try WebSocketTranscript.steps(steps, channel: "main")
            }
        }
    }

    private func summary(_ steps: [WebSocketScriptStep]) -> [String] {
        steps.map { step in
            switch step {
            case .expect(let matcher):
                return "expect \(matcher)"
            case .reply(.text(let text)):
                return "reply \(text)"
            case .reply(.binary(let data)):
                return "reply \(Fixtures.hex(data))"
            case .pause(let duration):
                let components = duration.components
                return "pause \(components.seconds * 1_000 + components.attoseconds / 1_000_000_000_000_000) ms"
            case .close:
                return "close"
            case .fail(let error):
                return "fail \(error)"
            }
        }
    }
}

@Suite("Scripted stream peer", .timeLimit(.minutes(1)))
struct ScriptedStreamTests {
    @Test func matchesBytesAcrossChunks() async throws {
        let connection = ScriptedStreamConnection([
            .expect(Data([1, 2, 3, 4])),
            .reply(Data([9])),
            .expect(Data([5])),
        ])
        try await connection.send(Data([1, 2]))
        try await connection.send(Data([3, 4, 5]))
        var iterator = connection.incoming.makeAsyncIterator()
        #expect(try await iterator.next() == Data([9]))
        #expect(await connection.end().isEmpty)
        #expect(connection.sent == [Data([1, 2]), Data([3, 4, 5])])
    }

    @Test func reportsWrongAndExtraBytes() async throws {
        let connection = ScriptedStreamConnection([.expect(Data([1, 2]))])
        try await connection.send(Data([1, 3, 7]))
        #expect(await connection.end() == ["step 1: expected 0102, got 0103", "after the script: unexpected 07"])
    }

    @Test func closesAndFails() async throws {
        let closing = ScriptedStreamConnection([.reply(Data([1])), .close])
        var received: [Data] = []
        for try await chunk in closing.incoming {
            received.append(chunk)
        }
        #expect(received == [Data([1])])
        await #expect(throws: TransportError.closed) {
            try await closing.send(Data([2]))
        }

        let failing = ScriptedStreamConnection([.fail(.timedOut)])
        await #expect(throws: TransportError.timedOut) {
            for try await _ in failing.incoming {}
        }
    }
}

@Suite("Fake conveniences and latency", .timeLimit(.minutes(1)))
struct FakeConvenienceTests {
    let url = URL(string: "ws://192.168.1.2:8001/api/v2/channels/samsung.remote.control")

    @Test func connectorsHandOutConnectionsInOrder() async throws {
        let request = WebSocketRequest(url: try #require(url))
        let first = FakeWebSocketConnection()
        let second = FakeWebSocketConnection()
        let connector = FakeWebSocketConnector(connections: [first, second])
        let opened = try await connector.connect(request)
        let reopened = try await connector.connect(request)
        #expect(opened as? FakeWebSocketConnection === first)
        #expect(reopened as? FakeWebSocketConnection === second)
        await #expect(throws: TransportError.connectionRefused) {
            try await connector.connect(request)
        }
        #expect(connector.requests.count == 3)

        let refusing = FakeStreamConnector(failingWith: TransportError.timedOut)
        await #expect(throws: TransportError.timedOut) {
            try await refusing.connect(StreamRequest(host: "192.168.1.3", port: 6466, tls: .system))
        }
        #expect(refusing.requests.map(\.port) == [6466])
    }

    @Test func routesAnswerByMethodAndPath() async throws {
        let client = FakeHTTPClient(routes: [
            HTTPRoute(.get, "/query/device-info", text: "<device-info/>"),
            HTTPRoute(.post, "/keypress/Lit_%20"),
            HTTPRoute(.post, "*", status: 403, text: "ECP command not allowed in Limited mode."),
        ])
        let deviceInfo = try #require(URL(string: "http://192.168.1.5:8060/query/device-info"))
        let info = try await client.send(HTTPRequest(url: deviceInfo))
        #expect(info.status == 200)
        #expect(info.body == Data("<device-info/>".utf8))
        let space = try #require(URL(string: "http://192.168.1.5:8060/keypress/Lit_%20"))
        #expect(try await client.send(HTTPRequest(method: .post, url: space)).status == 200)
        let home = try #require(URL(string: "http://192.168.1.5:8060/keypress/Home"))
        #expect(try await client.send(HTTPRequest(method: .post, url: home)).status == 403)
        let missing = try #require(URL(string: "http://192.168.1.5:8060/query/apps"))
        #expect(try await client.send(HTTPRequest(url: missing)).status == 404)
        #expect(client.requests.count == 4)
    }

    @Test func latencyWrappersPauseWhereAsked() async throws {
        let pauses = Locked<[Duration]>([])
        let pause: LatencyPause = { duration in pauses.withLock { $0.append(duration) } }
        let latency = InjectedLatency(connect: .milliseconds(30), send: .milliseconds(5), receive: .milliseconds(7))
        let echo = FakeWebSocketConnection { message in [message] }
        let base = FakeWebSocketConnector(connection: echo)
        let connector = LatencyWebSocketConnector(base, latency: latency, pause: pause)
        let connection = try await connector.connect(WebSocketRequest(url: try #require(url)))
        try await connection.send(.text("ping"))
        var iterator = connection.messages.makeAsyncIterator()
        #expect(try await iterator.next() == .text("ping"))
        #expect(pauses.value == [.milliseconds(30), .milliseconds(5), .milliseconds(7)])

        let datagrams = FakeDatagramSender(broadcastAddresses: ["192.168.1.20": "192.168.1.255"])
        let slow = LatencyDatagramSender(datagrams, latency: latency, pause: pause)
        #expect(slow.directedBroadcastAddress(for: "192.168.1.20") == "192.168.1.255")
        try await slow.send(Data([1]), to: "192.168.1.20", port: 9)
        #expect(datagrams.sent.count == 1)
        #expect(pauses.value.last == .milliseconds(35))
    }
}
