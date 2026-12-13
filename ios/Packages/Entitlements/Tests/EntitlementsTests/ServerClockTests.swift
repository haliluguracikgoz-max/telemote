import Foundation
import Testing

@testable import Entitlements

struct ServerClockTests {
    /// A sync whose response arrived when the device showed `wallTime` at `uptime`.
    private func synced(server: Date, wallTime: Date, uptime: TimeInterval) -> ServerClock {
        var clock = ServerClock()
        let reading = ClockReading(wallTime: wallTime, uptime: uptime)
        clock.record(ServerTimeSample(serverTime: server, receivedAt: wallTime), at: reading)
        return clock
    }

    @Test func withoutASyncTheDeviceClockCounts() {
        let clock = ServerClock()
        #expect(!clock.hasSynced)
        let reading = ClockReading(wallTime: TestTime.signIn, uptime: 10)
        #expect(clock.now(at: reading) == TestTime.signIn)
    }

    @Test func offsetIsServerMinusDevice() {
        let sample = ServerTimeSample(serverTime: TestTime.signIn, receivedAt: TestTime.after(-90))
        #expect(sample.offset == 90)
    }

    @Test func sameBootFollowsTheUptimeWhateverTheWallClockDoes() {
        let clock = synced(server: TestTime.signIn, wallTime: TestTime.signIn, uptime: 100)
        // Ten minutes later, with the wall clock set back by a day.
        let reading = ClockReading(wallTime: TestTime.after(600 - TestTime.day), uptime: 700)
        #expect(clock.now(at: reading) == TestTime.after(600))
    }

    @Test func wallClockSetForwardOnlyMovesTheEstimateForward() {
        let clock = synced(server: TestTime.signIn, wallTime: TestTime.signIn, uptime: 100)
        let reading = ClockReading(wallTime: TestTime.after(600 + TestTime.day), uptime: 700)
        #expect(clock.now(at: reading) == TestTime.after(600 + TestTime.day))
    }

    @Test func afterARebootTheOffsetCounts() {
        let clock = synced(server: TestTime.signIn, wallTime: TestTime.after(-30), uptime: 5_000)
        // Rebooted: the uptime is smaller than at the sync; the wall clock is honest.
        let reading = ClockReading(wallTime: TestTime.after(2 * TestTime.hour - 30), uptime: 60)
        #expect(clock.now(at: reading) == TestTime.after(2 * TestTime.hour))
    }

    @Test func rebootWithLargerUptimeStillUsesTheLaterEstimate() {
        let clock = synced(server: TestTime.signIn, wallTime: TestTime.signIn, uptime: 100)
        // Rebooted and up for longer than before the reboot: the uptime estimate undercounts, the
        // honest wall clock does not.
        let reading = ClockReading(wallTime: TestTime.after(10 * TestTime.hour), uptime: 3_600)
        #expect(clock.now(at: reading) == TestTime.after(10 * TestTime.hour))
    }

    @Test func timeNeverRunsBackwards() {
        var clock = synced(server: TestTime.signIn, wallTime: TestTime.signIn, uptime: 100)
        clock.advance(to: ClockReading(wallTime: TestTime.after(5 * TestTime.hour), uptime: 100 + 5 * TestTime.hour))
        // Rebooted and the wall clock set back by a day: the latest known time holds.
        let reading = ClockReading(wallTime: TestTime.after(6 * TestTime.hour - TestTime.day), uptime: 20)
        #expect(clock.now(at: reading) == TestTime.after(5 * TestTime.hour))
    }

    @Test func freshSyncUndoesAnEstimatePushedAhead() {
        var clock = synced(server: TestTime.signIn, wallTime: TestTime.signIn, uptime: 100)
        // The wall clock was set a day ahead, then a new response arrives with the real time.
        clock.advance(to: ClockReading(wallTime: TestTime.after(TestTime.day + 60), uptime: 160))
        let reading = ClockReading(wallTime: TestTime.after(TestTime.day + 120), uptime: 220)
        clock.record(ServerTimeSample(serverTime: TestTime.after(120), receivedAt: reading.wallTime), at: reading)
        // The wall clock goes back to the right time.
        let corrected = ClockReading(wallTime: TestTime.after(180), uptime: 280)
        #expect(clock.now(at: corrected) == TestTime.after(180))
    }

    @Test func anOlderSampleIsIgnored() {
        var clock = synced(server: TestTime.after(600), wallTime: TestTime.after(600), uptime: 700)
        let reading = ClockReading(wallTime: TestTime.after(610), uptime: 710)
        let stale = ServerTimeSample(serverTime: TestTime.after(-TestTime.day), receivedAt: TestTime.after(605))
        clock.record(stale, at: reading)
        #expect(clock.syncServerTime == TestTime.after(600))
    }

    @Test func aSampleReceivedAMomentAgoAnchorsTheUptimeAtArrival() {
        var clock = ServerClock()
        // The response arrived 2 seconds before it was recorded.
        let reading = ClockReading(wallTime: TestTime.after(2), uptime: 102)
        clock.record(ServerTimeSample(serverTime: TestTime.signIn, receivedAt: TestTime.signIn), at: reading)
        #expect(clock.syncUptime == 100)
        #expect(clock.latestServerTime == TestTime.after(2))
    }

    @Test func anOldSampleOnlyUpdatesTheOffset() {
        var clock = ServerClock()
        // A sample stored an hour ago, recorded at launch: no uptime anchor.
        let reading = ClockReading(wallTime: TestTime.after(TestTime.hour), uptime: 50)
        clock.record(
            ServerTimeSample(serverTime: TestTime.after(120), receivedAt: TestTime.signIn),
            at: reading
        )
        #expect(clock.syncUptime == nil)
        #expect(clock.now(at: reading) == TestTime.after(TestTime.hour + 120))
    }

    @Test func roundTripsThroughCoding() throws {
        var clock = synced(server: TestTime.signIn, wallTime: TestTime.after(-5), uptime: 100)
        clock.advance(to: ClockReading(wallTime: TestTime.after(55), uptime: 160))
        let snapshot = AccessSnapshot(userID: "u1", freeWindow: .standard, premium: .active, serverClock: clock)
        let decoded = try AccessSnapshotCoding.decode(AccessSnapshotCoding.encode(snapshot))
        #expect(decoded == snapshot)
    }
}
