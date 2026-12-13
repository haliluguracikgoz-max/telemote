import Foundation
import RemoteCoreTesting
import Testing

@testable import RemoteCore

/// A paired TV stays paired (#21): the session keeps trying a TV that does not answer while the
/// app is in the foreground, shows the TV's prompt during an automatic reconnect, gives up only
/// when the TV refuses the stored pairing, and never deletes stored secrets.
@Suite("Session: a paired TV stays paired", .timeLimit(.minutes(1)))
struct SessionPersistenceTests {
    let harness = SessionHarness()

    private var clock: ManualClock { harness.clock }

    private var waker: FakeWaker { harness.waker }

    /// Keeps trying after one attempt (the app does after six): pauses of 2 s, 4 s, then 8 s.
    private static let keepsTrying = SessionManager.Configuration.testing(attempts: 1, keepsTrying: true)

    private static let allowOnTV = ControllerState(connection: .pairing(.acceptOnTV))

    @Test func theAppKeepsTryingUpToEvery30Seconds() {
        let configuration = SessionManager.Configuration()
        #expect(configuration.keepsTrying)
        #expect(configuration.backoff.maximum == .seconds(30))
    }

    @Test func onlyARefusalOrAMissingPairingNeedsPairing() {
        let errors: [TVError] = [
            .unreachable, .connectionRefused, .timedOut, .pairingRequired, .pairingRejected, .pairingTimedOut,
            .invalidPairingCode, .unauthorized, .unsupported, .limitedMode, .certificateChanged, .untrustedHost,
            .protocolViolation("x"), .disabledRemotely, .cancelled,
        ]
        #expect(errors.filter(\.needsPairing) == [.pairingRequired, .pairingRejected, .unauthorized])
    }

    // MARK: - A TV that does not answer

    @Test func keepsTryingATVThatDoesNotAnswer() async throws {
        let (manager, fake) = try await harness.asleep(
            .sample(mac: MACAddress("02:00:00:00:00:21")),
            then: [.fail(.unreachable), .fail(.timedOut), .fail(.connectionRefused), .fail(.unreachable), .succeed],
            configuration: Self.keepsTrying
        )
        let shown = Self.connections(in: manager.stateUpdates(), until: .connected)
        // The pause grows from where the first run stopped to the backoff's maximum, and stays.
        for (attempt, seconds) in [(2, 2), (3, 4), (4, 8), (5, 8), (6, 8)] {
            await expectPause(.seconds(seconds))
            await fake.connects.wait(for: attempt)
        }
        // No flicker while it tries: the TV shows as asleep until it answers.
        #expect(await shown.value == [.asleep, .connected])
        #expect(fake.connects.value == 6)
        #expect(await fake.pairingFlags == Array(repeating: false, count: 6))
        // Trying never switches the TV on.
        #expect(waker.wakes.value == 0)
    }

    @Test func aFailureThatMayPassNeverNeedsPairing() async throws {
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 2, keepsTrying: true))
        let badFrame = TVError.protocolViolation("bad frame")
        await fake.script([.fail(badFrame), .fail(badFrame), .fail(badFrame), .succeed])
        await fake.simulateDrop()
        await expectPause(.seconds(1))
        await expectPause(.seconds(2))
        // The reconnect ran out of attempts; the session keeps trying by itself.
        let failed = await waitForState(of: manager) { $0.connection == .failed(badFrame) }
        #expect(!failed.needsPairing)
        await expectPause(.seconds(4))
        await fake.connects.wait(for: 4)
        await expectPause(.seconds(8))
        await waitForState(of: manager) { $0.isConnected }
        #expect(fake.connects.value == 5)
    }

    @Test func anUnansweredPromptOnTheTVIsNotAskedAgain() async throws {
        let (manager, fake) = try await harness.connected(configuration: Self.keepsTrying)
        await fake.script([.fail(.pairingTimedOut), .succeed])
        await fake.simulateDrop()
        await expectPause(.seconds(1))
        let unanswered = await waitForState(of: manager) { $0.connection == .failed(.pairingTimedOut) }
        // The TV did not refuse, so the pairing is not lost. But another attempt would make the TV
        // ask again, which the app never does by itself: it waits for the user.
        #expect(!unanswered.needsPairing)
        #expect(clock.sleeperCount == 0)
        await Nudge.foreground.apply(to: manager)
        await Nudge.networkChange.apply(to: manager)
        #expect(fake.connects.value == 2)
        // Try again.
        try await manager.reconnect()
        #expect(manager.state.isConnected)
        #expect(fake.connects.value == 3)
    }

    @Test(arguments: [TVError.unauthorized, .pairingRejected, .pairingRequired])
    func onlyARefusalOfTheStoredPairingStopsTrying(_ refusal: TVError) async throws {
        let (manager, fake) = try await harness.asleep(
            .sample(),
            then: [.fail(refusal)],
            configuration: Self.keepsTrying
        )
        await expectPause(.seconds(2))
        let lost = await waitForState(of: manager) { $0.connection == .failed(refusal) }
        #expect(lost.needsPairing)
        #expect(fake.connects.value == 2)
        #expect(clock.sleeperCount == 0)
    }

    @Test func findsATVSwitchedOffFromTheAppWhenItComesBack() async throws {
        let (manager, fake) = try await harness.connected(
            .sample(mac: MACAddress("02:00:00:00:00:21")),
            configuration: Self.keepsTrying
        )
        try await manager.send(.powerOff)
        await fake.script([.fail(.unreachable), .succeed])
        await fake.simulateDrop()
        await waitForState(of: manager) { $0.connection == .asleep }
        await expectPause(.seconds(2))
        await fake.connects.wait(for: 2)
        // Switched on again with its own remote.
        await expectPause(.seconds(4))
        await waitForState(of: manager) { $0.isConnected }
        #expect(fake.connects.value == 3)
        #expect(waker.wakes.value == 0)
    }

    @Test func aPairingScreenThatTimedOutIsNotRetried() async throws {
        let device = TVDevice.sample()
        let fake = FakeTVController(device: device, steps: [.fail(.pairingTimedOut)])
        harness.factory.register(fake)
        let manager = harness.makeManager(Self.keepsTrying)
        await #expect(throws: TVError.pairingTimedOut) {
            try await manager.connect(to: device, pairing: FakePairing())
        }
        // The TV may not be paired at all, so it gets no new prompt every few seconds.
        #expect(manager.state.connection == .failed(.pairingTimedOut))
        #expect(clock.sleeperCount == 0)
    }

    // MARK: - The TV's prompt during an automatic reconnect

    @Test func waitsForAllowOnTheTVDuringAReconnect() async throws {
        let (manager, fake) = try await harness.connected(configuration: Self.keepsTrying)
        await fake.script([.hang])
        await fake.simulateDrop()
        await expectPause(.seconds(1))
        await fake.connects.wait(for: 2)
        await fake.publishState(Self.allowOnTV)
        let asking = await waitForState(of: manager) { $0.connection == .pairing(.acceptOnTV) }
        // The remote keeps its layout while the TV asks, and the session has no timeout of its own.
        #expect(asking.controller.capabilities == ControllerState.connectedFake.capabilities)
        #expect(clock.sleeperCount == 0)
        await fake.finishConnect()
        await waitForState(of: manager) { $0.isConnected }
        #expect(fake.connects.value == 2)
    }

    @Test func theForegroundAndANetworkChangeLeaveThePromptOnTheTV() async throws {
        let (manager, fake) = try await harness.asleep(.sample(), then: [.hang], configuration: Self.keepsTrying)
        await expectPause(.seconds(2))
        await fake.connects.wait(for: 2)
        let shown = Self.connections(in: manager.stateUpdates(), until: .connected)
        await fake.publishState(Self.allowOnTV)
        await waitForState(of: manager) { $0.connection == .pairing(.acceptOnTV) }
        await manager.enterForeground()
        await manager.networkDidChange()
        #expect(manager.state.connection == .pairing(.acceptOnTV))
        #expect(fake.disconnects.value == 0)
        await fake.finishConnect()
        await waitForState(of: manager) { $0.isConnected }
        #expect(fake.connects.value == 2)
        // From the prompt straight to connected.
        #expect(await shown.value == [.asleep, .pairing(.acceptOnTV), .connected])
    }

    // MARK: - Foreground, network changes and the background

    @Test(arguments: Nudge.allCases)
    func aNudgeTriesATVThatDoesNotAnswerAtOnce(_ nudge: Nudge) async throws {
        let (manager, fake) = try await harness.asleep(.sample(), then: [.succeed], configuration: Self.keepsTrying)
        await clock.waitForSleepers(1)
        await nudge.apply(to: manager)
        await waitForState(of: manager) { $0.isConnected }
        #expect(fake.connects.value == 2)
        #expect(clock.now.offset == .zero)
    }

    @Test(arguments: Nudge.allCases)
    func aNudgeCutsTheBackoffOfAReconnectShort(_ nudge: Nudge) async throws {
        let (manager, fake) = try await harness.connected(
            configuration: .testing(keepsTrying: true, initialBackoff: .seconds(8))
        )
        await fake.simulateDrop()
        await waitForState(of: manager) { $0.connection == .reconnecting(attempt: 1) }
        await clock.waitForSleepers(1)
        await nudge.apply(to: manager)
        await waitForState(of: manager) { $0.isConnected }
        #expect(fake.connects.value == 2)
        #expect(clock.now.offset == .zero)
    }

    @Test func aNetworkChangeLeavesAConnectedTVAlone() async throws {
        let (manager, fake) = try await harness.connected(configuration: Self.keepsTrying)
        await manager.networkDidChange()
        #expect(manager.state.isConnected)
        #expect(fake.connects.value == 1)
        #expect(fake.disconnects.value == 0)
    }

    @Test func aNetworkChangeLeavesALostPairingAlone() async throws {
        let (manager, fake) = try await harness.connected(configuration: Self.keepsTrying)
        await fake.simulateDrop(.failed(.unauthorized))
        await waitForState(of: manager) { $0.needsPairing }
        await manager.networkDidChange()
        #expect(manager.state.connection == .failed(.unauthorized))
        #expect(fake.connects.value == 1)
    }

    @Test func triesNothingInTheBackground() async throws {
        let (manager, fake) = try await harness.asleep(.sample(), then: [.hang], configuration: Self.keepsTrying)
        await expectPause(.seconds(2))
        await fake.connects.wait(for: 2)
        await manager.enterBackground()
        // The attempt in progress stops (iOS may suspend sockets anyway); the TV still shows asleep.
        await Self.waitForController(fake) { $0.connection == .disconnected }
        #expect(manager.state.connection == .asleep)
        // Only the background timer sleeps.
        await clock.waitForSleepers(1)
        clock.advance(by: .seconds(299))
        await manager.networkDidChange()
        #expect(clock.sleeperCount == 1)
        #expect(fake.connects.value == 2)
        await manager.enterForeground()
        await waitForState(of: manager) { $0.isConnected }
        #expect(fake.connects.value == 3)
    }

    // MARK: - Stored secrets

    @Test func storedSecretsStayWhateverTheTVDoes() async throws {
        let device = TVDevice.sample()
        let secrets = DeviceCredentials(token: "test-token", pinnedCertificateSHA256: Data([1, 2, 3]))
        let credentials = InMemoryCredentialStore([device.id: secrets])
        let devices = DeviceRepository.inMemory(
            store: InMemoryDeviceStore(SavedDevices(devices: [device], lastUsedID: device.id)),
            credentials: credentials
        )
        let fake = FakeTVController(
            device: device,
            steps: [.succeed, .fail(.unreachable), .fail(.timedOut), .fail(.pairingTimedOut), .fail(.unauthorized)]
        )
        harness.factory.register(fake)
        let manager = harness.makeManager(.testing(attempts: 2, keepsTrying: true), devices: devices)
        try await manager.connect(to: device)
        await fake.simulateDrop()
        await expectPause(.seconds(1))
        await expectPause(.seconds(2))
        await expectPause(.seconds(4))
        await waitForState(of: manager) { $0.connection == .failed(.pairingTimedOut) }
        // Try again: the TV refuses the stored pairing.
        await #expect(throws: TVError.unauthorized) {
            try await manager.reconnect()
        }
        #expect(manager.state.needsPairing)
        // Only the user removes a TV's secrets, by removing the TV.
        #expect(try await credentials.credentials(for: device.id) == secrets)
    }
}

// MARK: - Helpers

extension SessionPersistenceTests {
    /// What makes the session try again at once.
    enum Nudge: CaseIterable, Sendable {
        case foreground
        case networkChange

        func apply(to manager: SessionManager) async {
            switch self {
            case .foreground:
                await manager.enterBackground()
                await manager.enterForeground()
            case .networkChange:
                await manager.networkDidChange()
            }
        }
    }

    /// Waits for the session's next pause, checks that it does not end before `delay`, and lets
    /// `delay` pass. A longer pause shows as the next attempt never starting.
    private func expectPause(_ delay: Duration) async {
        await clock.waitForSleepers(1)
        clock.advance(by: delay - .milliseconds(1))
        #expect(clock.sleeperCount == 1, "The pause ended before \(delay)")
        clock.advance(by: .milliseconds(1))
    }

    /// The connections `updates` shows, without repeats, until `end`.
    private static func connections(
        in updates: AsyncStream<SessionState>,
        until end: ConnectionState
    ) -> Task<[ConnectionState], Never> {
        Task {
            var shown: [ConnectionState] = []
            for await state in updates {
                if shown.last != state.connection {
                    shown.append(state.connection)
                }
                if state.connection == end {
                    break
                }
            }
            return shown
        }
    }

    /// Waits until the fake TV's own state matches.
    private static func waitForController(
        _ fake: FakeTVController,
        where predicate: (ControllerState) -> Bool
    ) async {
        for await state in await fake.stateUpdates() where predicate(state) {
            return
        }
    }
}
