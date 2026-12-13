import RemoteCore
import Testing

@testable import PairingFeature

@Suite("Pairing failures")
struct PairingFailureTests {
    private struct UnknownError: Error {}

    private struct Row {
        let error: TVError
        let reason: PairingFailure.Reason
        let primary: PairingAction
        let secondary: [PairingAction]
    }

    @Test("Every TVError maps to a reason and a clear next step")
    func everyErrorHasANextStep() {
        let table = [
            Row(error: .unreachable, reason: .unreachable, primary: .tryAgain, secondary: [.troubleshoot]),
            Row(error: .connectionRefused, reason: .connectionRefused, primary: .tryAgain, secondary: [.troubleshoot]),
            Row(error: .timedOut, reason: .timedOut, primary: .tryAgain, secondary: [.troubleshoot]),
            Row(error: .pairingRequired, reason: .pairingRequired, primary: .tryAgain, secondary: []),
            Row(error: .pairingRejected, reason: .rejected, primary: .tryAgain, secondary: [.troubleshoot]),
            Row(error: .pairingTimedOut, reason: .promptExpired, primary: .tryAgain, secondary: [.troubleshoot]),
            Row(error: .invalidPairingCode, reason: .wrongCode, primary: .tryAgain, secondary: []),
            Row(error: .unauthorized, reason: .unauthorized, primary: .pairAgain, secondary: [.close]),
            Row(error: .unsupported, reason: .unsupported, primary: .close, secondary: []),
            Row(error: .limitedMode, reason: .limitedMode, primary: .tryAgain, secondary: [.troubleshoot]),
            Row(error: .certificateChanged, reason: .certificateChanged, primary: .pairAgain, secondary: [.close]),
            Row(error: .untrustedHost, reason: .untrustedHost, primary: .troubleshoot, secondary: [.close]),
            Row(
                error: .protocolViolation("bad frame"), reason: .unexpectedReply, primary: .tryAgain,
                secondary: [.troubleshoot]),
            Row(error: .disabledRemotely, reason: .disabledRemotely, primary: .close, secondary: []),
        ]
        for row in table {
            let failure = PairingFailure(tvError: row.error)
            #expect(failure.reason == row.reason, "\(row.error)")
            #expect(failure.error == row.error, "\(row.error)")
            #expect(failure.primaryAction == row.primary, "\(row.error)")
            #expect(failure.secondaryActions == row.secondary, "\(row.error)")
            #expect(failure.actions.first == row.primary, "\(row.error)")
            #expect(failure.retestsOnForeground == (row.error == .limitedMode), "\(row.error)")
        }
    }

    @Test("A cancellation is not a failure")
    func cancellationIsNotAFailure() {
        #expect(PairingFailure(error: TVError.cancelled) == nil)
        #expect(PairingFailure(error: CancellationError()) == nil)
    }

    @Test("A foreign error becomes an unknown failure with retry and help")
    func foreignError() throws {
        let failure = try #require(PairingFailure(error: UnknownError()))
        #expect(failure.reason == .unknown)
        #expect(failure.error == nil)
        #expect(failure.actions == [.tryAgain, .troubleshoot])
    }

    @Test("Default timing follows each protocol's prompt window")
    func defaultTiming() {
        #expect(PairingTiming.standard(for: .samsungTizen).acceptWindow == .seconds(30))
        #expect(PairingTiming.standard(for: .lgWebOS).acceptWindow == .seconds(120))
        #expect(PairingTiming.standard(for: .androidTVRemote).acceptWindow == .seconds(60))
        #expect(PairingTiming.standard(for: .rokuECP).connectTimeout == .seconds(45))
    }

    @Test("Brand families group protocols")
    func brandFamilies() {
        #expect(TVBrandFamily(.samsungTizen) == .samsung)
        #expect(TVBrandFamily(.lgWebOS) == .lg)
        #expect(TVBrandFamily(.rokuECP) == .roku)
        #expect(TVBrandFamily(.androidTVRemote) == .androidTV)
        #expect(TVBrandFamily(.fireTV) == .other)
        #expect(TVBrandFamily(.demo) == .other)
    }
}
