import Foundation

/// The device's clocks at one instant.
public struct ClockReading: Hashable, Sendable {
    /// Wall-clock time. The user can change it at any moment.
    public var wallTime: Date
    /// Seconds since the device booted. It never jumps when the wall clock changes and restarts from
    /// zero at boot.
    public var uptime: TimeInterval

    public init(wallTime: Date, uptime: TimeInterval) {
        self.wallTime = wallTime
        self.uptime = uptime
    }
}

/// Estimates the server's current time from the last backend response, so that changing the device
/// clock does not extend the free window (ADR 0002 §4).
///
/// Three estimates are combined and the latest wins:
/// 1. the server time at the last sync plus the uptime elapsed since then (exact while the device
///    has not rebooted, whatever the wall clock does),
/// 2. the device wall clock plus the offset measured at the last sync (right after a reboot when the
///    clock was not changed),
/// 3. the latest server time this device has already seen or estimated, so time never runs backwards.
///
/// None of them can run ahead of the real server time unless the user moves the clock forward, which
/// only shortens the window until the next sync corrects it.
public struct ServerClock: Codable, Hashable, Sendable {
    /// Server time at the last sync.
    public private(set) var syncServerTime: Date?
    /// Device wall clock at the last sync.
    public private(set) var syncWallTime: Date?
    /// Device uptime at the last sync; nil when the sample was too old to anchor it.
    public private(set) var syncUptime: TimeInterval?
    /// The latest server time this device has seen or estimated.
    public private(set) var latestServerTime: Date?

    /// A sample older than this when it is recorded only updates the offset, not the uptime anchor.
    static let maximumSampleAge: TimeInterval = 300

    public init() {}

    /// True once a backend response has been recorded.
    public var hasSynced: Bool { syncServerTime != nil }

    /// Records a backend response. `reading` is the device clock now; `sample.receivedAt` is when the
    /// response arrived, usually a moment earlier. A sample older than the last recorded one is ignored.
    public mutating func record(_ sample: ServerTimeSample, at reading: ClockReading) {
        if let syncServerTime, sample.serverTime < syncServerTime {
            return
        }
        let age = reading.wallTime.timeIntervalSince(sample.receivedAt)
        let anchoredUptime = reading.uptime - age
        let isFresh = age >= 0 && age <= Self.maximumSampleAge && anchoredUptime >= 0
        syncServerTime = sample.serverTime
        syncWallTime = sample.receivedAt
        syncUptime = isFresh ? anchoredUptime : nil
        if isFresh {
            // The server is the authority: a fresh sync also discards an estimate that a wall clock
            // set ahead had pushed too far.
            latestServerTime = sample.serverTime.addingTimeInterval(age)
        } else if let latestServerTime, latestServerTime > sample.serverTime {
            // An old sample says nothing about now; keep the later estimate.
        } else {
            latestServerTime = sample.serverTime
        }
    }

    /// The estimated server time at `reading`. Before any sync it is the device wall clock (or the
    /// latest server time seen, if that is later).
    public func now(at reading: ClockReading) -> Date {
        var estimates: [Date] = []
        if let syncServerTime, let syncWallTime {
            let offset = syncServerTime.timeIntervalSince(syncWallTime)
            estimates.append(reading.wallTime.addingTimeInterval(offset))
        } else {
            estimates.append(reading.wallTime)
        }
        if let syncServerTime, let syncUptime, reading.uptime >= syncUptime {
            estimates.append(syncServerTime.addingTimeInterval(reading.uptime - syncUptime))
        }
        if let latestServerTime {
            estimates.append(latestServerTime)
        }
        return estimates.max() ?? reading.wallTime
    }

    /// Returns `now(at:)` and remembers it as the latest server time seen.
    @discardableResult
    public mutating func advance(to reading: ClockReading) -> Date {
        let now = now(at: reading)
        latestServerTime = now
        return now
    }
}
