import RemoteCore
import Testing

@testable import PairingFeature

@Suite("Pairing model")
@MainActor
struct PairingModelTests {
    private let clock = ManualClock()

    private func makeModel(
        _ controller: FakeTVController,
        credentials: (any CredentialStore)? = nil,
        timing: PairingTiming? = nil
    ) -> PairingModel {
        PairingModel(controller: controller, credentials: credentials, timing: timing, clock: clock)
    }

    /// Waits until exactly `count` tasks sleep on the clock, then moves it forward.
    private func advance(by duration: Duration, afterSleepers count: Int = 1) async {
        await waitUntil("\(count) sleeper(s)") { clock.sleeperCount == count }
        clock.advance(by: duration)
    }

    // MARK: - Accept on the TV

    @Test("Samsung: Allow on the TV pairs and ends connected")
    func acceptOnTV() async {
        let tvAnswer = Gate()
        let controller = FakeTVController(device: .fixture(.samsungTizen)) { _, pairing in
            await pairing.show(.acceptOnTV)
            try await tvAnswer.wait()
            await pairing.finish()
        }
        let model = makeModel(controller)
        #expect(model.phase == .idle)
        #expect(model.brand == .samsung)

        model.start()
        await waitUntil("the accept prompt") { model.phase.countdown != nil }
        #expect(model.phase.countdown?.total == .seconds(30))
        #expect(model.phase.countdown?.secondsRemaining == 30)

        await tvAnswer.open()
        await waitUntil("paired") { model.phase == .paired }
        #expect(model.attemptCount == 1)
        #expect(await controller.connectCount == 1)
        #expect(await controller.disconnectCount == 0)
    }

    @Test("The countdown ticks every second, waits a grace period, then reports an expired request")
    func acceptCountdownExpires() async {
        let neverAnswered = Gate()
        let controller = FakeTVController(device: .fixture(.lgWebOS)) { _, pairing in
            await pairing.show(.acceptOnTV)
            try await neverAnswered.wait()
        }
        let timing = PairingTiming(acceptWindow: .seconds(3), acceptGrace: .seconds(2))
        let model = makeModel(controller, timing: timing)
        model.start()
        await waitUntil("the accept prompt") { model.phase.countdown != nil }

        await advance(by: .seconds(1))
        await waitUntil("2 s left") { model.phase.countdown?.secondsRemaining == 2 }
        #expect(model.phase.countdown?.fractionRemaining == 2.0 / 3.0)
        await advance(by: .seconds(1))
        await waitUntil("1 s left") { model.phase.countdown?.secondsRemaining == 1 }
        await advance(by: .seconds(1))
        await waitUntil("the countdown end") { model.phase.countdown?.hasEnded == true }
        #expect(model.phase.countdown?.secondsRemaining == 0)

        await advance(by: .seconds(2))
        await waitUntil("the expiry") { model.phase.failure != nil }
        #expect(model.phase.failure?.reason == .promptExpired)
        #expect(model.phase.failure?.primaryAction == .tryAgain)
        await waitUntil("the disconnect") { await controller.disconnectCount == 1 }
    }

    @Test("After the TV accepts, the screen shows the connection finishing")
    func finishReturnsToConnecting() async {
        let tvAnswer = Gate()
        let capabilities = Gate()
        let controller = FakeTVController(device: .fixture(.lgWebOS)) { _, pairing in
            await pairing.show(.acceptOnTV)
            try await tvAnswer.wait()
            await pairing.finish()
            try await capabilities.wait()
        }
        let model = makeModel(controller)
        model.start()
        await waitUntil("the accept prompt") { model.phase.countdown != nil }
        await tvAnswer.open()
        await waitUntil("connecting again") { model.phase == .connecting }
        await capabilities.open()
        await waitUntil("paired") { model.phase == .paired }
    }

    // MARK: - Codes

    @Test("Android TV: the typed code is normalized and sent automatically when complete")
    func codeEntry() async {
        let received = Recorder<String>()
        let controller = FakeTVController(device: .fixture(.androidTVRemote)) { _, pairing in
            await pairing.show(.enterCode(.sixHex))
            let code = try await pairing.requestCode(.sixHex, attempt: 1)
            await received.append(code)
            await pairing.finish()
        }
        let model = makeModel(controller)
        model.start()
        await waitUntil("the code request") { model.phase.codeRequest != nil }
        #expect(model.phase.codeRequest?.followsWrongCode == false)

        model.updateCode("a1b2c")
        #expect(model.codeEntry?.characters == "A1B2C")
        #expect(model.phase.codeRequest != nil)
        model.updateCode("a1b2c\u{0663}")
        await waitUntil("paired") { model.phase == .paired }
        #expect(await received.values == ["A1B2C3"])
    }

    @Test("A wrong code asks for the new one with an empty field")
    func wrongCodeRetry() async {
        let received = Recorder<String>()
        let controller = FakeTVController(device: .fixture(.androidTVRemote)) { _, pairing in
            let first = try await pairing.requestCode(.sixHex, attempt: 1)
            await received.append(first)
            let second = try await pairing.requestCode(.sixHex, attempt: 2)
            await received.append(second)
            await pairing.finish()
        }
        let model = makeModel(controller)
        model.start()
        await waitUntil("the first code request") { model.phase.codeRequest?.attempt == 1 }
        model.updateCode("111111")
        await waitUntil("the second code request") { model.phase.codeRequest?.attempt == 2 }
        #expect(model.phase.codeRequest?.followsWrongCode == true)
        #expect(model.codeEntry?.characters.isEmpty == true)

        model.updateCode("ABCDEF")
        await waitUntil("paired") { model.phase == .paired }
        #expect(await received.values == ["111111", "ABCDEF"])
    }

    @Test("A code typed before the adapter asks is kept and sent when it asks")
    func codeTypedEarly() async {
        let adapterReady = Gate()
        let received = Recorder<String>()
        let controller = FakeTVController(device: .fixture(.androidTVRemote)) { _, pairing in
            await pairing.show(.enterCode(.sixHex))
            try await adapterReady.wait()
            let code = try await pairing.requestCode(.sixHex, attempt: 1)
            await received.append(code)
            await pairing.finish()
        }
        let model = makeModel(controller)
        model.start()
        await waitUntil("the code instructions") { model.phase.codeRequest != nil }
        model.updateCode("c0ffee")
        #expect(model.codeEntry?.isComplete == true)
        #expect(model.phase.codeRequest != nil)

        await adapterReady.open()
        await waitUntil("paired") { model.phase == .paired }
        #expect(await received.values == ["C0FFEE"])
    }

    @Test("Cancel during code entry tells the adapter and closes the connection")
    func cancelDuringCodeEntry() async {
        let outcome = Recorder<TVError>()
        let controller = FakeTVController(device: .fixture(.androidTVRemote)) { _, pairing in
            do {
                _ = try await pairing.requestCode(.sixHex, attempt: 1)
            } catch let error as TVError {
                await outcome.append(error)
                throw error
            }
        }
        let model = makeModel(controller)
        model.start()
        await waitUntil("the code request") { model.phase.codeRequest != nil }

        model.cancel()
        #expect(model.phase == .cancelled)
        #expect(model.codeEntry == nil)
        await waitUntil("the adapter sees the cancellation") { await outcome.values == [.cancelled] }
        await waitUntil("the disconnect") { await controller.disconnectCount == 1 }
        #expect(model.phase == .cancelled)
    }

    @Test("A code that takes too long to check times out")
    func codeCheckTimesOut() async {
        let neverChecked = Gate()
        let controller = FakeTVController(device: .fixture(.androidTVRemote)) { _, pairing in
            _ = try await pairing.requestCode(.sixHex, attempt: 1)
            try await neverChecked.wait()
        }
        let timing = PairingTiming(acceptWindow: .seconds(60), codeCheckTimeout: .seconds(20))
        let model = makeModel(controller, timing: timing)
        model.start()
        await waitUntil("the code request") { model.phase.codeRequest != nil }
        model.updateCode("123456")
        #expect(model.phase == .checkingCode)

        await advance(by: .seconds(20))
        await waitUntil("the timeout") { model.phase.failure != nil }
        #expect(model.phase.failure?.reason == .timedOut)
    }
}
