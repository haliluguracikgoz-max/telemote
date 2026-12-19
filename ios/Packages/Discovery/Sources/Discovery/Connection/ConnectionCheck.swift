import Foundation

/// What one TCP connection to a host on the local network showed.
public enum ConnectionCheckResult: Hashable, Sendable {
    /// iOS did not let the connection out: it keeps the app from the local network.
    case blocked
    /// iOS let the connection out, and the host accepted or refused it.
    case answered
    /// iOS let the connection out, and the host did not answer in time: it may not exist.
    case silent
    /// Nothing: the connection had no network, or the platform does not tell.
    case unknown
}

/// Tries single TCP connections to see whether iOS lets them out to the local network. The Apple
/// implementation uses `NWConnection`; tests use fakes.
public protocol ConnectionChecking: Sendable {
    /// Connects to TCP `port` of `host` and closes the connection again. Takes `timeout` at most,
    /// and returns promptly when the calling task is cancelled.
    func check(host: String, port: UInt16, timeout: Duration) async -> ConnectionCheckResult
}

/// For platforms that do not tell why a connection does not get out (Linux).
struct UnavailableConnectionChecker: ConnectionChecking {
    func check(host: String, port: UInt16, timeout: Duration) async -> ConnectionCheckResult {
        .unknown
    }
}
