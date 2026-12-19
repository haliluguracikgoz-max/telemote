import Foundation

#if canImport(Network)
import Network
#endif

/// The platform's connection checker: `NWConnection` on Apple platforms, none elsewhere.
func platformConnectionChecker() -> any ConnectionChecking {
    #if canImport(Network)
    return NetworkConnectionChecker()
    #else
    return UnavailableConnectionChecker()
    #endif
}

#if canImport(Network)
/// Connection checks through `NWConnection`, which says why a connection does not get out: without
/// local network access it waits, and its path names `.localNetworkDenied` as the reason (Apple's
/// TN3179, "Understanding local network privacy").
struct NetworkConnectionChecker: ConnectionChecking {
    func check(host: String, port: UInt16, timeout: Duration) async -> ConnectionCheckResult {
        guard let port = NWEndpoint.Port(rawValue: port) else { return .unknown }
        let attempt = ConnectionAttempt(host: host, port: port)
        defer { attempt.cancel() }
        let result = await withDeadline(timeout) {
            await attempt.firstResult()
        }
        if let result = result.flatMap({ $0 }) {
            return result
        }
        // Nothing came in time: the path tells whether the connection got out.
        if attempt.isDenied {
            return .blocked
        }
        return attempt.path?.status == .satisfied ? .silent : .unknown
    }

    /// What `state` settles at once; nil while the connection may still get an answer or turn out
    /// blocked. `isDenied`: its path names the missing local network access.
    static func result(of state: NWConnection.State, isDenied: Bool) -> ConnectionCheckResult? {
        switch state {
        case .ready:
            return .answered
        case .waiting(let error) where isAnswer(error), .failed(let error) where isAnswer(error):
            return .answered
        default:
            return isDenied ? .blocked : nil
        }
    }

    static func isDenied(_ path: NWPath?) -> Bool {
        path?.unsatisfiedReason == .localNetworkDenied
    }

    /// The host itself sends a refusal or a reset.
    private static func isAnswer(_ error: NWError) -> Bool {
        guard case .posix(let code) = error else { return false }
        return code == .ECONNREFUSED || code == .ECONNRESET
    }
}

/// One connection, and the first thing its states and paths settle.
private final class ConnectionAttempt: @unchecked Sendable {
    // Safety: NWConnection is thread-safe, and so are the stream and its continuation.
    private let connection: NWConnection
    private let results: AsyncStream<ConnectionCheckResult>
    private let input: AsyncStream<ConnectionCheckResult>.Continuation

    init(host: String, port: NWEndpoint.Port) {
        connection = NWConnection(host: NWEndpoint.Host(host), port: port, using: .tcp)
        let (stream, continuation) = AsyncStream.makeStream(
            of: ConnectionCheckResult.self,
            bufferingPolicy: .bufferingOldest(1)
        )
        results = stream
        input = continuation
    }

    /// The connection's way out, as far as it is known now.
    var path: NWPath? {
        connection.currentPath
    }

    var isDenied: Bool {
        NetworkConnectionChecker.isDenied(path)
    }

    /// Starts the connection and returns its first result; nil when the calling task is cancelled.
    func firstResult() async -> ConnectionCheckResult? {
        guard !Task.isCancelled else { return nil }
        connection.stateUpdateHandler = { [weak self] state in
            guard let self else { return }
            if let result = NetworkConnectionChecker.result(of: state, isDenied: self.isDenied) {
                self.input.yield(result)
            }
        }
        connection.pathUpdateHandler = { [weak self] path in
            if NetworkConnectionChecker.isDenied(path) {
                self?.input.yield(.blocked)
            }
        }
        connection.start(queue: DispatchQueue(label: "app.telemote.discovery.check"))
        for await result in results {
            return result
        }
        return nil
    }

    func cancel() {
        connection.cancel()
    }
}
#endif
