import Foundation
import RemoteCoreTesting
import Testing

@testable import RemoteCore

/// When the session listens for a TV that does not answer (#28), and what its announcements mean
/// after a power off, in the background and at the end of a wake.
@Suite("Session: presence with power, wake and background", .timeLimit(.minutes(1)))
struct SessionPresenceLifecycleTests {
    let presence = FakePresence(isAnnouncing: true)
    let harness: SessionHarness

    private static let mac = MACAddress("02:00:00:00:00:28")

    private var clock: ManualClock { harness.clock }

    private var waker: FakeWaker { harness.waker }

    init() {
        harness = SessionHarness(presence: presence)
    }

    // MARK: - Power off

    @Test func aTVSwitchedOffFromTheAppStaysAsleep() async throws {
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 1, keepsTrying: true))
        try await manager.send(.powerOff)
        await fake.script(Self.failures(5))
        let shown = connections(in: manager.stateUpdates(), until: .failed(.unreachable))
        await fake.simulateDrop()
        // It announces itself a little longer, which means nothing: the normal backoff.
        await harness.expectPause(.seconds(2))
        await harness.expectPause(.seconds(4))
        await announce(false)
        await harness.expectPause(.seconds(8))
        // Switched on again with its own remote.
        await announce(true)
        await harness.expectPause(.seconds(8))
        await harness.expectPause(.seconds(3))
        #expect(await shown.value == [.connected, .asleep, .failed(.unreachable)])
        #expect(presence.questions.value == 5)
    }

    @Test func aTVSwitchedOffFromTheAppStaysAsleepOnForeground() async throws {
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 3))
        try await manager.send(.powerOff)
        await fake.script(Self.failures(3))
        await fake.simulateDrop()
        await waitForState(of: manager) { $0.connection == .asleep }
        await manager.enterBackground()
        await manager.enterForeground()
        await waitForState(of: manager) { $0.connection == .reconnecting(attempt: 1) }
        let shown = connections(in: manager.stateUpdates(), until: .asleep)
        await harness.expectPause(.seconds(1))
        await harness.expectPause(.seconds(2))
        let states = await shown.value
        #expect(!states.contains(.failed(.unreachable)))
    }

    @Test func aTVThatSaysItWasSwitchedOffLooksAsleep() async throws {
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 4))
        await fake.script(Self.failures(4))
        let shown = connections(in: manager.stateUpdates(), until: .asleep)
        // With its own remote: the adapter heard it from the TV, which announces itself a little longer.
        await fake.simulateDrop(.asleep)
        for seconds in [1, 2, 4, 8] {
            await harness.expectPause(.seconds(seconds))
        }
        let states = await shown.value
        #expect(!states.contains(.failed(.unreachable)))
    }

    @Test func aTVSwitchedOffLongAgoMayBeOnAgain() async throws {
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 2))
        try await manager.send(.powerOff)
        await fake.script(Self.failures(5))
        await fake.simulateDrop()
        await waitForState(of: manager) { $0.connection == .asleep }
        await manager.enterBackground()
        await clock.waitForSleepers(1)
        clock.advance(by: .seconds(300))
        await waitForState(of: manager) { $0.connection == .disconnected }
        await manager.enterForeground()
        for seconds in [1, 3, 3, 3] {
            await harness.expectPause(.seconds(seconds))
        }
        await waitForState(of: manager) { $0.connection == .failed(.unreachable) }
    }

    // MARK: - Background and Demo TV

    @Test func theBackgroundEndsTheQuestionOfARun() async throws {
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 2))
        await fake.script(Self.failures(2) + [.succeed])
        _ = presence.holdNextAnswer()
        await fake.simulateDrop()
        await harness.expectPause(.seconds(1))
        await harness.expectPause(.seconds(2))
        await eventually { await manager.isWaitingForPresence }
        await manager.enterBackground()
        await presence.cancellations.wait(for: 1)
        // Without an answer the TV looks asleep, until the foreground tries again.
        await waitForState(of: manager) { $0.connection == .asleep }
        await manager.enterForeground()
        await waitForState(of: manager) { $0.isConnected }
        #expect(presence.questions.value == 1)
    }

    @Test func theBackgroundEndsTheQuestionWhileItKeepsTrying() async throws {
        let (manager, fake) = try await harness.asleep(
            .sample(),
            then: [.fail(.unreachable), .succeed],
            configuration: .testing(attempts: 1, keepsTrying: true)
        )
        _ = presence.holdNextAnswer()
        await harness.expectPause(.seconds(2))
        await eventually { await manager.isWaitingForPresence }
        await manager.enterBackground()
        await presence.cancellations.wait(for: 1)
        #expect(manager.state.connection == .asleep)
        #expect(fake.connects.value == 2)
        await manager.enterForeground()
        await waitForState(of: manager) { $0.isConnected }
    }

    @Test func asksNothingInTheBackground() async throws {
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 2))
        await fake.script(Self.failures(2))
        await fake.simulateDrop()
        await clock.waitForSleepers(1)
        await manager.enterBackground()
        // The reconnect in progress goes on; the background timer sleeps beside it.
        for seconds in [1, 2] {
            await clock.waitForSleepers(2)
            clock.advance(by: .seconds(seconds))
        }
        await waitForState(of: manager) { $0.connection == .asleep }
        #expect(presence.questions.value == 0)
    }

    @Test func theDemoTVIsNeverAskedAbout() async throws {
        let demo = TVDevice(tvProtocol: .demo, name: "Demo TV", host: "demo")
        harness.factory.register(FakeTVController(device: demo, steps: Self.failures(2)))
        let manager = harness.makeManager(.testing(attempts: 2))
        let connecting: Task<Void, any Error> = Task { try await manager.connect(to: demo) }
        await harness.expectPause(.seconds(1))
        await #expect(throws: TVError.unreachable) {
            try await connecting.value
        }
        #expect(manager.state.connection == .asleep)
        #expect(presence.questions.value == 0)
    }

    // MARK: - Wake

    @Test(arguments: [true, false])
    func aWakeThatFailsSaysWhetherTheTVIsOn(_ isAnnouncing: Bool) async throws {
        presence.setAnnouncing(isAnnouncing)
        let (manager, fake) = try await harness.asleep(
            .sample(mac: Self.mac),
            then: Self.failures(3),
            configuration: .testing(attempts: 1, wakeRetryWindow: .seconds(6))
        )
        let waking: Task<Void, any Error> = Task { try await manager.wake() }
        for expected in 2...4 {
            await clock.waitForSleepers(1)
            // Not before the window is over: a TV may announce itself before it accepts connections.
            #expect(manager.state.connection == .reconnecting(attempt: expected - 1))
            clock.advance(by: .seconds(2))
            await fake.connects.wait(for: expected)
        }
        await #expect(throws: TVError.unreachable) {
            try await waking.value
        }
        let end: ConnectionState = isAnnouncing ? .failed(.unreachable) : .asleep
        #expect(manager.state.connection == end)
        #expect(waker.wakes.value == 4)
    }

    @Test func turningTheTVOnAgainMakesItsAnnouncementsCount() async throws {
        let (manager, fake) = try await harness.connected(
            .sample(mac: Self.mac),
            configuration: .testing(attempts: 1, wakeRetryWindow: .seconds(2))
        )
        try await manager.send(.powerOff)
        await fake.script(Self.failures(1))
        await fake.simulateDrop()
        await waitForState(of: manager) { $0.connection == .asleep }
        let waking: Task<Void, any Error> = Task { try await manager.send(.powerOn) }
        await harness.expectPause(.seconds(2))
        await #expect(throws: TVError.unreachable) {
            try await waking.value
        }
        #expect(manager.state.connection == .failed(.unreachable))
    }

    @Test func aTVThatIsOnGetsNoWakeSignal() async throws {
        let device = TVDevice.sample(mac: Self.mac)
        harness.factory.register(FakeTVController(device: device, steps: Self.failures(5)))
        let manager = harness.makeManager(.testing(attempts: 2, wakesOnConnect: true))
        let connecting: Task<Void, any Error> = Task { try await manager.connect(to: device) }
        for seconds in [1, 3, 3, 3] {
            await harness.expectPause(.seconds(seconds))
        }
        await #expect(throws: TVError.unreachable) {
            try await connecting.value
        }
        #expect(manager.state.connection == .failed(.unreachable))
        #expect(waker.wakes.value == 0)
    }

    // MARK: - The end of a question

    @Test func aConnectionEndsTheQuestion() async throws {
        let (manager, fake) = try await harness.connected()
        await fake.script([.fail(.unreachable), .succeed])
        _ = presence.holdNextAnswer()
        await fake.simulateDrop()
        await harness.expectPause(.seconds(1))
        await harness.expectPause(.seconds(2))
        await waitForState(of: manager) { $0.isConnected }
        await presence.cancellations.wait(for: 1)
    }

    @Test func leavingTheTVEndsTheQuestion() async throws {
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 2))
        await fake.script(Self.failures(2))
        _ = presence.holdNextAnswer()
        await fake.simulateDrop()
        await harness.expectPause(.seconds(1))
        await harness.expectPause(.seconds(2))
        await eventually { await manager.isWaitingForPresence }
        await manager.disconnect()
        await presence.cancellations.wait(for: 1)
        #expect(manager.state == .idle)
    }

    @Test func tryAgainNeverWaitsForTheAnswer() async throws {
        let stubborn = StubbornPresence()
        let harness = SessionHarness(presence: stubborn)
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 2))
        await fake.script(Self.failures(2) + [.succeed])
        await fake.simulateDrop()
        await harness.expectPause(.seconds(1))
        await harness.expectPause(.seconds(2))
        await eventually { await manager.isWaitingForPresence }
        try await manager.reconnect()
        #expect(manager.state.isConnected)
        stubborn.answer()
    }

    @Test func whatTheAnnouncementsMean() {
        #expect(Self.meaning(of: []) == .unknown)
        #expect(Self.meaning(of: [true]) == .steady)
        #expect(Self.meaning(of: [false]) == .silent)
        #expect(Self.meaning(of: [false, true]) == .starting)
        #expect(Self.meaning(of: [false, true, true]) == .steady)
        #expect(Self.meaning(of: [true, false]) == .silent)
        #expect(Self.meaning(of: [true, true], after: .fading) == .fading)
        #expect(Self.meaning(of: [true, false, true], after: .fading) == .starting)
    }

    @Test func aNewRunForgetsTheAnnouncementsUnlessTheTVWasSwitchedOff() {
        for state in [Announcements.unknown, .silent, .starting, .steady] {
            var announcements = state
            announcements.forget()
            #expect(announcements == .unknown)
        }
        var switchedOff = Announcements.fading
        switchedOff.forget()
        #expect(switchedOff == .fading)
    }
}

// MARK: - Helpers

extension SessionPresenceLifecycleTests {
    private static func failures(_ count: Int) -> [ConnectStep] {
        Array(repeating: .fail(.unreachable), count: count)
    }

    private static func meaning(of answers: [Bool], after start: Announcements = .unknown) -> Announcements {
        var announcements = start
        for answer in answers {
            announcements.hear(answer)
        }
        return announcements
    }

    /// The TV starts or stops announcing itself during the session's next pause.
    private func announce(_ isAnnouncing: Bool) async {
        await clock.waitForSleepers(1)
        presence.setAnnouncing(isAnnouncing)
    }

    /// Goes on listening when its task is cancelled, unlike a good `TVPresence`.
    private final class StubbornPresence: TVPresence {
        private let end = AsyncCounter()

        func isAnnouncing(_ device: TVDevice) async -> Bool {
            await end.wait(for: 1)
            return true
        }

        func answer() {
            end.increment()
        }
    }
}
