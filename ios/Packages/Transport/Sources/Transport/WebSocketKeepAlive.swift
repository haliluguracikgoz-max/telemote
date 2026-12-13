import Foundation

/// How an open WebSocket checks that the TV is still there.
///
/// - `pingInterval`: send a ping this often (nil: never). Some TVs never answer client pings
///   (Samsung), so pings stay off unless a protocol asks for them (LG: every 10 s).
/// - `silenceTimeout`: fail the connection with `TransportError.timedOut` when nothing at all
///   (message, ping or pong) arrived for this long (nil: never). Pongs to our pings count, so pings
///   plus a timeout find a dead TV that answers pings; a timeout alone suits TVs that ping us.
///   `WebSocketRequest.idleTimeout` sets it per connection.
///
/// Without either check a dead peer still shows up through TCP keep-alive (after about 25 s) or a
/// failed send. Pings from the TV are always answered.
public struct WebSocketKeepAlive: Hashable, Sendable {
    public var pingInterval: Duration?
    public var silenceTimeout: Duration?

    public init(pingInterval: Duration? = nil, silenceTimeout: Duration? = nil) {
        self.pingInterval = pingInterval
        self.silenceTimeout = silenceTimeout
    }

    /// No pings and no silence watchdog.
    public static let none = WebSocketKeepAlive()

    /// Whether either check is on. Zero or negative durations count as off.
    public var isEnabled: Bool {
        activePingInterval != nil || activeSilenceTimeout != nil
    }

    var activePingInterval: Duration? {
        pingInterval.flatMap { $0 > .zero ? $0 : nil }
    }

    var activeSilenceTimeout: Duration? {
        silenceTimeout.flatMap { $0 > .zero ? $0 : nil }
    }

    /// How often the keep-alive loop wakes up: often enough to ping on time and to notice silence
    /// within a quarter of the timeout, at most ten times a second. Nil when both checks are off.
    var tickInterval: Duration? {
        let candidates = [activePingInterval, activeSilenceTimeout.map { $0 / 4 }].compactMap { $0 }
        guard let shortest = candidates.min() else { return nil }
        return max(shortest, .milliseconds(100))
    }
}

/// The keep-alive decisions for one connection: a pure state machine over clock instants.
struct KeepAliveMonitor: Sendable {
    enum Action: Equatable, Sendable {
        case wait
        case ping
        case timeOut
    }

    let keepAlive: WebSocketKeepAlive
    private(set) var lastActivity: ContinuousClock.Instant
    private(set) var nextPing: ContinuousClock.Instant?

    init(keepAlive: WebSocketKeepAlive, now: ContinuousClock.Instant) {
        self.keepAlive = keepAlive
        lastActivity = now
        nextPing = keepAlive.activePingInterval.map { now.advanced(by: $0) }
    }

    /// Something (a message, a ping or a pong) arrived from the peer.
    mutating func noteActivity(at now: ContinuousClock.Instant) {
        lastActivity = max(lastActivity, now)
    }

    /// What to do at `now`. A ping that comes due is scheduled again one interval later.
    mutating func action(at now: ContinuousClock.Instant) -> Action {
        if let timeout = keepAlive.activeSilenceTimeout, lastActivity.duration(to: now) >= timeout {
            return .timeOut
        }
        guard let interval = keepAlive.activePingInterval, let due = nextPing, now >= due else {
            return .wait
        }
        nextPing = now.advanced(by: interval)
        return .ping
    }
}
