import Foundation

/// How an open WebSocket checks that the TV is still there.
///
/// - `pingInterval`: send a ping this often (nil: never). Some TVs never answer client pings
///   (Samsung), so pings stay off unless a protocol asks for them (LG: every 10 s).
/// - `silenceTimeout`: fail the connection with `TransportError.timedOut` when nothing at all
///   (message, ping or pong) arrived for this long (nil: never). Pongs to our pings count, so pings
///   plus a timeout find a dead TV that answers pings; a timeout alone suits TVs that ping us.
///   `WebSocketRequest.idleTimeout` sets it per connection. Time this app spent not running (busy
///   or suspended) does not count against the TV (see `KeepAliveMonitor`).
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
///
/// Time this process spent not running does not count against the peer. A check that comes more
/// than a tick late waits one more tick before it judges silence, so that callbacks queued meanwhile
/// (a message, a pong) run first. A ping that went out late gets as long to be answered as one sent
/// on schedule.
struct KeepAliveMonitor: Sendable {
    enum Action: Equatable, Sendable {
        case wait
        case ping
        case timeOut
    }

    let keepAlive: WebSocketKeepAlive
    private(set) var lastActivity: ContinuousClock.Instant
    private(set) var nextPing: ContinuousClock.Instant?
    /// When the first ping since the last activity went out; nil while no ping waits for an answer.
    private(set) var firstUnansweredPing: ContinuousClock.Instant?
    private var lastCheck: ContinuousClock.Instant

    init(keepAlive: WebSocketKeepAlive, now: ContinuousClock.Instant) {
        self.keepAlive = keepAlive
        lastActivity = now
        lastCheck = now
        nextPing = keepAlive.activePingInterval.map { now.advanced(by: $0) }
    }

    /// Something (a message, a ping or a pong) arrived from the peer.
    mutating func noteActivity(at now: ContinuousClock.Instant) {
        lastActivity = max(lastActivity, now)
        if let sent = firstUnansweredPing, sent <= now {
            firstUnansweredPing = nil
        }
    }

    /// What to do at `now`; the keep-alive loop asks about every `tickInterval`. A ping that comes
    /// due is scheduled again one interval later.
    mutating func action(at now: ContinuousClock.Instant) -> Action {
        let late = keepAlive.tickInterval.map { lastCheck.duration(to: now) > $0 * 2 } ?? false
        lastCheck = max(lastCheck, now)
        let pingDue = nextPing.map { now >= $0 } ?? false
        if !late, let timeout = keepAlive.activeSilenceTimeout, silence(at: now, pingDue: pingDue) >= timeout {
            return .timeOut
        }
        guard pingDue, let interval = keepAlive.activePingInterval else {
            return .wait
        }
        nextPing = now.advanced(by: interval)
        if firstUnansweredPing == nil {
            firstUnansweredPing = now
        }
        return .ping
    }

    /// The silence held against the peer at `now`. With pings it starts no earlier than one interval
    /// before the first unanswered ping went out (or before now, when a ping is due and none is out):
    /// a peer can answer only once it is asked.
    private func silence(at now: ContinuousClock.Instant, pingDue: Bool) -> Duration {
        guard let interval = keepAlive.activePingInterval else {
            return lastActivity.duration(to: now)
        }
        var start = lastActivity
        if let sent = firstUnansweredPing {
            start = max(start, sent - interval)
        } else if pingDue {
            start = max(start, now - interval)
        }
        return start.duration(to: now)
    }
}
