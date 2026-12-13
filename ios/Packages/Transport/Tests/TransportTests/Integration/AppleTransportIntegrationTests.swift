#if canImport(Network) && os(macOS)
import Foundation
import Network
import RemoteCore
import Security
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
        // The silence timeout stays well above the delays a busy CI runner adds to pongs, and the
        // quiet time exceeds it: only pongs can keep the connection open.
        let keepAlive = WebSocketKeepAlive(pingInterval: .milliseconds(250), silenceTimeout: .seconds(2))
        let connection = try await open(server, options: .init(keepAlive: keepAlive))
        let watcher = MessageWatcher(connection)
        try await Task.sleep(for: .seconds(3))
        do {
            try await connection.send(.text("still here"))
        } catch {
            let ending = await watcher.ended(within: .seconds(1)) ?? "had not ended a second later"
            Issue.record(
                "the send failed with \(error); the connection \(ending); the server saw \(server.events.value)"
            )
            return
        }
        if let ending = watcher.ending.value {
            Issue.record("the quiet connection \(ending); the server saw \(server.events.value)")
            return
        }
        await connection.close()
    }

    @Test func trustsOnFirstUseAndPins() async throws {
        let identity = try await TestIdentities.make("wss-server")
        let server = try EchoServer(.init(kind: .webSocket, identity: identity.secIdentity))
        try await server.start()
        defer { server.stop() }

        let first = try await server.reportingEvents {
            try await open(server, scheme: "wss", trust: .trustOnFirstUse(pinnedSHA256: nil))
        }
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
        let connection = try await NWStreamConnector().connect(StreamRequest(host: "127.0.0.1", port: server.port))
        let payload = Data((0..<200_000).map { UInt8(truncatingIfNeeded: $0) })
        try await connection.send(payload)
        #expect(try await readAll(payload.count, from: connection) == payload)
        await connection.close()
        server.stop()
        // Not the port the server freed: its listener closes asynchronously, and a parallel test's
        // listener can take that port at once. Nothing listens on port 1 (tcpmux), and a listener
        // that asks for any port gets one from the ephemeral range.
        await #expect(throws: TransportError.connectionRefused) {
            _ = try await NWStreamConnector().connect(StreamRequest(host: "127.0.0.1", port: 1))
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
        let connection = try await server.reportingEvents { try await NWStreamConnector().connect(request) }
        try await connection.send(Data("pairing".utf8))
        #expect(try await readAll(7, from: connection) == Data("pairing".utf8))
        #expect(server.clientCertificates.value == [clientIdentity.certificateDER])
        #expect(connection.peerCertificate?.der == serverIdentity.certificateDER)
        await connection.close()
        await TestIdentities.remove("tls-server", "tls-client")
    }

    /// The test server itself, with a bare NWConnection whose verify block evaluates nothing: the
    /// handshake completes, and the verify block's metadata carries the server certificate.
    @Test func echoServerCompletesTLSHandshakes() async throws {
        let identity = try await TestIdentities.make("tls-probe")
        let server = try EchoServer(.init(kind: .stream, identity: identity.secIdentity))
        try await server.start()
        defer { server.stop() }
        let seen = Locked<Data?>(nil)
        let options = NWProtocolTLS.Options()
        sec_protocol_options_set_verify_block(
            options.securityProtocolOptions,
            { metadata, _, complete in
                seen.set(PeerCertificates.leafDER(in: metadata))
                complete(true)
            },
            .global()
        )
        let port = try #require(NWEndpoint.Port(rawValue: server.port))
        let connection = NWConnection(host: "127.0.0.1", port: port, using: NWParameters(tls: options))
        defer { connection.cancel() }
        let ready = OneShot<Void>()
        connection.stateUpdateHandler = { state in
            switch state {
            case .ready:
                ready.resolve(.success(()))
            case .waiting(let error), .failed(let error):
                ready.resolve(.failure(error))
            default:
                break
            }
        }
        connection.start(queue: .global())
        let timer = Task {
            try? await Task.sleep(for: .seconds(5))
            ready.resolve(.failure(TransportError.timedOut))
        }
        defer { timer.cancel() }
        try await server.reportingEvents { try await ready.value() }
        #expect(seen.value == identity.certificateDER)
        await TestIdentities.remove("tls-probe")
    }

    /// TLS 1.3 peers sign the handshake with RSA-PSS: the private keys of Keychain identities must.
    @Test func identityKeysSignLikeTLS13() async throws {
        let identity = try await TestIdentities.make("pss")
        let outcome = await blockingCall(within: .seconds(10)) { Self.signsLikeTLS13(identity) }
        #expect(outcome == "ok")
        await TestIdentities.remove("pss")
    }

    /// "ok", or what failed: signing with the identity's private key (RSA-PSS, SHA-256), then checking
    /// the signature with the certificate's public key, as the TLS peer does.
    static func signsLikeTLS13(_ identity: KeychainClientIdentity) -> String {
        var privateKey: SecKey?
        let status = SecIdentityCopyPrivateKey(identity.secIdentity, &privateKey)
        guard status == errSecSuccess, let privateKey else { return "no private key: \(status)" }
        guard let certificate = SecCertificateCreateWithData(nil, identity.certificateDER as CFData),
            let publicKey = SecCertificateCopyKey(certificate)
        else { return "no public key" }
        let message = Data("TLS 1.3 CertificateVerify".utf8) as CFData
        let algorithm = SecKeyAlgorithm.rsaSignatureMessagePSSSHA256
        var error: Unmanaged<CFError>?
        guard let signature = SecKeyCreateSignature(privateKey, algorithm, message, &error) else {
            return "signing failed: \(String(describing: error?.takeRetainedValue()))"
        }
        guard SecKeyVerifySignature(publicKey, algorithm, message, signature, &error) else {
            return "verification failed: \(String(describing: error?.takeRetainedValue()))"
        }
        return "ok"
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

    /// Wake-on-LAN on `NWDatagramSender`: every round's magic packet arrives by unicast, byte for
    /// byte. The sink stands in for the TV's ports 9 and 7.
    @Test func wakeOnLANSendsTheMagicPacketByUnicast() async throws {
        let sink = try DatagramSink()
        try await sink.start()
        defer { sink.stop() }
        let mac = try #require(MACAddress("AA:BB:CC:DD:EE:FF"))
        let waker = WakeOnLANSender(datagrams: OnePortDatagrams(port: sink.port), interval: .zero)
        let sent = try await waker.wake(mac, lastKnownIP: "127.0.0.1")
        let clock = ContinuousClock()
        let deadline = clock.now.advanced(by: .seconds(5))
        while sink.received.value.count < sent, clock.now < deadline {
            try await Task.sleep(for: .milliseconds(20))
        }
        let packet = WakeOnLAN.magicPacket(for: mac)
        #expect(sent == 6 && packet.count == 102)
        #expect(sink.received.value == Array(repeating: packet, count: sent))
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

    /// Each label has its own identity, and deleting one leaves the others alone (other tests run
    /// TLS servers on theirs meanwhile).
    @Test func identitiesUnderDifferentLabelsStayApart() async throws {
        let first = try await TestIdentities.make("apart-a")
        let second = try await TestIdentities.make("apart-b")
        #expect(first.certificateDER != second.certificateDER)
        await TestIdentities.remove("apart-a")
        let kept = try await TestIdentities.provider.identity(label: "apart-b", commonName: "ignored")
        #expect(kept.certificateDER == second.certificateDER)
        let recreated = try await TestIdentities.provider.identity(label: "apart-a", commonName: "again")
        #expect(recreated.certificateDER != first.certificateDER)
        #expect(recreated.certificateDER != second.certificateDER)
        await TestIdentities.remove("apart-a", "apart-b")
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
        #expect((200..<300).contains(press.status))  // Roku answers 202 or 200 (docs/protocols/roku.md)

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

/// Samsung TVs ping the client and never answer client pings (docs/protocols/samsung.md §4.3), so
/// the adapter relies on `WebSocketRequest.idleTimeout`: the TV's pings must keep a quiet channel
/// open, our pongs must reach the TV, and a channel without pings must time out.
@Suite(
    "WebSocket against the Samsung mock TV",
    .enabled(if: Integration.isEnabled && MockTVProcess.nodeAvailable),
    .timeLimit(.minutes(1))
)
struct SamsungMockWebSocketTests {
    @Test func tvPingsKeepTheChannelOpenUntilTheyStop() async throws {
        let mock = MockTVProcess()
        defer { mock.stop() }
        let banner = try await mock.start(
            script: "tools/mock-tvs/samsung/server.mjs",
            arguments: [
                "--http-port", "0", "--https-port", "0", "--no-wol",
                "--prompt-delay", "0", "--ping-interval", "200", "--quiet",
            ],
            marker: "info + REST + ws://"
        )
        let address = try #require(banner.components(separatedBy: "ws://").last)
        let port = try #require(URL(string: address.trimmingCharacters(in: .whitespaces))?.port)
        let name = Data("Telemote".utf8).base64EncodedString()
        let path = "/api/v2/channels/samsung.remote.control?name=\(name)"
        let channelURL = try #require(URL(string: "ws://127.0.0.1:\(port)\(path)"))
        let configURL = try #require(URL(string: "http://127.0.0.1:\(port)/__mock/config"))
        let stateURL = try #require(URL(string: "http://127.0.0.1:\(port)/__mock/state"))
        let http = URLSessionHTTPClient()

        let channel = try await NWWebSocketConnector().connect(
            WebSocketRequest(url: channelURL, idleTimeout: .seconds(2))
        )
        let watcher = MessageWatcher(channel)
        let hello = try await watcher.text()
        #expect(hello.contains("ms.channel.connect"))
        try await Task.sleep(for: .seconds(3))  // 1.5 idle timeouts, about 15 TV pings
        do {
            try await channel.send(.text(#"{"method":"ms.channel.emit","params":{"event":"telemote.test"}}"#))
        } catch {
            let ending = await watcher.ended(within: .seconds(1)) ?? "had not ended a second later"
            let reply = try? await http.send(HTTPRequest(url: stateURL))
            let tvState = reply.flatMap { String(bytes: $0.body, encoding: .utf8) } ?? "unavailable"
            Issue.record("the send failed with \(error); the channel \(ending); the TV's state: \(tvState)")
            return
        }
        let snapshot = try await http.send(HTTPRequest(url: stateURL))
        let state = try #require(FixtureJSON(parsing: snapshot.body))
        let pongs = state["pongs"]?.arrayValue?.count ?? 0
        #expect(pongs >= 5, "pongs the TV received: \(pongs)")
        #expect(state["clientPings"]?.intValue == 0)

        let noPings = Data(#"{"pingIntervalMs":0}"#.utf8)
        let headers = ["Content-Type": "application/json"]
        _ = try await http.send(HTTPRequest(method: .post, url: configURL, headers: headers, body: noPings))
        let quiet = try await NWWebSocketConnector().connect(
            WebSocketRequest(url: channelURL, idleTimeout: .milliseconds(600))
        )
        let clock = ContinuousClock()
        let start = clock.now
        await #expect(throws: TransportError.timedOut) {
            for try await _ in quiet.messages {}
        }
        #expect(start.duration(to: clock.now) < .seconds(3))
        await channel.close()
    }
}

/// `NWDatagramSender` aimed at one port, whatever port the caller names: Wake-on-LAN's ports 9 and 7
/// are not a test's to bind.
private struct OnePortDatagrams: DatagramSending {
    let sender = NWDatagramSender()
    let port: UInt16

    func send(_ payload: Data, to host: String, port _: UInt16) async throws {
        try await sender.send(payload, to: host, port: self.port)
    }
}
#endif
