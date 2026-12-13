import Foundation
import RemoteCore
import Testing

@testable import RemoteFeature

/// Every error a TV can report.
private let everyError: [TVError] = [
    .unreachable, .connectionRefused, .timedOut, .pairingRequired, .pairingRejected, .pairingTimedOut,
    .invalidPairingCode, .unauthorized, .unsupported, .limitedMode, .certificateChanged, .untrustedHost,
    .protocolViolation("Bad frame"), .disabledRemotely, .cancelled,
]

/// The errors that mean the TV refused this phone's stored pairing, or there is none: core's
/// `TVError.needsPairing`, which `SessionState.needsPairing` reports (checked below).
private let lostPairing: Set<TVError> = [.unauthorized, .pairingRequired, .pairingRejected]

/// Pairing errors that are not an explicit refusal of the stored pairing.
private let otherPairingErrors: [TVError] = [
    .pairingRequired, .pairingRejected, .pairingTimedOut, .invalidPairingCode,
].filter { !lostPairing.contains($0) }

/// #21: a paired TV stays paired. Pair Again appears only when the TV explicitly refused this
/// phone's pairing; while the TV shows its own prompt, the remote asks the user to answer it there.
@MainActor
@Suite("Remote pairing", .timeLimit(.minutes(1)))
struct RemotePairingTests: RemoteModelTesting {
    let sink = RecordingSink()
    let scheduler = ManualScheduler()

    private func tv(_ tvProtocol: TVProtocol) -> TVDevice {
        var device = Fixtures.device
        device.tvProtocol = tvProtocol
        return device
    }

    @Test(arguments: everyError)
    func pairAgainIsOfferedOnlyWhenThePairingIsLost(error: TVError) async {
        let isLost = lostPairing.contains(error)
        let failed = makeModel(connection: .failed(error))
        #expect((failed.chip.action == .pairAgain) == isLost)
        #expect((failed.panel?.action == .pairAgain) == isLost)
        #expect((failed.panel == .pairingLost) == isLost)

        await sink.fail(.tap(.home), with: error)
        let connected = makeModel()
        connected.activate(.home)
        await connected.waitUntilIdle()
        #expect((connected.toast?.action == .pairAgain) == isLost)
    }

    /// The remote offers Pair Again for exactly the errors core stops the session on (#21).
    @Test(arguments: everyError)
    func pairAgainFollowsTheSessionsNeedsPairing(error: TVError) {
        let session = SessionState(device: Fixtures.device, controller: ControllerState(connection: .failed(error)))
        #expect(lostPairing.contains(error) == error.needsPairing)
        #expect((RemoteIssue(error) == .pairingLost) == session.needsPairing)
    }

    @Test(arguments: otherPairingErrors)
    func otherPairingErrorsKeepThePairingAndOfferToReconnect(error: TVError) {
        let model = makeModel(connection: .failed(error))
        #expect(RemoteIssue(error)?.action != .pairAgain)
        #expect(model.panel?.action == .reconnect)
        #expect(model.panel?.offersHelp == true)
        #expect(model.chip.action == .reconnect)
    }

    /// The session stops when no one answers the TV's prompt and does not ask again by itself: the
    /// panel says so and names the button to choose on the TV after Try Again.
    @Test func anUnansweredPromptNamesTheButtonToChooseAfterTryAgain() {
        let samsung = makeModel(connection: .failed(.pairingTimedOut), device: tv(.samsungTizen))
        #expect(samsung.panel == .unansweredPrompt(.allow))
        #expect(samsung.panel?.action == .reconnect)
        #expect(samsung.panel?.offersHelp == true)
        #expect(samsung.chip.status == .failed)
        #expect(samsung.chip.action == .reconnect)

        let lg = makeModel(connection: .failed(.pairingTimedOut), device: tv(.lgWebOS))
        #expect(lg.panel == .unansweredPrompt(.accept))
    }

    @Test func aTryAgainThatGoesUnansweredSaysSoInTheToast() async {
        await sink.fail(.reconnect, with: .pairingTimedOut)
        let model = makeModel(connection: .failed(.pairingTimedOut))
        model.performPanelAction()
        await model.waitUntilIdle()
        #expect(await sink.calls == [.reconnect])
        #expect(model.toast?.issue == .unansweredPrompt)
        #expect(model.toast?.action == .troubleshoot)
    }

    @Test func aLostPairingAlsoOffersHelp() {
        let model = makeModel(connection: .failed(.unauthorized))
        #expect(model.panel == .pairingLost)
        #expect(model.panel?.offersHelp == true)
    }

    @Test func theTVsPromptAsksToChooseAllowOnSamsung() {
        let model = makeModel(connection: .pairing(.acceptOnTV), device: tv(.samsungTizen))
        #expect(model.panel == .acceptOnTV(.allow))
        #expect(model.panel?.action == nil)
        #expect(model.panel?.offersHelp == true)
        #expect(model.chip.status == .acceptOnTV)
        #expect(model.chip.action == nil)
        #expect(model.chip.tone == .attention)
        #expect(model.availability == .unavailable)
        #expect(!model.canPress(.home))
    }

    @Test func otherTVsPromptsAskToChooseAccept() {
        let model = makeModel(connection: .pairing(.acceptOnTV), device: tv(.lgWebOS))
        #expect(model.panel == .acceptOnTV(.accept))
        #expect(TVPromptButton(.samsungTizen) == .allow)
        #expect(TVPromptButton(.lgWebOS) == .accept)
        #expect(TVPromptButton(.rokuECP) == .accept)
    }

    @Test func thePromptOutranksAWakeOrReconnectTheUserAskedFor() {
        let reconnecting = ConnectionChip(connection: .pairing(.acceptOnTV), canWake: true, isReconnecting: true)
        #expect(reconnecting.status == .acceptOnTV)
        #expect(reconnecting.action == nil)
        let waking = ConnectionChip(connection: .pairing(.acceptOnTV), canWake: true, isWaking: true)
        #expect(waking.status == .acceptOnTV)
    }

    @Test func aCodeBeingEnteredWaitsForPairingWithoutPairAgain() {
        let model = makeModel(connection: .pairing(.enterCode(.sixHex)))
        #expect(model.chip.status == .pairing)
        #expect(model.chip.action == nil)
        #expect(model.panel == .connecting)
    }

    @Test func aReconnectThroughTheTVsPromptNeverOffersPairAgain() {
        let model = makeModel(device: tv(.samsungTizen))
        let states: [ConnectionState] = [
            .reconnecting(attempt: 1), .pairing(.acceptOnTV), .reconnecting(attempt: 2), .connected,
        ]
        for connection in states {
            model.apply(ControllerState(connection: connection, supportedKeys: Fixtures.typicalKeys))
            #expect(model.chip.action != .pairAgain)
            #expect(model.panel?.action != .pairAgain)
        }
        #expect(model.panel == nil)
        #expect(model.canPress(.home))
    }
}
