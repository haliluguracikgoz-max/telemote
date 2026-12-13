#if canImport(Network) && os(macOS)
import Foundation
import Network
import Testing
import TransportTesting

@testable import Transport

// Integration tests of the Network.framework transports against in-process servers on loopback
// (127.0.0.1 counts as private, so trust on first use works there). Opt in on macOS:
//   TELEMOTE_INTEGRATION=1 swift test --package-path ios/Packages/Transport

@Suite("WebSocket on Network.framework", .enabled(if: Integration.isEnabled), .timeLimit(.minutes(1)))
struct NWWebSocketIntegrationTests {
    func open(
        _ server: EchoServer,
        scheme: String = "ws",
        host: String = "127.0.0.1",
        trust: ServerTrust = .system,
        options: NWWebSocketConnector.Options = .init()
    ) async throws -> any WebSocketConnection {
        let url = try #require(URL(string: "\(scheme)://\(host):\(server.port)/api/v2"))
        let request = WebSocketRequest(url: url, trust: trust, headers: ["X-Telemote-Test": "1"])
        return try await NWWebSocketConnector(options: options).connect(request)
    }

    @Test func echoesTextAndBinaryAndSendsHeaders() async throws {
        let server = try EchoServer(.init(kind: .webSocket))
        try await server.start()
        defer { server.stop() }
        let connection = try await open(server)
        var replies = connection.messages.makeAsyncIterator()
        try await connection.send(.text("hello"))
        #expect(try await replies.next() == .text("hello"))
        try await connection.send(.binary(Data([0, 1, 2, 255])))
        #expect(try await replies.next() == .binary(Data([0, 1, 2, 255])))
        #expect(server.requestHeaders.value["x-telemote-test"] == "1")
        #expect(server.requestHeaders.value["origin"] == nil)
        #expect(connection.peerCertificate == nil)
        await connection.close()
        #expect(try await replies.next() == nil)
    }

    @Test func sendStaysWithinTheLatencyBudget() async throws {
        let server = try EchoServer(.init(kind: .webSocket))
        try await server.start()
        defer { server.stop() }
        let connection = try await open(server)
        var replies = connection.messages.makeAsyncIterator()
        let clock = ContinuousClock()
        var durations: [Duration] = []
        for index in 0..<50 {
            let elapsed = try await clock.measure {
                try await connection.send(.text("{\"key\":\(index)}"))
            }
            durations.append(elapsed)
            _ = try await replies.next()
        }
        let p95 = durations.sorted()[durations.count * 95 / 100 - 1]
        #expect(p95 < .milliseconds(30), "p95 send time \(p95)")
        await connection.close()
    }

    @Test func answersPingsFromTheTV() async throws {
        let server = try EchoServer(.init(kind: .webSocket))
        try await server.start()
        defer { server.stop() }
        let connection = try await open(server)
        var replies = connection.messages.makeAsyncIterator()
        try await connection.send(.text("ready"))
        _ = try await replies.next()
        #expect(await server.pingFirstClient())
        await connection.close()
    }

    @Test func silenceFailsTheConnection() async throws {
        let server = try EchoServer(.init(kind: .webSocket, silent: true))
        try await server.start()
        defer { server.stop() }
        let url = try #require(URL(string: "ws://127.0.0.1:\(server.port)/"))
        let request = WebSocketRequest(url: url, idleTimeout: .milliseconds(600))
        let connection = try await NWWebSocketConnector().connect(request)
        let clock = ContinuousClock()
        let start = clock.now
        await #expect(throws: TransportError.timedOut) {
            for try await _ in connection.messages {}
        }
        #expect(start.duration(to: clock.now) < .seconds(2))
    }

    @Test func pongsKeepAQuietConnectionOpen() async throws {
        let server = try EchoServer(.init(kind: .webSocket, silent: true))
        try await server.start()
        defer { server.stop() }
        let keepAlive = WebSocketKeepAlive(pingInterval: .milliseconds(200), silenceTimeout: .milliseconds(800))
        let connection = try await open(server, options: .init(keepAlive: keepAlive))
        try await Task.sleep(for: .seconds(2))
        try await connection.send(.text("still here"))
        await connection.close()
    }

    @Test func trustsOnFirstUseAndPins() async throws {
        let identity = try await TestIdentities.make("wss-server")
        let server = try EchoServer(.init(kind: .webSocket, identity: identity.secIdentity))
        try await server.start()
        defer { server.stop() }

        let first = try await open(server, scheme: "wss", trust: .trustOnFirstUse(pinnedSHA256: nil))
        let certificate = try #require(first.peerCertificate)
        #expect(certificate.der == identity.certificateDER)
        #expect(certificate.sha256 == Hashing.sha256(identity.certificateDER))
        var replies = first.messages.makeAsyncIterator()
        try await first.send(.text("secure"))
        #expect(try await replies.next() == .text("secure"))
        await first.close()

        let pinned = try await open(server, scheme: "wss", trust: .trustOnFirstUse(pinnedSHA256: certificate.sha256))
        #expect(pinned.peerCertificate == certificate)
        await pinned.close()

        await #expect(throws: TransportError.tls(.certificateChanged)) {
            _ = try await open(server, scheme: "wss", trust: .trustOnFirstUse(pinnedSHA256: Data(count: 32)))
        }
        await #expect(throws: TransportError.tls(.untrustedHost)) {
            _ = try await open(server, scheme: "wss", host: "localhost", trust: .trustOnFirstUse(pinnedSHA256: nil))
        }
        await #expect(throws: TransportError.self) {
            _ = try await open(server, scheme: "wss", trust: .system)
        }
        await TestIdentities.remove("wss-server")
    }
}

@Suite("Streams and datagrams on Network.framework", .enabled(if: Integration.isEnabled), .timeLimit(.minutes(1)))
struct NWStreamIntegrationTests {
    func readAll(_ count: Int, from connection: any StreamConnection) async throws -> Data {
        var received = Data()
        for try await chunk in connection.incoming {
            received.append(chunk)
            if received.count >= count { break }
        }
        return received
    }

    @Test func tcpEchoesAndReportsRefusals() async throws {
        let server = try EchoServer(.init(kind: .stream))
        try await server.start()
        let port = server.port
        let connection = try await NWStreamConnector().connect(StreamRequest(host: "127.0.0.1", port: port))
        let payload = Data((0..<200_000).map { UInt8(truncatingIfNeeded: $0) })
        try await connection.send(payload)
        #expect(try await readAll(payload.count, from: connection) == payload)
        await connection.close()
        server.stop()
        try await Task.sleep(for: .milliseconds(200))
        await #expect(throws: TransportError.connectionRefused) {
            _ = try await NWStreamConnector().connect(StreamRequest(host: "127.0.0.1", port: port))
        }
    }

    @Test func tlsStreamsPresentTheClientCertificate() async throws {
        let serverIdentity = try await TestIdentities.make("tls-server")
        let clientIdentity = try await TestIdentities.make("tls-client")
        let server = try EchoServer(
            .init(kind: .stream, identity: serverIdentity.secIdentity, requiresClientCertificate: true)
        )
        try await server.start()
        defer { server.stop() }
        let request = StreamRequest(
            host: "127.0.0.1",
            port: server.port,
            tls: .trustOnFirstUse(pinnedSHA256: nil),
            clientIdentity: clientIdentity
        )
        let connection = try await NWStreamConnector().connect(request)
        try await connection.send(Data("pairing".utf8))
        #expect(try await readAll(7, from: connection) == Data("pairing".utf8))
        #expect(server.clientCertificates.value == [clientIdentity.certificateDER])
        #expect(connection.peerCertificate?.der == serverIdentity.certificateDER)
        await connection.close()
        await TestIdentities.remove("tls-server", "tls-client")
    }

    @Test func connectTimeoutsAreHonoured() async {
        let clock = ContinuousClock()
        let start = clock.now
        await #expect(throws: TransportError.self) {
            let request = StreamRequest(host: "10.255.255.1", port: 9, connectTimeout: .seconds(1))
            _ = try await NWStreamConnector().connect(request)
        }
        #expect(start.duration(to: clock.now) < .seconds(3))
    }

    @Test func datagramsArrive() async throws {
        let sink = try DatagramSink()
        try await sink.start()
        defer { sink.stop() }
        let sender = NWDatagramSender()
        try await sender.send(Data("magic".utf8), to: "127.0.0.1", port: sink.port)
        try await sender.send(Data("packet".utf8), to: "127.0.0.1", port: sink.port)
        let clock = ContinuousClock()
        let deadline = clock.now.advanced(by: .seconds(5))
        while sink.received.value.count < 2, clock.now < deadline {
            try await Task.sleep(for: .milliseconds(20))
        }
        #expect(Set(sink.received.value) == [Data("magic".utf8), Data("packet".utf8)])
        #expect(sender.directedBroadcastAddress(for: "192.168.1.20") == nil)
    }

    @Test func keychainIdentitiesPersistUntilDeleted() async throws {
        let created = try await TestIdentities.make("persisted")
        let found = try await TestIdentities.provider.identity(label: "persisted", commonName: "ignored")
        #expect(found.certificateDER == created.certificateDER)
        let key = try X509.rsaPublicKey(certificateDER: created.certificateDER)
        #expect(key.modulus.count == 256)
        await TestIdentities.remove("persisted")
        let replaced = try await TestIdentities.provider.identity(label: "persisted", commonName: "new")
        #expect(replaced.certificateDER != created.certificateDER)
        await TestIdentities.remove("persisted")
    }
}

@Suite(
    "HTTP against the Roku mock TV",
    .enabled(if: Integration.isEnabled && MockTVProcess.nodeAvailable),
    .timeLimit(.minutes(1))
)
struct URLSessionHTTPIntegrationTests {
    @Test func talksToTheMockTV() async throws {
        let mock = MockTVProcess()
        defer { mock.stop() }
        let banner = try await mock.start(
            script: "tools/mock-tvs/roku/server.mjs",
            arguments: ["--port", "0", "--ssdp-port", "off", "--quiet"],
            marker: "ECP on http://"
        )
        let address = try #require(banner.components(separatedBy: "ECP on ").last)
        let base = try #require(URL(string: address.trimmingCharacters(in: .whitespaces)))
        let client = URLSessionHTTPClient()

        let info = try await client.send(HTTPRequest(url: base.appending(path: "query/device-info")))
        #expect(info.status == 200)
        #expect(String(bytes: info.body, encoding: .utf8)?.contains("<device-info>") == true)
        #expect(info.headers["content-type"]?.contains("xml") == true)

        let press = try await client.send(HTTPRequest(method: .post, url: base.appending(path: "keypress/Home")))
        #expect(press.status == 200)

        let deviceInfo = base.appending(path: "query/device-info")
        await #expect(throws: TransportError.responseTooLarge) {
            _ = try await client.send(HTTPRequest(url: deviceInfo, maximumResponseBytes: 16))
        }

        let slow = try #require(URL(string: "__mock/set?latencyMs=1500", relativeTo: base))
        _ = try await client.send(HTTPRequest(method: .post, url: slow))
        let activeApp = base.appending(path: "query/active-app")
        await #expect(throws: TransportError.timedOut) {
            _ = try await client.send(HTTPRequest(url: activeApp, timeout: .milliseconds(300)))
        }

        mock.stop()
        await #expect(throws: TransportError.connectionRefused) {
            _ = try await client.send(HTTPRequest(url: deviceInfo))
        }
    }
}
#endif
