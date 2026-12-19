import Foundation
import RemoteCoreTesting
import Testing

@testable import RemoteCore

/// A TV that refuses the connection is starting up (#28): the session shows it as reconnecting, not
/// as off, until it accepts the connection or its time is over. Right after the TV was switched off a
/// refusal means nothing.
@Suite("Session: a TV that starts up", .timeLimit(.minutes(1)))
struct SessionStartupTests {
    let harness = SessionHarness()

    private static let mac = MACAddress("02:00:00:00:00:28")

    /// One attempt, and 10 s for a TV that starts up instead of the app's 2 minutes.
    private static let shortWindow: SessionManager.Configuration = {
        var configuration = SessionManager.Configuration.testing(attempts: 1, wakeRetryWindow: .seconds(6))
        configuration.startupWindow = .seconds(10)
        return configuration
    }()

    private var clock: ManualClock { harness.clock }

    // MARK: - While it refuses connections

    @Test func triesEvery3SecondsUntilTheTVAcceptsTheConnection() async throws {
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 3))
        await fake.script(Self.refusals(5) + [.succeed])
        await fake.simulateDrop()
        await waitForState(of: manager) { $0.connection == .reconnecting(attempt: 1) }
        let shown = connections(in: manager.stateUpdates(), until: .connected)
        // Neither the growing backoff, nor the end after 3 attempts.
        for seconds in [1, 2, 3, 3, 3, 3] {
            await harness.expectPause(.seconds(seconds))
        }
        #expect(await shown.value == Self.states(attempts: 6, then: .connected))
    }

    @Test func aTVThatRefusesFor2MinutesHasAProblem() async throws {
        #expect(SessionManager.Configuration().startupWindow == .seconds(120))
        let (manager, fake) = try await harness.connected(configuration: .testing(keepsTrying: true))
        await fake.script(Self.refusals(44) + [.succeed])
        await fake.simulateDrop()
        await harness.expectPause(.seconds(1))
        await harness.expectPause(.seconds(2))
        for _ in 1...39 {
            await harness.expectPause(.seconds(3))
        }
        // It refused for the first time 119 s ago, so it gets one more attempt.
        await clock.waitForSleepers(1)
        #expect(clock.now.offset == .seconds(120))
        #expect(manager.state.connection == .reconnecting(attempt: 41))
        await harness.expectPause(.seconds(3))
        let failed = await waitForState(of: manager) { $0.connection == .failed(.connectionRefused) }
        #expect(!failed.needsPairing)
        // From then on the normal backoff. More refusals do not bring "reconnecting" back.
        let shown = connections(in: manager.stateUpdates(), until: .connected)
        for _ in 1...3 {
            await harness.expectPause(.seconds(8))
        }
        #expect(await shown.value == [.failed(.connectionRefused), .connected])
    }

    /// It may be the moment when the TV begins to accept connections.
    @Test(arguments: [TVError.connectionRefused, .protocolViolation("starting up")])
    func oneAttemptWithoutAnAnswerIsNotTheEnd(_ answer: TVError) async throws {
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 1))
        await fake.script(Self.refusals(1) + [.fail(.unreachable), .fail(answer), .fail(.timedOut), .succeed])
        await fake.simulateDrop()
        await waitForState(of: manager) { $0.connection == .reconnecting(attempt: 1) }
        let shown = connections(in: manager.stateUpdates(), until: .connected)
        for seconds in [1, 3, 3, 3, 3] {
            await harness.expectPause(.seconds(seconds))
        }
        #expect(await shown.value == Self.states(attempts: 5, then: .connected))
    }

    @Test(arguments: [true, false])
    func twoAttemptsWithoutAnAnswerMeanTheTVIsOff(_ canAsk: Bool) async throws {
        let harness = canAsk ? SessionHarness(presence: FakePresence()) : self.harness
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 1))
        await fake.script(Self.refusals(1) + Self.silences(2))
        let shown = connections(in: manager.stateUpdates(), until: .asleep)
        await fake.simulateDrop()
        for seconds in [1, 3, 3] {
            await harness.expectPause(.seconds(seconds))
        }
        #expect(await shown.value == Self.states(.connected, attempts: 3, then: .asleep))
    }

    @Test func aTVThatStartsUpIsNotUnreachableYet() async throws {
        let harness = SessionHarness(presence: FakePresence(isAnnouncing: true))
        let (manager, fake) = try await harness.connected(configuration: Self.shortWindow)
        await fake.script(Self.refusals(1) + Self.silences(4))
        let shown = connections(in: manager.stateUpdates(), until: .failed(.unreachable))
        await fake.simulateDrop()
        // It announces itself but does not answer. Nobody is asked to restart it before its 10 s are
        // over, which began with the refusal 1 s after the drop.
        for seconds in [1, 3, 3, 3, 3] {
            await harness.expectPause(.seconds(seconds))
        }
        #expect(await shown.value == Self.states(.connected, attempts: 5, then: .failed(.unreachable)))
    }

    // MARK: - A TV that was off

    @Test func aSleepingTVThatRefusesIsComingBack() async throws {
        let (manager, _) = try await harness.asleep(
            .sample(),
            then: Self.silences(1) + Self.refusals(2) + [.succeed],
            configuration: .testing(attempts: 1, keepsTrying: true)
        )
        let shown = connections(in: manager.stateUpdates(), until: .connected)
        // The second attempt in its sleep is refused, and a reconnect begins.
        for seconds in [2, 4, 1, 3] {
            await harness.expectPause(.seconds(seconds))
        }
        #expect(await shown.value == Self.states(.asleep, attempts: 2, then: .connected))
    }

    /// What the app shows while the user restarts a TV that could not be reached.
    @Test func aRestartedTVIsOffAndThenComesBack() async throws {
        let presence = FakePresence(isAnnouncing: true)
        let harness = SessionHarness(presence: presence)
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 2, keepsTrying: true))
        await fake.script(Self.silences(7) + Self.refusals(3) + [.succeed])
        await fake.simulateDrop()
        for seconds in [1, 2, 3, 3] {
            await harness.expectPause(.seconds(seconds))
        }
        await waitForState(of: manager) { $0.connection == .failed(.unreachable) }
        let shown = connections(in: manager.stateUpdates(), until: .connected)
        await harness.clock.waitForSleepers(1)
        presence.setAnnouncing(false)
        // It goes silent, so the backoff starts over, and the session soon notices that it is back.
        for seconds in [3, 1, 2, 4] {
            await harness.expectPause(.seconds(seconds))
        }
        // The last of these attempts was refused: a reconnect.
        for seconds in [1, 2, 3] {
            await harness.expectPause(.seconds(seconds))
        }
        #expect(await shown.value == Self.states(.failed(.unreachable), .asleep, attempts: 3, then: .connected))
    }

    @Test(arguments: SessionPersistenceTests.Nudge.allCases)
    func aNudgeTriesATVThatComesBackAtOnce(_ nudge: SessionPersistenceTests.Nudge) async throws {
        let (manager, fake) = try await harness.asleep(
            .sample(),
            then: Self.refusals(1) + [.succeed],
            configuration: .testing(attempts: 1, keepsTrying: true)
        )
        await harness.expectPause(.seconds(2))
        await waitForState(of: manager) { $0.connection == .reconnecting(attempt: 1) }
        await clock.waitForSleepers(1)
        await nudge.apply(to: manager)
        await waitForState(of: manager) { $0.isConnected }
        #expect(fake.connects.value == 3)
        #expect(clock.now.offset == .seconds(2))
    }

    // MARK: - A TV that goes off

    /// Until it was silent once. After that a refusal means that it comes back.
    @Test(arguments: [true, false])
    func aTVSwitchedOffFromTheAppMayRefuseForAMoment(_ canAsk: Bool) async throws {
        let harness = canAsk ? SessionHarness(presence: FakePresence()) : self.harness
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 1, keepsTrying: true))
        try await manager.send(.powerOff)
        await fake.script(Self.refusals(2) + Self.silences(1) + Self.refusals(1) + [.succeed])
        await fake.simulateDrop()
        await waitForState(of: manager) { $0.connection == .asleep }
        let shown = connections(in: manager.stateUpdates(), until: .connected)
        for seconds in [2, 4, 8, 8, 1] {
            await harness.expectPause(.seconds(seconds))
        }
        #expect(await shown.value == Self.states(.asleep, attempts: 1, then: .connected))
    }

    @Test func aTVThatSaysItWasSwitchedOffMayRefuseToo() async throws {
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 2))
        await fake.script(Self.refusals(2))
        let shown = connections(in: manager.stateUpdates(), until: .asleep)
        // With its own remote: the adapter heard it from the TV.
        await fake.simulateDrop(.asleep)
        await harness.expectPause(.seconds(1))
        await harness.expectPause(.seconds(2))
        #expect(await shown.value == Self.states(.connected, attempts: 2, then: .asleep))
    }
}

// MARK: - When someone waits for the TV

extension SessionStartupTests {
    @Test func aTVThatWokeUpGetsMoreTime() async throws {
        let (manager, fake) = try await harness.connected(
            .sample(mac: Self.mac),
            configuration: .testing(attempts: 1, wakeRetryWindow: .seconds(6))
        )
        // Switched off with the app, and on again at once: from now on a refusal counts.
        try await manager.send(.powerOff)
        await fake.script(Self.silences(1) + Self.refusals(4) + [.succeed])
        await fake.simulateDrop()
        await waitForState(of: manager) { $0.connection == .asleep }
        let waking: Task<Void, any Error> = Task { try await manager.wake() }
        for seconds in [2, 2, 2, 1, 3, 3] {
            await harness.expectPause(.seconds(seconds))
        }
        try await waking.value
        #expect(manager.state.isConnected)
        // No more wake signals once the TV is up.
        #expect(harness.waker.wakes.value == 4)
    }

    @Test func aWakeEndsWhenTheTVNeverFinishesStarting() async throws {
        let (manager, _) = try await harness.asleep(
            .sample(mac: Self.mac),
            then: Self.refusals(6),
            configuration: Self.shortWindow
        )
        let waking: Task<Void, any Error> = Task { try await manager.wake() }
        // Its 10 s began with the first refusal, 2 s after the wake signal.
        for seconds in [2, 2, 2, 1, 3, 3] {
            await harness.expectPause(.seconds(seconds))
        }
        await #expect(throws: TVError.connectionRefused) {
            try await waking.value
        }
        #expect(manager.state.connection == .failed(.connectionRefused))
    }

    @Test func tryAgainGivesTheTVItsWholeTimeAgain() async throws {
        let (manager, fake) = try await harness.connected(configuration: Self.shortWindow)
        await fake.script(Self.refusals(6) + [.succeed])
        await fake.simulateDrop()
        for seconds in [1, 3, 3, 3, 3] {
            await harness.expectPause(.seconds(seconds))
        }
        await waitForState(of: manager) { $0.connection == .failed(.connectionRefused) }
        let trying: Task<Void, any Error> = Task { try await manager.reconnect() }
        await harness.expectPause(.seconds(3))
        try await trying.value
        #expect(manager.state.isConnected)
    }

    @Test func thePairingScreenHearsOfTheRefusalAtOnce() async throws {
        let device = TVDevice.sample()
        harness.factory.register(FakeTVController(device: device, steps: Self.refusals(1)))
        let manager = harness.makeManager(.testing(keepsTrying: true))
        await #expect(throws: TVError.connectionRefused) {
            try await manager.connect(to: device, pairing: FakePairing())
        }
        // The screen offers to try again, so the session does not do it by itself.
        #expect(manager.state.connection == .failed(.connectionRefused))
        #expect(clock.sleeperCount == 0)
    }

    // MARK: - The background

    @Test func theBackgroundEndsTheRunWithItsAttempts() async throws {
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 1, keepsTrying: true))
        await fake.script(Self.refusals(2) + [.succeed])
        await fake.simulateDrop()
        await harness.expectPause(.seconds(1))
        await clock.waitForSleepers(1)
        await manager.enterBackground()
        // The attempt after this pause is the last one; the background timer sleeps beside it.
        await clock.waitForSleepers(2)
        clock.advance(by: .seconds(3))
        await waitForState(of: manager) { $0.connection == .failed(.connectionRefused) }
        #expect(fake.connects.value == 3)
        await manager.enterForeground()
        await waitForState(of: manager) { $0.isConnected }
        #expect(fake.connects.value == 4)
    }

    @Test func theTimeInTheBackgroundDoesNotCount() async throws {
        let device = TVDevice.sample()
        harness.factory.register(FakeTVController(device: device, steps: Self.refusals(3) + [.succeed]))
        let manager = harness.makeManager(.testing(attempts: 3))
        let connecting: Task<Void, any Error> = Task { try await manager.connect(to: device) }
        await clock.waitForSleepers(1)
        await manager.enterBackground()
        await clock.waitForSleepers(2)
        clock.advance(by: .seconds(200))
        // The second attempt was refused too, long after the first. The third one is the last, unless
        // the TV gets its whole time again.
        await clock.waitForSleepers(2)
        await manager.enterForeground()
        await harness.expectPause(.seconds(2))
        await harness.expectPause(.seconds(3))
        try await connecting.value
        #expect(manager.state.isConnected)
    }
}

// MARK: - Helpers

extension SessionStartupTests {
    private static func refusals(_ count: Int) -> [ConnectStep] {
        Array(repeating: .fail(.connectionRefused), count: count)
    }

    private static func silences(_ count: Int) -> [ConnectStep] {
        Array(repeating: .fail(.unreachable), count: count)
    }

    /// What the session shows: `before`, then `count` attempts to reconnect, then `end`.
    private static func states(
        _ before: ConnectionState...,
        attempts count: Int,
        then end: ConnectionState
    ) -> [ConnectionState] {
        var states = before
        for attempt in 1...count {
            states.append(.reconnecting(attempt: attempt))
        }
        states.append(end)
        return states
    }
}
