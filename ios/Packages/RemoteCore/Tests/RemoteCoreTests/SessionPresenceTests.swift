import Foundation
import RemoteCoreTesting
import Testing

@testable import RemoteCore

/// A TV that does not answer but announces itself is on, not asleep (#28): the session says so, not
/// for a hiccup, and tries again every 3 s until the TV answers or goes silent.
@Suite("Session: a TV that is on but cannot be reached", .timeLimit(.minutes(1)))
struct SessionPresenceTests {
    let presence = FakePresence(isAnnouncing: true)
    let harness: SessionHarness

    private var clock: ManualClock { harness.clock }

    init() {
        harness = SessionHarness(presence: presence)
    }

    @Test func theAppSaysSoAfter8SecondsAndTriesEvery3() {
        let configuration = SessionManager.Configuration()
        #expect(configuration.unreachableDelay == .seconds(8))
        #expect(configuration.awakeRetryInterval == .seconds(3))
    }

    // MARK: - While the session connects

    @Test func saysSoWhenTheSecondAttemptFails() async throws {
        let device = TVDevice.sample()
        let fake = FakeTVController(device: device, steps: [.hang, .hang])
        harness.factory.register(fake)
        let manager = harness.makeManager(.testing(initialBackoff: .milliseconds(250)))
        let connecting: Task<Void, any Error> = Task { try await manager.connect(to: device) }
        await timeOut(fake, attempt: 1, after: .seconds(5))
        await harness.expectPause(.milliseconds(250))
        // The question runs beside the second attempt, so its answer is there when that one fails.
        await presence.questions.wait(for: 1)
        #expect(manager.state.connection == .reconnecting(attempt: 2))
        await timeOut(fake, attempt: 2, after: .seconds(5))
        await #expect(throws: TVError.unreachable) {
            try await connecting.value
        }
        #expect(manager.state.connection == .failed(.unreachable))
        #expect(clock.now.offset == .milliseconds(10_250))
        #expect(presence.asked == [device])
        // It is not about the pairing (#21), and a command says why it goes nowhere.
        #expect(!manager.state.needsPairing)
        await #expect(throws: TVError.unreachable) {
            try await manager.send(.key(.select, .tap))
        }
    }

    @Test func doesNotSaySoForAHiccup() async throws {
        let (manager, fake) = try await harness.connected()
        await fake.script(Self.failures(4))
        let shown = connections(in: manager.stateUpdates(), until: .failed(.unreachable))
        await fake.simulateDrop()
        // The attempts fail at once, 1, 3, 6 and 9 s after the drop. No pause is longer than 3 s,
        // because the TV is on.
        for seconds in [1, 2, 3, 3] {
            await harness.expectPause(.seconds(seconds))
        }
        #expect(await shown.value == Self.drop(attempts: 4, then: .failed(.unreachable)))
        #expect(clock.now.offset == .seconds(9))
    }

    /// Nothing changes without a presence check, and nothing for a TV that stays silent either: the
    /// wait for the answers takes no extra time.
    @Test(arguments: [true, false])
    func aSilentTVLooksAsleepAtTheSameTime(_ canAsk: Bool) async throws {
        presence.setAnnouncing(false)
        let harness = canAsk ? self.harness : SessionHarness()
        let (manager, fake) = try await harness.connected()
        await fake.script(Self.failures(6))
        let shown = connections(in: manager.stateUpdates(), until: .asleep)
        await fake.simulateDrop()
        for seconds in [1, 2, 4, 8, 8, 8] {
            await harness.expectPause(.seconds(seconds))
        }
        #expect(await shown.value == Self.drop(attempts: 6, then: .asleep))
        // Neither with the first attempt, nor with the last: the screen would wait for the answer.
        #expect(presence.questions.value == (canAsk ? 4 : 0))
    }

    @Test func theWaitForTheAnswerIsPartOfThePause() async throws {
        let (manager, fake) = try await harness.connected()
        await fake.script(Self.failures(2) + [.succeed])
        let answer = presence.holdNextAnswer()
        presence.setAnnouncing(false)
        await fake.simulateDrop()
        await harness.expectPause(.seconds(1))
        await harness.expectPause(.seconds(2))
        await eventually { await manager.isWaitingForPresence }
        // The pause of 4 s began when the attempt failed.
        clock.advance(by: .seconds(3))
        answer.resume(with: .success(()))
        await harness.expectPause(.seconds(1))
        await waitForState(of: manager) { $0.isConnected }
        #expect(clock.now.offset == .seconds(7))
    }

    @Test func aQuestionOutlivesAnAttemptThatFailsAtOnce() async throws {
        let device = TVDevice.sample()
        let fake = FakeTVController(device: device, steps: Self.failures(5))
        harness.factory.register(fake)
        let manager = harness.makeManager(.testing(initialBackoff: .milliseconds(250)))
        let connecting: Task<Void, any Error> = Task { try await manager.connect(to: device) }
        // The second attempt asks, 0.25 s after the first. Nobody needs the answer until the pause
        // would be longer than 3 s, so the next three attempts do not ask again.
        for milliseconds in [250, 500, 1_000, 2_000] {
            await harness.expectPause(.milliseconds(milliseconds))
        }
        await clock.waitForSleepers(1)
        #expect(presence.questions.value == 1)
        await harness.expectPause(.seconds(3))
        try await connecting.value
        #expect(manager.state.isConnected)
    }

    @Test func anOldAnswerDoesNotCount() async throws {
        let device = TVDevice.sample()
        let fake = FakeTVController(device: device, otherwise: .hang)
        harness.factory.register(fake)
        let manager = harness.makeManager(.testing(initialBackoff: .milliseconds(250)))
        let connecting: Task<Void, any Error> = Task { try await manager.connect(to: device) }
        await timeOut(fake, attempt: 1, after: .milliseconds(2_400))
        await harness.expectPause(.milliseconds(250))
        await presence.questions.wait(for: 1)
        await timeOut(fake, attempt: 2, after: .milliseconds(2_400))
        await harness.expectPause(.milliseconds(500))
        await timeOut(fake, attempt: 3, after: .milliseconds(2_400))
        // The TV is switched off. Its "yes" is more than 5 s old when the next attempt starts.
        await announce(false)
        await harness.expectPause(.seconds(1))
        await timeOut(fake, attempt: 4, after: .milliseconds(2_400))
        await clock.waitForSleepers(1)
        #expect(manager.state.connection == .reconnecting(attempt: 4))
        #expect(presence.questions.value == 2)
        await manager.disconnect()
        await #expect(throws: TVError.cancelled) {
            try await connecting.value
        }
    }

    @Test func announcementsThatStartMeanATVThatWasJustSwitchedOn() async throws {
        presence.setAnnouncing(false)
        let (manager, fake) = try await harness.connected()
        await fake.script(Self.failures(5))
        let shown = connections(in: manager.stateUpdates(), until: .failed(.unreachable))
        await fake.simulateDrop()
        for seconds in [1, 2, 4] {
            await harness.expectPause(.seconds(seconds))
        }
        await announce(true)
        await harness.expectPause(.seconds(8))
        // It may answer in a moment, so the session tries once more before it calls it unreachable.
        await harness.expectPause(.seconds(3))
        #expect(await shown.value == Self.drop(attempts: 5, then: .failed(.unreachable)))
        #expect(clock.now.offset == .seconds(18))
    }

    @Test func announcementsThatStopLeadBackToTheBackoff() async throws {
        let (manager, fake) = try await harness.connected()
        await fake.script(Self.failures(6))
        let shown = connections(in: manager.stateUpdates(), until: .asleep)
        await fake.simulateDrop()
        await harness.expectPause(.seconds(1))
        await harness.expectPause(.seconds(2))
        await announce(false)
        for seconds in [3, 8, 8, 8] {
            await harness.expectPause(.seconds(seconds))
        }
        #expect(await shown.value == Self.drop(attempts: 6, then: .asleep))
    }

    @Test func announcementsThatStopAfterTheLastAttemptEndTheRun() async throws {
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 2))
        await fake.script(Self.failures(3))
        let shown = connections(in: manager.stateUpdates(), until: .asleep)
        await fake.simulateDrop()
        await harness.expectPause(.seconds(1))
        await harness.expectPause(.seconds(2))
        // Out of attempts, but the TV is on: one more, and then it is silent.
        await announce(false)
        await harness.expectPause(.seconds(3))
        #expect(await shown.value == Self.drop(attempts: 3, then: .asleep))
        #expect(clock.sleeperCount == 0)
    }

    // MARK: - While the session keeps trying

    @Test func triesAgainEvery3SecondsUntilTheTVAnswers() async throws {
        let (manager, fake) = try await unreachable(
            then: [.fail(.unreachable), .fail(.timedOut), .fail(.unreachable), .succeed]
        )
        let shown = connections(in: manager.stateUpdates(), until: .connected)
        for _ in 1...4 {
            await harness.expectPause(.seconds(3))
        }
        // No flicker while it tries, no prompt on the TV, and no wake signal: the TV is on.
        #expect(await shown.value == [.failed(.unreachable), .connected])
        #expect(await fake.pairingFlags.contains(true) == false)
        #expect(harness.waker.wakes.value == 0)
    }

    @Test func aTVThatGoesSilentLooksAsleep() async throws {
        let (manager, _) = try await unreachable(then: Self.failures(2) + [.succeed])
        let shown = connections(in: manager.stateUpdates(), until: .connected)
        await announce(false)
        // The user may be restarting it, so the backoff starts over.
        for seconds in [3, 1, 2] {
            await harness.expectPause(.seconds(seconds))
        }
        #expect(await shown.value == [.failed(.unreachable), .asleep, .connected])
    }

    @Test func aTVThatComesOnButDoesNotAnswerIsNotAsleepAnyMore() async throws {
        presence.setAnnouncing(false)
        let (manager, _) = try await harness.asleep(
            .sample(),
            then: Self.failures(3) + [.succeed],
            configuration: .testing(attempts: 1, keepsTrying: true)
        )
        let shown = connections(in: manager.stateUpdates(), until: .connected)
        await harness.expectPause(.seconds(2))
        await announce(true)
        await harness.expectPause(.seconds(4))
        // Just switched on, so it may answer in a moment.
        await clock.waitForSleepers(1)
        #expect(manager.state.connection == .asleep)
        await harness.expectPause(.seconds(3))
        await harness.expectPause(.seconds(3))
        #expect(await shown.value == [.asleep, .failed(.unreachable), .connected])
    }

    @Test func aTVThatStartsUpIsNeverCalledUnreachable() async throws {
        presence.setAnnouncing(false)
        let (manager, _) = try await harness.asleep(
            .sample(),
            then: Self.failures(2) + [.succeed],
            configuration: .testing(attempts: 1, keepsTrying: true)
        )
        let shown = connections(in: manager.stateUpdates(), until: .connected)
        await harness.expectPause(.seconds(2))
        await announce(true)
        await harness.expectPause(.seconds(4))
        await harness.expectPause(.seconds(3))
        #expect(await shown.value == [.asleep, .connected])
    }

    @Test func aTVThatAnswersSomethingIsNotUnreachable() async throws {
        let answer = TVError.protocolViolation("bad frame")
        let (manager, _) = try await unreachable(then: [.fail(answer), .succeed])
        let shown = connections(in: manager.stateUpdates(), until: .connected)
        await harness.expectPause(.seconds(3))
        await harness.expectPause(.seconds(4))
        #expect(await shown.value == [.failed(.unreachable), .failed(answer), .connected])
    }

    @Test func aTVThatRefusesIsStartingUp() async throws {
        let (manager, _) = try await unreachable(then: [.fail(.connectionRefused), .succeed])
        let shown = connections(in: manager.stateUpdates(), until: .connected)
        await harness.expectPause(.seconds(3))
        await harness.expectPause(.seconds(1))
        #expect(await shown.value == [.failed(.unreachable), .reconnecting(attempt: 1), .connected])
    }

    @Test func aRefusalStillMeansTheLostPairing() async throws {
        let (manager, fake) = try await unreachable(then: [.fail(.unauthorized)])
        await harness.expectPause(.seconds(3))
        let lost = await waitForState(of: manager) { $0.connection == .failed(.unauthorized) }
        #expect(lost.needsPairing)
        #expect(fake.connects.value == 6)
        #expect(clock.sleeperCount == 0)
    }
}

// MARK: - Helpers

extension SessionPresenceTests {
    private static func failures(_ count: Int) -> [ConnectStep] {
        Array(repeating: .fail(.unreachable), count: count)
    }

    /// What the session shows from a drop until it gives up: `count` attempts, then `end`.
    private static func drop(attempts count: Int, then end: ConnectionState) -> [ConnectionState] {
        var shown = [ConnectionState.connected]
        for attempt in 1...count {
            shown.append(.reconnecting(attempt: attempt))
        }
        shown.append(end)
        return shown
    }

    /// A session that lost its TV and cannot reach it, while the TV announces itself. Its two
    /// attempts run out after 3 s, which is too early to say so: it goes on until 9 s. `steps`
    /// script the connects after that.
    private func unreachable(then steps: [ConnectStep]) async throws -> (SessionManager, FakeTVController) {
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 2, keepsTrying: true))
        await fake.script(Self.failures(4) + steps)
        let shown = connections(in: manager.stateUpdates(), until: .failed(.unreachable))
        await fake.simulateDrop()
        for seconds in [1, 2, 3, 3] {
            await harness.expectPause(.seconds(seconds))
        }
        #expect(await shown.value == Self.drop(attempts: 4, then: .failed(.unreachable)))
        return (manager, fake)
    }

    /// The attempt, which hangs, runs into a timeout `duration` after it began.
    private func timeOut(_ fake: FakeTVController, attempt: Int, after duration: Duration) async {
        await fake.connects.wait(for: attempt)
        clock.advance(by: duration)
        await fake.failConnect(with: .timedOut)
    }

    /// The TV starts or stops announcing itself during the session's next pause.
    private func announce(_ isAnnouncing: Bool) async {
        await clock.waitForSleepers(1)
        presence.setAnnouncing(isAnnouncing)
    }
}

extension SessionManager {
    /// The last attempt failed, and the session waits for the answer of its presence check.
    var isWaitingForPresence: Bool {
        guard let session else { return false }
        return session.presenceQuestion != nil && session.attemptingRun == nil
    }
}
