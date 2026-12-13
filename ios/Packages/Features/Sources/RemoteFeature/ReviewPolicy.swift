import Foundation

/// When the remote asks for an App Store rating (#23). Only Apple's own prompt is used, with no
/// question of ours before it (App Review Guideline 5.6.1), and Apple still decides whether it
/// appears: at most three times in 365 days.
///
/// A request needs all of these:
/// - commands worked on at least `minimumActiveDays` different days, `minimumCommands` in all;
/// - at least `minimumSessionCommands` worked in this use of the app, and then `pause` went by
///   without a key press while the TV stayed connected;
/// - no trouble in the last `troubleQuietPeriod` (a failed command, a dropped or failed
///   connection, the TV asking for approval again), and nothing covers the remote, such as the
///   paywall;
/// - no request yet in this app version, and `minimumRequestInterval` since the last one.
public struct ReviewPolicy: Hashable, Sendable {
    public var minimumActiveDays: Int
    public var minimumCommands: Int
    public var minimumSessionCommands: Int
    /// How long the remote waits without a key press: a natural break, not the middle of use.
    public var pause: Duration
    /// How long after trouble the remote waits before it may ask.
    public var troubleQuietPeriod: TimeInterval
    /// 122 days, not 120: with 120, four requests fit in 365 days (days 0, 120, 240 and 360), and
    /// Apple would drop the fourth, spending that version's only request on nothing.
    public var minimumRequestInterval: TimeInterval

    public init(
        minimumActiveDays: Int = 3,
        minimumCommands: Int = 20,
        minimumSessionCommands: Int = 10,
        pause: Duration = .seconds(10),
        troubleQuietPeriod: TimeInterval = 5 * 60,
        minimumRequestInterval: TimeInterval = 122 * 24 * 60 * 60
    ) {
        self.minimumActiveDays = minimumActiveDays
        self.minimumCommands = minimumCommands
        self.minimumSessionCommands = minimumSessionCommands
        self.pause = pause
        self.troubleQuietPeriod = troubleQuietPeriod
        self.minimumRequestInterval = minimumRequestInterval
    }

    /// Whether the past requests leave room for one in `appVersion` now. The remote checks it
    /// before it waits for a pause, so it waits only when a request can follow.
    public func leavesRoom(after record: ReviewRecord, appVersion: String, now: Date) -> Bool {
        guard record.lastRequestVersion != appVersion else { return false }
        guard let lastRequest = record.lastRequestDate else { return true }
        // A clock set back gives a negative interval: no request until it passes the last one.
        return now.timeIntervalSince(lastRequest) >= minimumRequestInterval
    }

    /// Whether to request a review now, at the end of a pause.
    public func allowsRequest(
        record: ReviewRecord,
        session: ReviewSession,
        appVersion: String,
        isRemoteCovered: Bool,
        now: Date
    ) -> Bool {
        guard !isRemoteCovered, leavesRoom(after: record, appVersion: appVersion, now: now) else { return false }
        guard record.activeDays >= minimumActiveDays, record.successfulCommands >= minimumCommands else {
            return false
        }
        guard session.successfulCommands >= minimumSessionCommands else { return false }
        guard let trouble = session.lastTrouble else { return true }
        return now.timeIntervalSince(trouble) >= troubleQuietPeriod
    }
}

/// This use of the app, kept in memory only: from launch, or the return to the foreground, until
/// the app moves to the background.
public struct ReviewSession: Hashable, Sendable {
    /// Commands that worked in this use.
    public var successfulCommands: Int
    /// When the remote last had trouble. A new use keeps it.
    public var lastTrouble: Date?

    public init(successfulCommands: Int = 0, lastTrouble: Date? = nil) {
        self.successfulCommands = successfulCommands
        self.lastTrouble = lastTrouble
    }
}

/// What the device keeps for the rating prompt between launches: counts, days and the last
/// request. Nothing in it identifies the user, the phone or a TV.
public struct ReviewRecord: Hashable, Codable, Sendable {
    /// Different days with at least one command that worked.
    public var activeDays: Int
    /// The latest of those days.
    public var lastActiveDay: ReviewDay?
    /// Commands that worked, counted only up to `ReviewPolicy.minimumCommands`, so presses stop
    /// writing to the record once that many have worked.
    public var successfulCommands: Int
    /// The app version (`CFBundleShortVersionString`) of the last request.
    public var lastRequestVersion: String?
    /// When the last request was made.
    public var lastRequestDate: Date?

    private enum CodingKeys: String, CodingKey {
        case activeDays
        case lastActiveDay
        case successfulCommands
        case lastRequestVersion
        case lastRequestDate
    }

    public init(
        activeDays: Int = 0,
        lastActiveDay: ReviewDay? = nil,
        successfulCommands: Int = 0,
        lastRequestVersion: String? = nil,
        lastRequestDate: Date? = nil
    ) {
        self.activeDays = activeDays
        self.lastActiveDay = lastActiveDay
        self.successfulCommands = successfulCommands
        self.lastRequestVersion = lastRequestVersion
        self.lastRequestDate = lastRequestDate
    }

    /// Missing or damaged values read as a fresh start (no count, no day, no request), and the
    /// rest of the record still loads: a record from another app version keeps what it has.
    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        activeDays = max(0, (try? container.decodeIfPresent(Int.self, forKey: .activeDays)) ?? 0)
        lastActiveDay = try? container.decodeIfPresent(ReviewDay.self, forKey: .lastActiveDay)
        successfulCommands = max(0, (try? container.decodeIfPresent(Int.self, forKey: .successfulCommands)) ?? 0)
        lastRequestVersion = try? container.decodeIfPresent(String.self, forKey: .lastRequestVersion)
        lastRequestDate = try? container.decodeIfPresent(Date.self, forKey: .lastRequestDate)
    }
}

/// A day in the user's calendar, such as 15 January 2027.
public struct ReviewDay: Hashable, Codable, Comparable, Sendable {
    public var year: Int
    public var month: Int
    public var day: Int

    public init(year: Int, month: Int, day: Int) {
        self.year = year
        self.month = month
        self.day = day
    }

    /// The day `date` falls on in `calendar` (and its time zone).
    public init(_ date: Date, in calendar: Calendar) {
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        self.init(year: parts.year ?? 0, month: parts.month ?? 0, day: parts.day ?? 0)
    }

    public static func < (lhs: ReviewDay, rhs: ReviewDay) -> Bool {
        (lhs.year, lhs.month, lhs.day) < (rhs.year, rhs.month, rhs.day)
    }
}
