import Foundation
import RemoteCore
import Testing

@testable import Telemote

/// `reconnected` (ADR 0004) is measured from the session's states: only a TV connected before in
/// this run reconnects, and time in the background never counts.
@Suite("Reconnection tracker")
struct ReconnectionTrackerTests {
    private let hall = TVDevice(tvProtocol: .lgWebOS, name: "Hall", host: "192.168.1.20")
    private let den = TVDevice(tvProtocol: .samsungTizen, name: "Den", host: "192.168.1.21")
    private let start = ContinuousClock.now

    @Test func theFirstConnectionIsNotAReconnection() {
        var tracker = ReconnectionTracker()
        #expect(tracker.update(state(hall, .connecting), at: start) == nil)
        #expect(tracker.update(state(hall, .connected), at: at(800)) == nil)
    }

    @Test func aDropIsTimedUntilTheTVIsConnectedAgain() {
        var tracker = ReconnectionTracker()
        _ = tracker.update(state(hall, .connected), at: start)
        #expect(tracker.update(state(hall, .reconnecting(attempt: 1)), at: at(1_000)) == nil)
        #expect(tracker.update(state(hall, .reconnecting(attempt: 2)), at: at(1_400)) == nil)
        let reconnection = tracker.update(state(hall, .connected), at: at(1_650))
        #expect(reconnection == ReconnectionTracker.Reconnection(tvProtocol: .lgWebOS, duration: .milliseconds(650)))

        // Measured once: the next connected state is not another reconnection.
        #expect(tracker.update(state(hall, .connected), at: at(1_700)) == nil)
    }

    @Test func theWayBackFromTheBackgroundIsTimedFromTheForeground() {
        var tracker = ReconnectionTracker()
        _ = tracker.update(state(hall, .connected), at: start)
        tracker.enterBackground()
        // States the session publishes while the app is away start nothing.
        #expect(tracker.update(state(hall, .disconnected), at: at(5_000)) == nil)
        #expect(tracker.update(state(hall, .connecting), at: at(6_000)) == nil)

        tracker.enterForeground(state(hall, .connecting), at: at(60_000))
        let reconnection = tracker.update(state(hall, .connected), at: at(60_900))
        #expect(reconnection?.duration == .milliseconds(900))
    }

    @Test func aReconnectionUnderWayWhenTheAppLeavesIsNotCounted() {
        var tracker = ReconnectionTracker()
        _ = tracker.update(state(hall, .connected), at: start)
        _ = tracker.update(state(hall, .reconnecting(attempt: 1)), at: at(1_000))
        tracker.enterBackground()
        #expect(tracker.update(state(hall, .reconnecting(attempt: 2)), at: at(2_000)) == nil)
        #expect(tracker.update(state(hall, .connected), at: at(90_000)) == nil)
    }

    @Test func aConnectionThatSurvivedTheBackgroundIsNoEvent() {
        var tracker = ReconnectionTracker()
        _ = tracker.update(state(hall, .connected), at: start)
        tracker.enterBackground()
        tracker.enterForeground(state(hall, .connected), at: at(10_000))
        #expect(tracker.update(state(hall, .connected), at: at(10_100)) == nil)
    }

    @Test(arguments: [
        ConnectionState.disconnected,
        .asleep,
        .failed(.unreachable),
        .pairing(.acceptOnTV),
    ])
    func anInterruptionEndsTheMeasurement(_ interruption: ConnectionState) {
        var tracker = ReconnectionTracker()
        _ = tracker.update(state(hall, .connected), at: start)
        _ = tracker.update(state(hall, .reconnecting(attempt: 1)), at: at(1_000))
        #expect(tracker.update(state(hall, interruption), at: at(2_000)) == nil)

        // A new attempt is timed from its own start.
        _ = tracker.update(state(hall, .connecting), at: at(3_000))
        let reconnection = tracker.update(state(hall, .connected), at: at(3_500))
        #expect(reconnection?.duration == .milliseconds(500))
    }

    @Test func switchingToAnotherTVIsNotAReconnection() {
        var tracker = ReconnectionTracker()
        _ = tracker.update(state(hall, .connected), at: start)
        #expect(tracker.update(state(den, .connecting), at: at(1_000)) == nil)
        #expect(tracker.update(state(den, .connected), at: at(1_500)) == nil)

        // Back to the first TV, connected before in this run.
        _ = tracker.update(state(hall, .connecting), at: at(2_000))
        let reconnection = tracker.update(state(hall, .connected), at: at(2_300))
        #expect(reconnection == ReconnectionTracker.Reconnection(tvProtocol: .lgWebOS, duration: .milliseconds(300)))
    }

    @Test func noTVEndsTheMeasurement() {
        var tracker = ReconnectionTracker()
        _ = tracker.update(state(hall, .connected), at: start)
        _ = tracker.update(state(hall, .reconnecting(attempt: 1)), at: at(1_000))
        #expect(tracker.update(SessionState(), at: at(1_200)) == nil)
        #expect(tracker.update(state(hall, .connected), at: at(1_400)) == nil)
    }

    // MARK: - Helpers

    private func state(_ device: TVDevice, _ connection: ConnectionState) -> SessionState {
        SessionState(device: device, controller: ControllerState(connection: connection))
    }

    private func at(_ milliseconds: Int) -> ContinuousClock.Instant {
        start.advanced(by: .milliseconds(milliseconds))
    }
}
