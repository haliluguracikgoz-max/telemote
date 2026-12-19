import Foundation
import RemoteCore
import Testing

@testable import OnboardingFeature

/// A manual entry sheet with a fake prober and a manual clock; it records how the entry ended.
@MainActor
private final class EntryHarness {
    let discovery: FakeDiscovery
    let clock: TestClock
    let entry: ManualEntryModel
    private(set) var outcomes: [ManualEntryOutcome] = []

    init(allowsLoopback: Bool = false) {
        let discovery = FakeDiscovery()
        let clock = TestClock()
        self.discovery = discovery
        self.clock = clock
        entry = ManualEntryModel(dependencies: .test(discovery, clock: clock, allowsLoopback: allowsLoopback))
        entry.onOutcome = { [weak self] outcome in
            self?.outcomes.append(outcome)
        }
    }

    /// A prober that answers only when cancelled.
    func probeNeverAnswers() {
        discovery.setProbe { _ in
            try await Task.sleep(for: .seconds(60))
            return .notFound
        }
    }

    /// Nothing answers, and the reason comes only when cancelled.
    func reasonNeverComes() {
        discovery.setExplanation { _ in
            try? await Task.sleep(for: .seconds(60))
            return .localNetworkDenied
        }
    }
}

private struct ProbeFailure: Error {}

@MainActor
@Suite("Manual address entry")
struct ManualEntryModelTests {
    @Test func rejectsTextThatIsNotAnAddress() {
        let harness = EntryHarness()
        harness.entry.text = "living room"
        let check = harness.entry.submit()
        #expect(check == nil)
        #expect(harness.entry.status == .invalid(.invalidFormat))
        #expect(harness.entry.visibleStatus == .invalid(.invalidFormat))
        #expect(harness.discovery.probedHosts.isEmpty)
    }

    @Test func rejectsAddressesOutsideTheHomeNetwork() {
        let harness = EntryHarness()
        harness.entry.text = "8.8.8.8"
        harness.entry.submit()
        #expect(harness.entry.status == .invalid(.notLocal))
        harness.entry.text = "127.0.0.1"
        harness.entry.submit()
        #expect(harness.entry.status == .invalid(.reserved))
    }

    @Test func acceptsLoopbackForMockTVsWhenAllowed() async {
        let harness = EntryHarness(allowsLoopback: true)
        harness.entry.text = "127.0.0.1"
        await harness.entry.submit()?.value
        #expect(harness.discovery.probedHosts == ["127.0.0.1"])
    }

    @Test func connectNeedsSomeText() {
        let harness = EntryHarness()
        #expect(!harness.entry.canSubmit)
        harness.entry.text = "   "
        #expect(!harness.entry.canSubmit)
        harness.entry.text = "192.168.1.20"
        #expect(harness.entry.canSubmit)
    }

    @Test func findsASupportedTVAtTheAddress() async {
        let harness = EntryHarness()
        harness.discovery.setProbe { _ in .found(Samples.samsung) }
        harness.entry.text = " 192,168,1,20 "
        let check = harness.entry.submit()
        #expect(harness.entry.status == .checking(address: "192.168.1.20"))
        #expect(harness.entry.isChecking)
        #expect(!harness.entry.canSubmit)

        await check?.value
        #expect(harness.entry.status == .found(address: "192.168.1.20"))
        #expect(harness.outcomes == [.found(Samples.samsung)])
        #expect(harness.discovery.probedHosts == ["192.168.1.20"])
        await expectEventually { harness.clock.sleeperCount == 0 }
    }

    @Test func explainsWhenTheDeviceIsNotSupported() async {
        let harness = EntryHarness()
        harness.discovery.setProbe { host in .found(Samples.tv(.fireTV, name: "Fire TV", host: host)) }
        harness.entry.text = "192.168.1.60"
        await harness.entry.submit()?.value
        #expect(harness.entry.status == .unsupported(address: "192.168.1.60", tvProtocol: .fireTV))
        #expect(harness.outcomes.isEmpty)

        harness.entry.needHelpTapped()
        let request = DiscoveryHelpRequest(reason: .deviceNotSupported, tvProtocol: .fireTV)
        #expect(harness.outcomes == [.needsHelp(request)])
        #expect(request.issue == .unsupported)
    }

    @Test func explainsATVTheAppCanNeverControl() async {
        let harness = EntryHarness()
        harness.discovery.setProbe { host in .unsupported(Samples.tv(.samsungTizen, name: "Bedroom", host: host)) }
        harness.entry.text = "192.168.1.61"
        await harness.entry.submit()?.value
        #expect(harness.entry.status == .unsupported(address: "192.168.1.61", tvProtocol: .samsungTizen))
        #expect(harness.outcomes.isEmpty)

        harness.entry.needHelpTapped()
        let request = DiscoveryHelpRequest(reason: .deviceNotSupported, tvProtocol: .samsungTizen)
        #expect(harness.outcomes == [.needsHelp(request)])
    }

    @Test func reportsWhenNothingAnswers() async {
        let harness = EntryHarness()
        harness.discovery.setProbe { _ in .notFound }
        harness.entry.text = "192.168.1.77"
        await harness.entry.submit()?.value
        #expect(harness.entry.status == .notFound(address: "192.168.1.77"))
        #expect(harness.discovery.explainedHosts == ["192.168.1.77"])

        harness.entry.needHelpTapped()
        #expect(harness.outcomes == [.needsHelp(DiscoveryHelpRequest(reason: .addressNotAnswering))])
    }

    @Test func aFailedCheckCountsAsNoAnswer() async {
        let harness = EntryHarness()
        harness.discovery.setProbe { _ in throw ProbeFailure() }
        harness.entry.text = "192.168.1.77"
        await harness.entry.submit()?.value
        #expect(harness.entry.status == .notFound(address: "192.168.1.77"))
    }

    @Test func givesUpWhenTheAddressNeverAnswers() async {
        let harness = EntryHarness()
        harness.probeNeverAnswers()
        harness.entry.text = "192.168.1.77"
        let check = harness.entry.submit()
        await expectEventually { harness.clock.sleeperCount == 1 }

        harness.clock.advance(by: .seconds(10))
        await expectEventually { harness.entry.status == .notFound(address: "192.168.1.77") }
        await check?.value
        #expect(harness.entry.status == .notFound(address: "192.168.1.77"))
        #expect(harness.outcomes.isEmpty)
    }

    @Test func ignoresASecondSubmitWhileChecking() async {
        let harness = EntryHarness()
        harness.probeNeverAnswers()
        harness.entry.text = "192.168.1.77"
        let check = harness.entry.submit()
        await expectEventually { harness.discovery.probedHosts.count == 1 }
        #expect(harness.entry.submit() == nil)

        harness.entry.cancel()
        await check?.value
        #expect(harness.discovery.probedHosts.count == 1)
    }

    @Test func cancelStopsTheCheck() async {
        let harness = EntryHarness()
        harness.probeNeverAnswers()
        harness.entry.text = "192.168.1.77"
        let check = harness.entry.submit()
        harness.entry.cancel()
        #expect(harness.entry.status == .editing)
        #expect(!harness.entry.isChecking)

        await check?.value
        #expect(harness.entry.status == .editing)
        #expect(harness.outcomes.isEmpty)
        await expectEventually { harness.clock.sleeperCount == 0 }
    }

    @Test func editingHidesAnOlderResult() async {
        let harness = EntryHarness()
        harness.discovery.setProbe { _ in .notFound }
        harness.entry.text = "192.168.1.77"
        await harness.entry.submit()?.value
        #expect(harness.entry.visibleStatus == .notFound(address: "192.168.1.77"))

        harness.entry.text = "192.168.1.78"
        #expect(harness.entry.visibleStatus == .editing)
        harness.entry.text = "192.168.1.77"
        #expect(harness.entry.visibleStatus == .notFound(address: "192.168.1.77"))
    }

    @Test func aCheckInProgressShowsWhileTyping() {
        let harness = EntryHarness()
        harness.probeNeverAnswers()
        harness.entry.text = "192.168.1.77"
        harness.entry.submit()
        harness.entry.text = "192.168.1.7"
        #expect(harness.entry.visibleStatus == .checking(address: "192.168.1.77"))
        harness.entry.cancel()
    }
}

/// When nothing answers, the model asks why before it shows the result: this device itself may be
/// what is in the way (#28).
@MainActor
@Suite("Manual address entry, this device in the way")
struct ManualEntryUnreachableTests {
    private let address = "192.168.1.77"

    @Test func saysThatIOSBlocksTheLocalNetwork() async {
        let harness = await checked(.localNetworkDenied)
        #expect(harness.entry.status == .unreachable(address: address, reason: .localNetworkDenied))
        #expect(harness.discovery.explainedHosts == [address])

        harness.entry.needHelpTapped()
        #expect(harness.outcomes == [.needsHelp(DiscoveryHelpRequest(reason: .localNetworkDenied))])
    }

    @Test func namesBothAddressesOnDifferentNetworks() async {
        let reason = UnreachableReason.otherNetwork(deviceAddress: "10.0.0.5")
        let harness = await checked(reason)
        #expect(harness.entry.status == .unreachable(address: address, reason: reason))

        harness.entry.needHelpTapped()
        #expect(harness.outcomes == [.needsHelp(DiscoveryHelpRequest(reason: .addressNotAnswering))])
    }

    @Test func saysThatThereIsNoNetwork() async {
        let harness = await checked(.noNetwork)
        #expect(harness.entry.status == .unreachable(address: address, reason: .noNetwork))

        harness.entry.needHelpTapped()
        #expect(harness.outcomes == [.needsHelp(DiscoveryHelpRequest(reason: .noNetwork))])
    }

    @Test func aFailedCheckAsksWhyToo() async {
        let harness = EntryHarness()
        harness.discovery.setProbe { _ in throw ProbeFailure() }
        harness.discovery.setExplanation { _ in .localNetworkDenied }
        harness.entry.text = address
        await harness.entry.submit()?.value
        #expect(harness.entry.status == .unreachable(address: address, reason: .localNetworkDenied))
    }

    @Test func anAnswerNeedsNoReason() async {
        let harness = EntryHarness()
        harness.discovery.setProbe { _ in .found(Samples.samsung) }
        harness.discovery.setExplanation { _ in .localNetworkDenied }
        harness.entry.text = address
        await harness.entry.submit()?.value
        #expect(harness.entry.status == .found(address: address))
        #expect(harness.discovery.explainedHosts.isEmpty)
    }

    @Test func keepsCheckingWhileItAsksWhyAndCanBeCancelled() async {
        let harness = EntryHarness()
        harness.reasonNeverComes()
        harness.entry.text = address
        let check = harness.entry.submit()
        await expectEventually { harness.discovery.explainedHosts.count == 1 }
        #expect(harness.entry.status == .checking(address: address))

        harness.entry.cancel()
        #expect(harness.entry.status == .editing)
        await check?.value
        #expect(harness.entry.status == .editing)
        await expectEventually { harness.clock.sleeperCount == 0 }
    }

    @Test func theCheckTimeoutCoversTheReasonToo() async {
        let harness = EntryHarness()
        harness.reasonNeverComes()
        harness.entry.text = address
        let check = harness.entry.submit()
        await expectEventually { harness.discovery.explainedHosts.count == 1 && harness.clock.sleeperCount == 1 }

        harness.clock.advance(by: .seconds(10))
        await expectEventually { harness.entry.status == .notFound(address: address) }
        await check?.value
        #expect(harness.entry.status == .notFound(address: address))
    }

    @Test func anEditedAddressIsNotCheckedOnItsOwn() async {
        let harness = await checked(.localNetworkDenied)
        harness.entry.text = "192.168.1.78"
        harness.entry.appBecameActive()
        #expect(!harness.entry.isChecking)
        #expect(harness.discovery.probedHosts == [address])
    }

    /// An entry whose check of `address` found nothing, because of `reason`.
    private func checked(_ reason: UnreachableReason) async -> EntryHarness {
        let harness = EntryHarness()
        harness.discovery.setExplanation { _ in reason }
        harness.entry.text = address
        await harness.entry.submit()?.value
        return harness
    }
}

/// The typed address is that of a TV that announces itself but does not respond: the advice is to
/// restart it, not to check the address or whether the TV is on (#28).
@MainActor
@Suite("Manual address entry, a TV that does not respond")
struct ManualEntryUnresponsiveTests {
    private let tv = Samples.unresponsiveSamsung
    private var explained: ManualEntryModel.Status { .notResponding(address: tv.host, tv: tv) }

    @Test func saysThatTheTVDoesNotRespond() async {
        let harness = EntryHarness()
        harness.entry.unresponsiveTVs = [tv]
        harness.entry.text = tv.host
        await harness.entry.submit()?.value
        #expect(harness.entry.status == explained)
        #expect(harness.entry.visibleStatus == explained)

        harness.entry.needHelpTapped()
        #expect(harness.outcomes == [.needsHelp(DiscoveryHelpRequest(tv))])
    }

    @Test func explainsAnEarlierResultOnceTheTVIsReported() async {
        let harness = EntryHarness()
        harness.entry.text = tv.host
        await harness.entry.submit()?.value
        #expect(harness.entry.status == .notFound(address: tv.host))

        harness.entry.unresponsiveTVs = [tv]
        #expect(harness.entry.status == explained)
        // The steps stay once the TV restarted or the list forgot it: trying again is up to the user.
        harness.entry.unresponsiveTVs = []
        #expect(harness.entry.status == explained)
    }

    @Test func aTimeoutIsExplainedToo() async {
        let harness = EntryHarness()
        harness.probeNeverAnswers()
        harness.entry.unresponsiveTVs = [tv]
        harness.entry.text = tv.host
        let check = harness.entry.submit()
        await expectEventually { harness.clock.sleeperCount == 1 }
        harness.clock.advance(by: .seconds(10))
        await expectEventually { harness.entry.status == explained }
        await check?.value
        #expect(harness.entry.status == explained)
    }

    @Test func anotherAddressIsNotExplainedByIt() async {
        let harness = EntryHarness()
        harness.entry.unresponsiveTVs = [tv]
        harness.entry.text = "192.168.1.77"
        await harness.entry.submit()?.value
        #expect(harness.entry.status == .notFound(address: "192.168.1.77"))
    }

    @Test func whatIsWrongWithThisDeviceComesFirst() async {
        let harness = EntryHarness()
        harness.discovery.setExplanation { _ in .localNetworkDenied }
        harness.entry.text = tv.host
        await harness.entry.submit()?.value
        let blocked = ManualEntryModel.Status.unreachable(address: tv.host, reason: .localNetworkDenied)
        #expect(harness.entry.status == blocked)
        harness.entry.unresponsiveTVs = [tv]
        #expect(harness.entry.status == blocked)
    }

    @Test func tryingAgainAfterTheRestartFindsTheTV() async {
        let harness = EntryHarness()
        harness.entry.unresponsiveTVs = [tv]
        harness.entry.text = tv.host
        await harness.entry.submit()?.value
        #expect(harness.entry.status == explained)

        // The steps stay when the app comes back: the TV may still be restarting.
        harness.entry.appBecameActive()
        #expect(harness.entry.status == explained)

        harness.discovery.setProbe { _ in .found(Samples.samsung) }
        await harness.entry.submit()?.value
        #expect(harness.entry.status == .found(address: tv.host))
        #expect(harness.outcomes == [.found(Samples.samsung)])
    }
}
