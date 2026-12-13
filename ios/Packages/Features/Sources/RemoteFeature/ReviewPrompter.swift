import Foundation
import RemoteCore

/// Counts what the rating prompt needs and decides, when the remote pauses, whether to ask for an
/// App Store review (#23, `ReviewPolicy`). Make one for the app, keep `isRemoteCovered` current,
/// and give it to every `RemoteScreenModel` (the Demo TV's model ignores it). The remote screen
/// calls SwiftUI's `requestReview` each time `RemoteScreenModel.reviewRequestCount` goes up.
/// TestFlight never shows Apple's prompt, so the tests prove when it is requested.
@MainActor
public final class ReviewPrompter {
    public let policy: ReviewPolicy
    /// Whether something covers the remote now, such as the paywall or a sheet: no request then.
    public var isRemoteCovered: @MainActor () -> Bool = { false }
    /// What is kept between launches.
    public private(set) var record: ReviewRecord
    /// This use of the app.
    public private(set) var session = ReviewSession()

    private let store: any ReviewRecordStore
    private let appVersion: String
    private let calendar: Calendar
    private let now: @MainActor () -> Date
    /// The remote had trouble with the connection and the TV is not connected again yet.
    private var isRecovering = false

    /// - Parameters:
    ///   - appVersion: the app's version (`CFBundleShortVersionString`): one request per version.
    ///   - calendar: where days begin; the default follows the phone's time zone.
    ///   - now: the current time (tests move it by hand).
    public init(
        store: any ReviewRecordStore,
        appVersion: String,
        policy: ReviewPolicy = ReviewPolicy(),
        calendar: Calendar = ReviewPrompter.phoneCalendar,
        now: @escaping @MainActor () -> Date = { Date() }
    ) {
        self.store = store
        self.appVersion = appVersion
        self.policy = policy
        self.calendar = calendar
        self.now = now
        record = store.load()
    }

    /// A Gregorian calendar in the phone's time zone, which follows the phone when it changes:
    /// days begin at local midnight, and years never restart with an era.
    public nonisolated static var phoneCalendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .autoupdatingCurrent
        return calendar
    }

    /// Whether a request could follow a pause now: only then does the remote wait for one.
    var awaitsPause: Bool {
        policy.leavesRoom(after: record, appVersion: appVersion, now: now())
    }

    /// A command worked. The record is saved only when a new day begins or the count still
    /// matters, not on every press.
    func commandSucceeded() {
        session.successfulCommands += 1
        var updated = record
        let today = ReviewDay(now(), in: calendar)
        // A day before the last one (the clock was set back) is not a new day.
        if updated.lastActiveDay.map({ today > $0 }) ?? true {
            updated.activeDays += 1
            updated.lastActiveDay = today
        }
        if updated.successfulCommands < policy.minimumCommands {
            updated.successfulCommands += 1
        }
        guard updated != record else { return }
        record = updated
        store.save(updated)
    }

    /// A command, or a wake or reconnect the user asked for, failed.
    func commandFailed() {
        session.lastTrouble = now()
    }

    /// Follows the TV's connection. A drop, a failure or the TV asking for approval again is
    /// trouble, and the quiet period runs from the moment the TV is connected again. Turning the
    /// TV off and on is not trouble.
    func connectionChanged(_ connection: ConnectionState) {
        switch connection {
        case .reconnecting, .failed, .pairing:
            session.lastTrouble = now()
            isRecovering = true
        case .connected:
            guard isRecovering else { return }
            session.lastTrouble = now()
            isRecovering = false
        case .disconnected, .connecting, .asleep:
            break
        }
    }

    /// The app moved to the background: the next use counts its commands from zero.
    func endSession() {
        session.successfulCommands = 0
    }

    /// At the end of a pause: whether to request a review now. The request is remembered at once,
    /// so it counts even when Apple decides not to show the prompt.
    func requestIfDue() -> Bool {
        let time = now()
        let allowed = policy.allowsRequest(
            record: record,
            session: session,
            appVersion: appVersion,
            isRemoteCovered: isRemoteCovered(),
            now: time
        )
        guard allowed else { return false }
        record.lastRequestVersion = appVersion
        record.lastRequestDate = time
        store.save(record)
        return true
    }
}
