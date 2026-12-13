import Foundation
import RemoteCoreTesting
import Testing

@testable import RemoteCore

@Suite("Command engine", .timeLimit(.minutes(1)))
struct CommandEngineTests {
    let clock = ManualClock()

    /// An engine in front of a connected fake TV.
    private func makeEngine(
        _ keyRepeat: KeyRepeatTiming = KeyRepeatTiming()
    ) async throws -> (CommandEngine, FakeTVController) {
        let fake = FakeTVController(device: .sample())
        try await fake.connect(pairing: nil)
        return (CommandEngine(controller: fake, clock: clock, keyRepeat: keyRepeat), fake)
    }

    /// An engine whose commands wait at `gate` for up to two seconds.
    private func makeEngine(gate: ConnectionGate) async throws -> (CommandEngine, FakeTVController) {
        let fake = FakeTVController(device: .sample())
        try await fake.connect(pairing: nil)
        let engine = CommandEngine(
            controller: fake,
            gate: gate,
            clock: clock,
            keyRepeat: KeyRepeatTiming(),
            gracePeriod: .seconds(2)
        )
        return (engine, fake)
    }

    @Test func sendsCommandsToTheController() async throws {
        let (engine, fake) = try await makeEngine()
        try await engine.send(.key(.select, .tap))
        try await engine.send(.setVolume(12))
        #expect(await fake.performed == [.key(.select, .tap), .setVolume(12)])
    }

    @Test func failuresComeBackAsTVError() async throws {
        let (engine, fake) = try await makeEngine()
        await fake.failPerform(with: .unsupported)
        await #expect(throws: TVError.unsupported) {
            try await engine.send(.key(.select, .tap))
        }
    }

    @Test func commandsRunInTheOrderTheyArrive() async throws {
        let (engine, fake) = try await makeEngine()
        let commands = (0..<20).map { Command.setVolume($0) }
        let first = await fake.holdNextPerform()
        var tasks: [Task<Void, any Error>] = [Task { try await engine.send(commands[0]) }]
        await fake.performCalls.wait(for: 1)
        for (index, command) in commands.enumerated().dropFirst() {
            tasks.append(Task { try await engine.send(command) })
            await eventually { await engine.waitingCount == index }
        }
        first.resume(with: .success(()))
        for task in tasks {
            try await task.value
        }
        #expect(await fake.performed == commands)
    }

    @Test func nativeHoldSendsDownThenUp() async throws {
        let (engine, fake) = try await makeEngine()
        engine.setHoldableKeys([.volumeUp])
        try await engine.keyDown(.volumeUp)
        try await engine.keyUp(.volumeUp)
        #expect(await fake.performed == [.key(.volumeUp, .down), .key(.volumeUp, .up)])
        #expect(clock.sleeperCount == 0)
    }

    @Test func heldKeyRepeatsAfterTheInitialDelay() async throws {
        let (engine, fake) = try await makeEngine()
        try await engine.keyDown(.volumeUp)
        #expect(await fake.performed.count == 1)
        await clock.waitForSleepers(1)
        clock.advance(by: .milliseconds(399))
        #expect(await fake.performed.count == 1)
        clock.advance(by: .milliseconds(1))
        await fake.performs.wait(for: 2)
        for expected in 3...5 {
            await clock.waitForSleepers(1)
            clock.advance(by: .milliseconds(119))
            #expect(await fake.performed.count == expected - 1)
            clock.advance(by: .milliseconds(1))
            await fake.performs.wait(for: expected)
        }
        try await engine.keyUp(.volumeUp)
        #expect(clock.sleeperCount == 0)
        clock.advance(by: .seconds(5))
        #expect(await fake.performed == Array(repeating: Command.key(.volumeUp, .tap), count: 5))
    }

    @Test func otherKeysTapOnce() async throws {
        let (engine, fake) = try await makeEngine()
        try await engine.keyDown(.select)
        try await engine.keyUp(.select)
        #expect(await fake.performed == [.key(.select, .tap)])
        #expect(clock.sleeperCount == 0)
    }

    @Test func cancellingHoldsStopsTheRepeats() async throws {
        let (engine, fake) = try await makeEngine()
        try await engine.keyDown(.channelUp)
        await clock.waitForSleepers(1)
        clock.advance(by: .milliseconds(400))
        await fake.performs.wait(for: 2)
        await engine.cancelHolds()
        clock.advance(by: .seconds(5))
        try await engine.keyUp(.channelUp)
        #expect(await fake.performed.count == 2)
        #expect(await engine.heldKeys.isEmpty)
    }

    @Test func repeatsStopAtTheSafetyCap() async throws {
        let timing = KeyRepeatTiming(
            initialDelay: .milliseconds(400),
            interval: .milliseconds(200),
            maximumHold: .seconds(1)
        )
        let (engine, fake) = try await makeEngine(timing)
        try await engine.keyDown(.volumeDown)
        // Repeats at 0.4, 0.6, 0.8 and 1.0 s held.
        for (index, step) in [400, 200, 200, 200].enumerated() {
            await clock.waitForSleepers(1)
            clock.advance(by: .milliseconds(step))
            await fake.performs.wait(for: index + 2)
        }
        await clock.waitForSleepers(1)
        clock.advance(by: .milliseconds(200))
        await eventually { await engine.heldKeys.isEmpty }
        clock.advance(by: .seconds(5))
        try await engine.keyUp(.volumeDown)
        #expect(await fake.performed.count == 5)
    }

    @Test func aFailedRepeatIsReportedOnRelease() async throws {
        let (engine, fake) = try await makeEngine()
        try await engine.keyDown(.volumeUp)
        await fake.failPerform(with: .timedOut)
        await clock.waitForSleepers(1)
        clock.advance(by: .milliseconds(400))
        await eventually { await engine.holdFailure(for: .volumeUp) != nil }
        #expect(clock.sleeperCount == 0)
        await #expect(throws: TVError.timedOut) {
            try await engine.keyUp(.volumeUp)
        }
    }

    @Test func commandsWaitForTheGateToOpen() async throws {
        let gate = ConnectionGate(.waiting)
        let (engine, fake) = try await makeEngine(gate: gate)
        let sending: Task<Void, any Error> = Task { try await engine.send(.key(.select, .tap)) }
        await clock.waitForSleepers(1)
        gate.set(.open)
        try await sending.value
        #expect(await fake.performed == [.key(.select, .tap)])
    }

    @Test func waitingCommandsTimeOut() async throws {
        let (engine, fake) = try await makeEngine(gate: ConnectionGate(.waiting))
        let sending: Task<Void, any Error> = Task { try await engine.send(.key(.select, .tap)) }
        await clock.waitForSleepers(1)
        clock.advance(by: .seconds(2))
        await #expect(throws: TVError.timedOut) {
            try await sending.value
        }
        #expect(await fake.performed.isEmpty)
    }

    @Test func queuedCommandsCountTheirWaitFromWhenTheyWereSent() async throws {
        let (engine, _) = try await makeEngine(gate: ConnectionGate(.waiting))
        let first: Task<Void, any Error> = Task { try await engine.send(.setVolume(1)) }
        await clock.waitForSleepers(1)
        clock.advance(by: .seconds(1))
        let secondDone = Locked(false)
        let second: Task<Void, any Error> = Task {
            defer { secondDone.set(true) }
            try await engine.send(.setVolume(2))
        }
        await eventually { await engine.waitingCount == 1 }
        clock.advance(by: .seconds(1))
        await #expect(throws: TVError.timedOut) {
            try await first.value
        }
        // The second command already waited one of its two seconds.
        await clock.waitForSleepers(1)
        clock.advance(by: .milliseconds(999))
        #expect(!secondDone.value)
        clock.advance(by: .milliseconds(1))
        await #expect(throws: TVError.timedOut) {
            try await second.value
        }
    }

    @Test func aClosedGateFailsAtOnce() async throws {
        let (engine, fake) = try await makeEngine(gate: ConnectionGate(.closed(.unauthorized)))
        await #expect(throws: TVError.unauthorized) {
            try await engine.send(.key(.select, .tap))
        }
        #expect(await fake.performed.isEmpty)
    }

    @Test func tapsReachTheControllerWithinTheLatencyBudget() async throws {
        let (engine, fake) = try await makeEngine()
        let p95 = try await tapLatency95(count: 500) {
            try await engine.send(.key(.select, .tap))
        }
        #expect(p95 < .milliseconds(30))
        #expect(fake.performs.value == 500)
    }
}
