#if canImport(Network) && os(macOS)
import Foundation
import Testing

@testable import Transport

// Whatever answers on a TV's address can send anything. Garbage instead of a WebSocket upgrade or
// an HTTP response, and garbage frames after an upgrade, must end within the request's own limits
// in a `TransportError` (or, where the platform accepts the bytes, a bounded result): no crash, no
// hang, and no message or body past its size limit. Network.framework parses the upgrade answer and
// the frames, and URLSession parses HTTP; these tests pin what the transports make of their verdicts.

@Suite("Hostile servers on Network.framework", .enabled(if: Integration.isEnabled), .timeLimit(.minutes(1)))
struct HostileServerTests {
    /// Bytes in answer to the request head, and what the client must make of them.
    struct Answer: Sendable, CustomTestStringConvertible {
        var name: String
        var bytes: Data
        /// Close (FIN) after the bytes; otherwise the server stays silent with the connection open.
        var thenClose = false
        /// The client must fail. When false it may also succeed (the platform's choice), but still
        /// within its limits.
        var mustFail = true
        /// The one error the client must fail with, when there is one.
        var expected: TransportError?

        var testDescription: String { name }
    }

    /// Bytes after a good upgrade.
    struct Frames: Sendable, CustomTestStringConvertible {
        var name: String
        var bytes: Data
        /// Whether the client may deliver messages from them (each within the size limit).
        var mayDeliver = true

        var testDescription: String { name }
    }

    static let connectTimeout = Duration.seconds(2)
    static let idleTimeout = Duration.seconds(2)
    static let httpTimeout = Duration.seconds(2)
    /// Room on top of a limit for a busy runner.
    static let slack = Duration.seconds(3)
    static let maximumMessageSize = 1_024
    static let maximumResponseBytes = 65_536

    @Test(arguments: upgradeAnswers)
    func garbageInsteadOfAnUpgrade(_ answer: Answer) async throws {
        let server = try await HandshakeBreaker.started(.answer(answer.bytes, thenClose: answer.thenClose))
        defer { server.stop() }
        let url = try #require(URL(string: "ws://127.0.0.1:\(server.port)/api/v2"))
        let request = WebSocketRequest(url: url, connectTimeout: Self.connectTimeout)
        let outcome = await Integration.outcome(within: Self.connectTimeout + Self.slack) {
            let connection = try await NWWebSocketConnector().connect(request)
            await connection.close()
        }
        Self.check(outcome, mustFail: answer.mustFail, expected: answer.expected, server: server)
    }

    @Test(arguments: frames)
    func garbageFramesAfterAnUpgrade(_ garbage: Frames) async throws {
        let server = try await HandshakeBreaker.started(.upgradeThenSend(garbage.bytes))
        defer { server.stop() }
        let url = try #require(URL(string: "ws://127.0.0.1:\(server.port)/api/v2"))
        let request = WebSocketRequest(url: url, connectTimeout: Self.connectTimeout, idleTimeout: Self.idleTimeout)
        let connector = NWWebSocketConnector(options: .init(maximumMessageSize: Self.maximumMessageSize))
        let connected = Locked(false)
        let delivered = Locked<[Int]>([])
        let outcome = await Integration.outcome(within: Self.connectTimeout + Self.idleTimeout + Self.slack) {
            let connection = try await connector.connect(request)
            connected.set(true)
            do {
                for try await message in connection.messages {
                    delivered.withLock { $0.append(message.size) }
                }
            } catch {
                await connection.close()
                throw error
            }
            await connection.close()
        }
        let sizes = delivered.value
        #expect(connected.value, "the upgrade failed: \(String(describing: outcome))")
        Self.check(outcome, mustFail: false, server: server)
        #expect(garbage.mayDeliver || sizes.isEmpty, "delivered messages of \(sizes) bytes")
        #expect(sizes.allSatisfy { $0 <= Self.maximumMessageSize }, "delivered messages of \(sizes) bytes")
    }

    @Test(arguments: httpAnswers)
    func garbageInsteadOfAnHTTPResponse(_ answer: Answer) async throws {
        let server = try await HandshakeBreaker.started(.answer(answer.bytes, thenClose: answer.thenClose))
        defer { server.stop() }
        let url = try #require(URL(string: "http://127.0.0.1:\(server.port)/query/device-info"))
        let request = HTTPRequest(url: url, timeout: Self.httpTimeout, maximumResponseBytes: Self.maximumResponseBytes)
        let outcome = await Integration.outcome(within: Self.httpTimeout + Self.slack) {
            try await URLSessionHTTPClient().send(request)
        }
        Self.check(outcome, mustFail: answer.mustFail, expected: answer.expected, server: server)
        if case .success(let response) = outcome {
            #expect(response.body.count <= Self.maximumResponseBytes)
        }
    }

    /// The client finished within its limits after the server answered: with a `TransportError`
    /// (the expected one, when there is one), or with a result when it need not fail.
    static func check<T>(
        _ outcome: Result<T, any Error>?,
        mustFail: Bool,
        expected: TransportError? = nil,
        server: HandshakeBreaker,
        sourceLocation: SourceLocation = #_sourceLocation
    ) {
        let seen = server.events.value
        #expect(server.reacted.value, "the server saw \(seen)", sourceLocation: sourceLocation)
        guard let outcome else {
            Issue.record("still running past its limits; the server saw \(seen)", sourceLocation: sourceLocation)
            return
        }
        switch outcome {
        case .success:
            #expect(!mustFail, "succeeded; the server saw \(seen)", sourceLocation: sourceLocation)
        case .failure(let error):
            let failure = error as? TransportError
            #expect(failure != nil, "\(error); the server saw \(seen)", sourceLocation: sourceLocation)
            if let expected {
                #expect(failure == expected, "\(error); the server saw \(seen)", sourceLocation: sourceLocation)
            }
        }
    }
}

extension HostileServerTests {
    static let upgradeHead = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
    /// A 512 KiB header value.
    static let longValue = pad(524_288)
    /// A head declaring a body far past the limit. URLSession holds back a response without a
    /// Content-Type until 512 body bytes have come (content sniffing), so it names its type.
    static let hugeDeclaredLength =
        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n"
        + "Content-Length: 999999999\r\n\r\n"

    /// Answers to a WebSocket upgrade request. Network.framework checks the accept key and header
    /// sizes as it sees fit; those cases need only end on time.
    static let upgradeAnswers: [Answer] = [
        Answer(name: "random bytes", bytes: random(64, seed: 1)),
        Answer(name: "random bytes, then close", bytes: random(4_096, seed: 2), thenClose: true),
        Answer(name: "a cut-off upgrade answer", bytes: text("HTTP/1.1 101 Switching Protocols\r\nUpgr")),
        Answer(name: "a cut-off upgrade answer, then close", bytes: text("HTTP/1.1 101 Swi"), thenClose: true),
        Answer(name: "200 instead of 101", bytes: text("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")),
        Answer(name: "NUL bytes in the status line", bytes: text("HTTP/1.1 1\u{0}\u{0}1 Switching\u{0}\r\n\r\n")),
        Answer(name: "a header line that never ends", bytes: text(upgradeHead + "X-Pad: " + longValue)),
        Answer(name: "101 without an accept key", bytes: text(upgradeHead + "\r\n"), mustFail: false),
        Answer(
            name: "101 with a wrong accept key",
            bytes: text(upgradeHead + "Sec-WebSocket-Accept: AAAAAAAAAAAAAAAAAAAAAAAAAAA=\r\n\r\n"),
            mustFail: false
        ),
        Answer(
            name: "a 512 KiB header",
            bytes: text(upgradeHead + "X-Pad: " + longValue + "\r\n\r\n"),
            mustFail: false
        ),
    ]

    /// Frames after the upgrade. Each case is followed by silence, so a connection that survives it
    /// ends at the idle timeout.
    static let frames: [Frames] = [
        Frames(name: "invalid UTF-8 in a text frame", bytes: frame(0x81, Data([0xC3, 0x28])), mayDeliver: false),
        Frames(name: "a text frame over the size limit", bytes: frame(0x81, text(pad(2_048))), mayDeliver: false),
        Frames(name: "fragments over the size limit", bytes: fragments(count: 5, size: 512), mayDeliver: false),
        Frames(
            name: "a length of 2^63 - 1",
            bytes: Data([0x82, 127, 0x7F, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 1, 2, 3]),
            mayDeliver: false
        ),
        Frames(
            name: "a length with the top bit set",
            bytes: Data([0x82, 127, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF]),
            mayDeliver: false
        ),
        Frames(name: "a reserved opcode", bytes: frame(0x83, Data()), mayDeliver: false),
        Frames(name: "a fragmented ping", bytes: frame(0x09, Data()), mayDeliver: false),
        Frames(name: "a ping over 125 bytes", bytes: frame(0x89, Data(count: 200)), mayDeliver: false),
        Frames(name: "a close with a 1-byte payload", bytes: frame(0x88, Data([0x03])), mayDeliver: false),
        Frames(
            name: "a close with an invalid reason",
            bytes: frame(0x88, Data([0x03, 0xE8, 0xC3, 0x28])),
            mayDeliver: false
        ),
        Frames(name: "reserved bits", bytes: frame(0xF1, text("hi"))),
        Frames(
            name: "a masked frame (RFC 6455 section 5.7)",
            bytes: Data([0x81, 0x85, 0x37, 0xFA, 0x21, 0x3D, 0x7F, 0x9F, 0x4D, 0x51, 0x58])
        ),
        Frames(name: "a continuation with nothing to continue", bytes: frame(0x80, text("hi"))),
        Frames(name: "a message, then a reserved opcode", bytes: frame(0x81, text("hi")) + frame(0x8B, Data())),
        Frames(name: "random bytes", bytes: random(4_096, seed: 3)),
    ]

    /// Answers to an HTTP request. Bodies past the limit must fail as too large whether their size is
    /// declared, chunked or unknown; URLSession judges header sizes and NUL bytes itself.
    static let httpAnswers: [Answer] = [
        Answer(name: "random bytes", bytes: random(64, seed: 4)),
        Answer(name: "random bytes, then close", bytes: random(4_096, seed: 5), thenClose: true, mustFail: false),
        Answer(name: "a cut-off head", bytes: text("HTTP/1.1 200 OK\r\nContent-Le")),
        Answer(name: "a cut-off head, then close", bytes: text("HTTP/1.1 200 OK\r\nContent-Le"), thenClose: true),
        Answer(name: "a short body", bytes: text("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nshort")),
        Answer(
            name: "a short body, then close",
            bytes: text("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nshort"),
            thenClose: true
        ),
        Answer(
            name: "a declared length past the limit",
            bytes: text(hugeDeclaredLength + pad(600)),
            expected: .responseTooLarge
        ),
        Answer(
            name: "a body past the limit without a length",
            bytes: text("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n" + pad(102_400)),
            thenClose: true,
            expected: .responseTooLarge
        ),
        Answer(
            name: "chunks past the limit",
            bytes: text("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n" + chunks(count: 3, size: 32_768)),
            expected: .responseTooLarge
        ),
        Answer(
            name: "a chunk size that overflows",
            bytes: text("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nFFFFFFFFFFFFFFFFFFFFFFFF\r\nabc")
        ),
        Answer(name: "a header line that never ends", bytes: text("HTTP/1.1 200 OK\r\nX-Pad: " + longValue)),
        Answer(
            name: "a 512 KiB header",
            bytes: text("HTTP/1.1 200 OK\r\nX-Pad: " + longValue + "\r\nContent-Length: 0\r\n\r\n"),
            mustFail: false
        ),
        Answer(
            name: "NUL bytes in the head",
            bytes: text("HTTP/1.1 200 OK\r\nX-\u{0}: \u{0}\r\nContent-Length: 2\r\n\r\nok"),
            mustFail: false
        ),
    ]

    static func text(_ string: String) -> Data {
        Data(string.utf8)
    }

    static func pad(_ count: Int) -> String {
        String(repeating: "a", count: count)
    }

    static func random(_ count: Int, seed: UInt64) -> Data {
        var fuzzer = Fuzzer(seed: seed)
        return fuzzer.data(count: count)
    }

    /// A server frame: `first` holds FIN, the reserved bits and the opcode; no mask; the payload
    /// length in its shortest form.
    static func frame(_ first: UInt8, _ payload: Data) -> Data {
        var frame = Data([first])
        switch payload.count {
        case 0...125:
            frame.append(UInt8(payload.count))
        case 126...0xFFFF:
            frame.append(contentsOf: [126, UInt8(payload.count >> 8), UInt8(payload.count & 0xFF)])
        default:
            frame.append(127)
            for shift in stride(from: 56, through: 0, by: -8) {
                frame.append(UInt8(truncatingIfNeeded: payload.count >> shift))
            }
        }
        return frame + payload
    }

    /// One text message in `count` fragments of `size` bytes.
    static func fragments(count: Int, size: Int) -> Data {
        var data = Data()
        for index in 0..<count {
            let fin: UInt8 = index == count - 1 ? 0x80 : 0
            let opcode: UInt8 = index == 0 ? 0x01 : 0
            data.append(frame(fin | opcode, text(pad(size))))
        }
        return data
    }

    /// A chunked body of `count` chunks of `size` bytes, with its last chunk.
    static func chunks(count: Int, size: Int) -> String {
        let chunk = String(size, radix: 16) + "\r\n" + pad(size) + "\r\n"
        return String(repeating: chunk, count: count) + "0\r\n\r\n"
    }
}

private extension WebSocketMessage {
    /// The payload size in bytes.
    var size: Int {
        switch self {
        case .text(let text):
            text.utf8.count
        case .binary(let data):
            data.count
        }
    }
}
#endif
