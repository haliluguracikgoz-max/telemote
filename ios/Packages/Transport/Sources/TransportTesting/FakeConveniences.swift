import Foundation
import Synchronization
import Transport

// Shorter ways to set up the fakes for common cases.

extension FakeWebSocketConnector {
    /// Hands out `connection` for every request.
    public convenience init(connection: any WebSocketConnection) {
        self.init { _ in connection }
    }

    /// Hands out `connections` in order, one per request; later requests fail with
    /// `TransportError.connectionRefused`.
    public convenience init(connections: [any WebSocketConnection]) {
        let queue = HandOutQueue(connections)
        self.init { _ in try queue.next() }
    }

    /// Fails every request with `error`.
    public convenience init(failingWith error: any Error) {
        self.init { _ in throw error }
    }
}

extension FakeStreamConnector {
    /// Hands out `connection` for every request.
    public convenience init(connection: any StreamConnection) {
        self.init { _ in connection }
    }

    /// Hands out `connections` in order, one per request; later requests fail with
    /// `TransportError.connectionRefused`.
    public convenience init(connections: [any StreamConnection]) {
        let queue = HandOutQueue(connections)
        self.init { _ in try queue.next() }
    }

    /// Fails every request with `error`.
    public convenience init(failingWith error: any Error) {
        self.init { _ in throw error }
    }
}

/// One answer of `FakeHTTPClient(routes:)`: a method and a path.
public struct HTTPRoute: Sendable {
    public var method: HTTPRequest.Method
    /// The percent-encoded path, such as `/query/device-info` or `/keypress/Lit_%20`, or `*` for
    /// every path. The query is not compared.
    public var path: String
    public var respond: @Sendable (HTTPRequest) async throws -> HTTPResponse

    public init(
        _ method: HTTPRequest.Method,
        _ path: String,
        respond: @escaping @Sendable (HTTPRequest) async throws -> HTTPResponse
    ) {
        self.method = method
        self.path = path
        self.respond = respond
    }

    /// A fixed answer.
    public init(
        _ method: HTTPRequest.Method,
        _ path: String,
        status: Int = 200,
        headers: [String: String] = [:],
        body: Data = Data()
    ) {
        let response = HTTPResponse(status: status, headers: headers, body: body)
        self.init(method, path) { _ in response }
    }

    /// A fixed UTF-8 text answer.
    public init(
        _ method: HTTPRequest.Method,
        _ path: String,
        status: Int = 200,
        headers: [String: String] = [:],
        text: String
    ) {
        self.init(method, path, status: status, headers: headers, body: Data(text.utf8))
    }

    public func matches(_ request: HTTPRequest) -> Bool {
        request.method == method && (path == "*" || request.url.path(percentEncoded: true) == path)
    }
}

extension FakeHTTPClient {
    /// Answers with the first route that matches the request, or 404 with an empty body.
    public convenience init(routes: [HTTPRoute]) {
        self.init { request in
            guard let route = routes.first(where: { $0.matches(request) }) else {
                return HTTPResponse(status: 404)
            }
            return try await route.respond(request)
        }
    }
}

/// Hands out values in order, one per call, then fails with `TransportError.connectionRefused`.
final class HandOutQueue<Value: Sendable>: Sendable {
    private let remaining: Mutex<[Value]>

    init(_ values: [Value]) {
        remaining = Mutex(values)
    }

    func next() throws -> Value {
        let value: Value? = remaining.withLock { values in
            values.isEmpty ? nil : values.removeFirst()
        }
        guard let value else { throw TransportError.connectionRefused }
        return value
    }
}
