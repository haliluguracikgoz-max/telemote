import RemoteCore
import Testing

@testable import PairingFeature

@Suite("Pairing model: failures and recovery")
@MainActor
struct PairingModelRecoveryTests {
    private let clock = ManualClock()

    private func makeModel(
        _ controller: FakeTVController,
        credentials: (any CredentialStore)? = nil,
        timing: PairingTiming? = nil
    ) -> PairingModel {
        PairingModel(controller: controller, credentials: credentials, timing: timing, clock: clock)
    }

    @Test("An unreachable TV fails with retry and help; retry disconnects, then connects again")
    func retryAfterUnreachable() async {
        let controller = FakeTVController(device: .fixture(.samsungTizen)) { attempt, _ in
            if attempt == 1 {
                throw TVError.unreachable
            }
        }
        let model = makeModel(controller)
        model.start()
        await waitUntil("the failure") { model.phase.failure != nil }
        #expect(model.phase.failure?.reason == .unreachable)
        #expect(model.phase.failure?.actions == [.tryAgain, .troubleshoot])
        let context = model.troubleshootingContext
        #expect(context.entryPoint == .pairing)
        #expect(context.tvProtocol == .samsungTizen)
        #expect(context.issue == .unreachable)

        model.retry()
        await waitUntil("paired") { model.phase == .paired }
        #expect(model.attemptCount == 2)
        #expect(await controller.connectCount == 2)
        #expect(await controller.disconnectCount == 1)
        #expect(model.troubleshootingContext.issue == nil)
    }

    @Test("Callbacks from a cancelled attempt never reach the screen")
    func staleAttemptIsIgnored() async {
        let staleCode = Recorder<TVError>()
        let firstAttemptResumes = Gate()
        let secondAttemptFinishes = Gate()
        let controller = FakeTVController(device: .fixture(.androidTVRemote)) { attempt, pairing in
            if attempt == 1 {
                try? await firstAttemptResumes.wait()
                await pairing.show(.acceptOnTV)
                do {
                    _ = try await pairing.requestCode(.sixHex, attempt: 1)
                } catch let error as TVError {
                    await staleCode.append(error)
                }
                throw TVError.unreachable
            }
            try await secondAttemptFinishes.wait()
        }
        let model = makeModel(controller)
        model.start()
        await waitUntil("the first connect") { await controller.connectCount == 1 }
        model.cancel()
        #expect(model.phase == .cancelled)
        model.retry()
        await waitUntil("the second connect") { await controller.connectCount == 2 }

        await firstAttemptResumes.open()
        await waitUntil("the stale code request") { await staleCode.values == [.cancelled] }
        #expect(model.phase == .connecting)

        await secondAttemptFinishes.open()
        await waitUntil("paired") { model.phase == .paired }
    }

    @Test("Unauthorized: Pair again forgets the stored keys, then pairs from scratch")
    func pairAgainForgetsCredentials() async throws {
        let device = TVDevice.fixture(.lgWebOS)
        let store = InMemoryCredentialStore([device.id: DeviceCredentials(clientKey: "stale-key")])
        let controller = FakeTVController(device: device) { attempt, pairing in
            if attempt == 1 {
                throw TVError.unauthorized
            }
            await pairing.show(.acceptOnTV)
            await pairing.finish()
        }
        let model = makeModel(controller, credentials: store)
        model.start()
        await waitUntil("the failure") { model.phase.failure != nil }
        #expect(model.phase.failure?.primaryAction == .pairAgain)

        model.pairAgain()
        await waitUntil("paired") { model.phase == .paired }
        #expect(try await store.credentials(for: device.id) == nil)
        #expect(model.attemptCount == 2)
    }

    @Test("Roku Limited mode tests again when the app returns to the foreground")
    func limitedModeRetestsOnForeground() async {
        let controller = FakeTVController(device: .fixture(.rokuECP)) { attempt, _ in
            if attempt == 1 {
                throw TVError.limitedMode
            }
        }
        let model = makeModel(controller)
        model.start()
        await waitUntil("the failure") { model.phase.failure != nil }
        #expect(model.phase.failure?.reason == .limitedMode)
        #expect(model.brand == .roku)

        model.appDidBecomeActive()
        await waitUntil("paired") { model.phase == .paired }
        #expect(model.attemptCount == 2)
    }

    @Test("Other failures wait for the user instead of retrying on foreground")
    func foregroundDoesNotRetryOtherFailures() async {
        let controller = FakeTVController(device: .fixture(.samsungTizen)) { _, _ in
            throw TVError.pairingRejected
        }
        let model = makeModel(controller)
        model.start()
        await waitUntil("the failure") { model.phase.failure != nil }
        model.appDidBecomeActive()
        #expect(model.phase.failure?.reason == .rejected)
        #expect(model.attemptCount == 1)
    }

    @Test("A connection that never answers times out and closes")
    func connectTimeout() async {
        let neverAnswers = Gate()
        let controller = FakeTVController(device: .fixture(.rokuECP)) { _, _ in
            try await neverAnswers.wait()
        }
        let timing = PairingTiming(acceptWindow: .seconds(60), connectTimeout: .seconds(5))
        let model = makeModel(controller, timing: timing)
        model.start()
        await waitUntil("the timeout timer") { clock.sleeperCount == 1 }
        clock.advance(by: .seconds(4))
        #expect(model.phase == .connecting)
        clock.advance(by: .seconds(1))
        await waitUntil("the timeout") { model.phase.failure != nil }
        #expect(model.phase.failure?.reason == .timedOut)
        await waitUntil("the disconnect") { await controller.disconnectCount == 1 }
    }

    @Test("An adapter that reports a cancellation ends as cancelled, not as an error")
    func adapterCancellation() async {
        let controller = FakeTVController(device: .fixture(.androidTVRemote)) { _, _ in
            throw TVError.cancelled
        }
        let model = makeModel(controller)
        model.start()
        await waitUntil("the end") { !model.phase.isInProgress }
        #expect(model.phase == .cancelled)
    }

    @Test("Start, retry and cancel are ignored when they do not apply")
    func ignoredActions() async {
        let tvAnswer = Gate()
        let controller = FakeTVController(device: .fixture(.samsungTizen)) { _, pairing in
            await pairing.show(.acceptOnTV)
            try await tvAnswer.wait()
        }
        let model = makeModel(controller)
        model.retry()
        model.cancel()
        model.pairAgain()
        #expect(model.phase == .idle)

        model.start()
        model.start()
        await waitUntil("the accept prompt") { model.phase.countdown != nil }
        model.retry()
        model.updateCode("123456")
        model.submitCode()
        #expect(model.phase.countdown != nil)
        #expect(model.attemptCount == 1)

        await tvAnswer.open()
        await waitUntil("paired") { model.phase == .paired }
        model.cancel()
        #expect(model.phase == .paired)
        #expect(await controller.disconnectCount == 0)
    }
}
