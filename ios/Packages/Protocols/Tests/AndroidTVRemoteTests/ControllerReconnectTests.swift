import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import AndroidTVRemote

/// A paired TV stays paired until the user removes it (issue #21). Only a TLS alert from the TV, which
/// rejects this remote's certificate, means "pairing required", then the re-pair flow. A TV that is
/// slow, restarting or drops the connection is `.unreachable` or `.timedOut`, which the session manager
/// retries, and nothing stored is deleted (§9).
@Suite("Android TV reconnects", .timeLimit(.minutes(1)))
struct ControllerReconnectTests {
    /// Another TV's certificate, for a control port that does not show the pairing port's.
    private static func otherCertificate() throws -> PeerCertificate {
        let der = try AndroidTVFixtures.vector("tronikos_profile_client__dnqualifier_tv").serverCertificate
        return PeerCertificate(der: der, sha256: Data(repeating: 0xC3, count: 32))
    }

    /// The TV's stored credentials and this install's client certificate are untouched.
    private static func expectNothingDeleted(_ harness: ControllerHarness) async throws {
        #expect(try await harness.storedCredentials() == ControllerHarness.paired)
        #expect(harness.identities.deletedLabels.isEmpty)
    }

    @Test(arguments: FakeAndroidTV.Refusal.allCases.filter { $0.isAlert })
    func aTLSAlertMeansPairingIsNeeded(_ refusal: FakeAndroidTV.Refusal) async throws {
        let script = FakeAndroidTV.Script(refusal: refusal)
        let harness = try ControllerHarness(script, credentials: ControllerHarness.paired)
        await #expect(throws: TVError.pairingRequired) {
            try await harness.controller.connect(pairing: nil)
        }
        #expect(await harness.connection == .failed(.pairingRequired))
        #expect(harness.tv.ports == [6_466])
        // Nothing is left that could try again: no timer and no open connection.
        #expect(harness.clock.sleeperCount == 0)
        let stillOpen = harness.tv.controlConnections.filter { !$0.closed }
        #expect(stillOpen.isEmpty)
        // The secrets stay until a new pairing succeeds.
        try await Self.expectNothingDeleted(harness)
        // The re-pair flow: refused again, then a new code, and the pin is taken anew.
        try await harness.controller.connect(pairing: ScriptedPairing(codes: ["FCA1B2"]))
        #expect(await harness.connection == .connected)
        #expect(harness.tv.ports == [6_466, 6_466, 6_467, 6_466])
        #expect(harness.tv.requests.last?.tls == .trustOnFirstUse(pinnedSHA256: nil))
        #expect(try await harness.storedCredentials()?.pinnedCertificateSHA256 == harness.tv.certificate.sha256)
    }

    @Test(arguments: FakeAndroidTV.Refusal.allCases.filter { !$0.isAlert })
    func aDroppedConnectionIsNotLostPairing(_ refusal: FakeAndroidTV.Refusal) async throws {
        let script = FakeAndroidTV.Script(refusal: refusal)
        let harness = try ControllerHarness(script, credentials: ControllerHarness.paired)
        await #expect(throws: TVError.unreachable) {
            try await harness.controller.connect(pairing: nil)
        }
        // Tried once more, then left to the session manager, which retries `.unreachable`.
        #expect(await harness.connection == .failed(.unreachable))
        #expect(harness.tv.ports == [6_466, 6_466])
        #expect(harness.clock.sleeperCount == 0)
        let stillOpen = harness.tv.controlConnections.filter { !$0.closed }
        #expect(stillOpen.isEmpty)
        try await Self.expectNothingDeleted(harness)
        // Not even with a pairing screen at hand: the TV never said that it forgot this remote.
        let pairing = ScriptedPairing(codes: ["FCA1B2"])
        await #expect(throws: TVError.unreachable) {
            try await harness.controller.connect(pairing: pairing)
        }
        #expect(pairing.prompts.isEmpty)
        #expect(harness.tv.ports == [6_466, 6_466, 6_466, 6_466])
        try await Self.expectNothingDeleted(harness)
    }

    @Test func aSlowTVTimesOutAndStaysPaired() async throws {
        var script = FakeAndroidTV.Script(knowsClient: true)
        script.staysQuiet = true
        let harness = try ControllerHarness(script, credentials: ControllerHarness.paired)
        let pairing = ScriptedPairing(codes: ["FCA1B2"])
        let connecting = Task {
            try await harness.controller.connect(pairing: pairing)
        }
        // No `remote_start` within the ready timeout.
        await harness.clock.waitForSleepers(1)
        harness.clock.advance(by: AndroidTVRemoteController.readyTimeout)
        await #expect(throws: TVError.timedOut) {
            try await connecting.value
        }
        #expect(await harness.connection == .failed(.timedOut))
        #expect(harness.tv.ports == [6_466])
        #expect(pairing.prompts.isEmpty)
        try await Self.expectNothingDeleted(harness)
    }

    @Test func oneSilentCloseIsRetried() async throws {
        var script = FakeAndroidTV.Script(knowsClient: true)
        script.silentControlCloses = 1
        let harness = try ControllerHarness(script, credentials: ControllerHarness.paired)
        try await harness.controller.connect(pairing: nil)
        #expect(await harness.connection == .connected)
        #expect(harness.tv.ports == [6_466, 6_466])
    }

    @Test func disconnectingDuringTheHandshakeCancels() async throws {
        var script = FakeAndroidTV.Script(knowsClient: true)
        script.holdsControlConnect = true
        let harness = try ControllerHarness(script, credentials: ControllerHarness.paired)
        let connecting = Task {
            try await harness.controller.connect(pairing: nil)
        }
        await eventually { harness.tv.requests.count == 1 }
        await harness.controller.disconnect()
        // Not taken for a dropped connection: no second try, and no pairing lost.
        await #expect(throws: TVError.cancelled) {
            try await connecting.value
        }
        #expect(await harness.connection == .disconnected)
        #expect(harness.tv.ports == [6_466])
    }

    /// The ready request may start the reader after a hop to the controller, once `disconnect()`
    /// has ended that connection: no reader starts for it.
    @Test func noReaderStartsForAnEndedConnection() async throws {
        let harness = try ControllerHarness()
        let ended = FakeStreamConnection(peerCertificate: harness.tv.certificate)
        await harness.controller.startReading(ended, generation: 1)
        #expect(await harness.controller.readerTask == nil)
    }

    @Test func aRemoteForgottenWhileConnectedNeedsPairing() async throws {
        let script = FakeAndroidTV.Script(knowsClient: true)
        let harness = try ControllerHarness(script, credentials: ControllerHarness.paired)
        try await harness.controller.connect(pairing: nil)
        harness.tv.forgetClient()
        try harness.control().fail(TransportError.tlsHandshakeFailed)
        await eventually { await harness.connection == .disconnected }
        // The session manager reconnects; the TV refuses, so the user is asked to pair again.
        await #expect(throws: TVError.pairingRequired) {
            try await harness.controller.connect(pairing: nil)
        }
        #expect(await harness.connection == .failed(.pairingRequired))
        #expect(harness.tv.ports == [6_466, 6_466])
        try await Self.expectNothingDeleted(harness)
    }

    @Test(arguments: [false, true])
    func theControlPortsOwnCertificateIsPinned(differentFromPairing: Bool) async throws {
        var script = FakeAndroidTV.Script()
        if differentFromPairing {
            script.controlCertificate = try Self.otherCertificate()
        }
        let harness = try ControllerHarness(script)
        try await harness.controller.connect(pairing: ScriptedPairing(codes: ["FCA1B2"]))
        let pin = (script.controlCertificate ?? harness.tv.certificate).sha256
        #expect(try await harness.storedCredentials()?.pinnedCertificateSHA256 == pin)
        // The next connection requires that pin.
        await harness.controller.disconnect()
        try await harness.controller.connect(pairing: nil)
        #expect(await harness.connection == .connected)
        #expect(harness.tv.requests.last?.tls == .trustOnFirstUse(pinnedSHA256: pin))
    }

    @Test func aNewCertificateNeedsTheUserBeforePairingAgain() async throws {
        // A factory reset: a new certificate, and the TV no longer knows this remote.
        var script = FakeAndroidTV.Script()
        script.controlCertificate = try Self.otherCertificate()
        let harness = try ControllerHarness(script, credentials: ControllerHarness.paired)
        let pairing = ScriptedPairing(codes: ["FCA1B2"])
        await #expect(throws: TVError.certificateChanged) {
            try await harness.controller.connect(pairing: pairing)
        }
        #expect(await harness.connection == .failed(.certificateChanged))
        // Never a silent re-pair past a changed certificate: the old pin stays until the user decides.
        #expect(harness.tv.ports == [6_466])
        #expect(pairing.prompts.isEmpty)
        #expect(try await harness.storedCredentials() == ControllerHarness.paired)
        // The user chose to pair again, so the app forgot the TV's credentials.
        try await harness.store.setCredentials(nil, for: harness.device.id)
        try await harness.controller.connect(pairing: pairing)
        #expect(await harness.connection == .connected)
        #expect(try await harness.storedCredentials()?.pinnedCertificateSHA256 == script.controlCertificate?.sha256)
    }
}
