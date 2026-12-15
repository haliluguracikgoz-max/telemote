import Foundation
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// The active search (issue #28): searches and sweeps often at first and less often later, for
/// `searchDuration` of running time, then the background pace.
@Suite("Search window")
struct SearchWindowTests {
    /// Each round searches every host twice; rounds come often during the window and stop at the
    /// background pace after it.
    @Test func searchesOftenDuringTheWindowThenAtTheBackgroundPace() async throws {
        var network = TestNetwork()
        // A /28: 13 hosts besides the phone.
        network.interfaces = TestInterfaces([
            NetworkInterface(name: "en0", address: "192.168.1.10", netmask: "255.255.255.240")
        ])
        var configuration = DiscoveryService.Configuration.fast
        configuration.searchDuration = .milliseconds(1500)
        configuration.firstRoundInterval = .milliseconds(100)
        configuration.longestRoundInterval = .milliseconds(400)
        let clock = ContinuousClock()
        let started = clock.now
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        let channel = network.channel
        let searchesToOneHost = {
            channel.sent.count(where: { $0.host == "192.168.1.9" && $0.text.contains("\r\nST: roku:ecp\r\n") })
        }
        #expect(await eventually { searchesToOneHost() >= 6 })
        let settled = try #require(await recorder.wait { !$0.isSearching })
        #expect(!settled.isSearching)
        #expect(clock.now - started >= .milliseconds(1400))
        // The pause that started inside the window ends; then nothing for the background minute.
        try await Task.sleep(for: .milliseconds(1500))
        let sentAfterTheWindow = channel.sent.count
        try await Task.sleep(for: .milliseconds(600))
        #expect(channel.sent.count == sentAfterTheWindow)
        #expect(searchesToOneHost().isMultiple(of: 2))
    }

    @Test func isSearchingForTheWholeWindow() async throws {
        var configuration = DiscoveryService.Configuration.fast
        configuration.searchDuration = .seconds(1)
        let clock = ContinuousClock()
        let started = clock.now
        let recorder = SnapshotRecorder(TestNetwork().service(configuration).discover())
        defer { recorder.stop() }

        let first = try #require(await recorder.wait { _ in true })
        #expect(first.isSearching)
        try await Task.sleep(for: .milliseconds(500))
        #expect(await recorder.wait(timeout: .milliseconds(100)) { $0.isSearching } != nil)
        #expect(await recorder.wait { !$0.isSearching } != nil)
        #expect(clock.now - started >= .milliseconds(950))
    }

    // MARK: - Running time

    @Test func runningTimeLeavesOutSuspensions() {
        let start = ContinuousClock.now
        var time = RunningTime(startingAt: start, longestGap: .seconds(5))
        let wasSuspended = time.tick(at: start + .seconds(2))
        #expect(!wasSuspended)
        #expect(time.elapsed(at: start + .seconds(3)) == .seconds(3))
        // 60 s suspended in the background: only the longest gap counts.
        let wasSuspendedLong = time.tick(at: start + .seconds(62))
        #expect(wasSuspendedLong)
        #expect(time.elapsed(at: start + .seconds(62)) == .seconds(7))
        #expect(time.elapsed(at: start + .seconds(63)) == .seconds(8))
        #expect(time.elapsed(at: start + .seconds(100)) == .seconds(12))
    }

    // MARK: - Probe ledger

    private static let host = "192.168.1.20"

    @Test func aProbeWithoutAnAnswerHoldsNothingBack() throws {
        let now = ContinuousClock.now
        var ledger = ProbeLedger(reprobeInterval: .seconds(60))
        let sweep = try #require(ledger.sweepTicket(for: Self.host, at: now))
        #expect(sweep.brands == ProbeBrand.everyBrand)
        #expect(!sweep.isTargeted)
        ledger.finish(sweep, answered: [], at: now)
        #expect(ledger.sweepTicket(for: Self.host, at: now + .seconds(1))?.brands == ProbeBrand.everyBrand)
        let targeted = ledger.targetedTicket(for: Self.host, brands: [.samsung], at: now + .seconds(1))
        #expect(targeted?.brands == [.samsung])
    }

    @Test func anAnswerHoldsBackTheSweepButNotATargetedProbe() throws {
        let now = ContinuousClock.now
        var ledger = ProbeLedger(reprobeInterval: .seconds(60))
        let sweep = try #require(ledger.sweepTicket(for: Self.host, at: now))
        ledger.finish(sweep, answered: [.samsung, .roku], at: now)
        #expect(ledger.sweepTicket(for: Self.host, at: now + .seconds(59))?.brands == [.lg, .androidTV])
        #expect(ledger.sweepTicket(for: Self.host, at: now + .seconds(60))?.brands == ProbeBrand.everyBrand)
        let targeted = ledger.targetedTicket(for: Self.host, brands: [.samsung], at: now + .seconds(1))
        #expect(targeted?.brands == [.samsung] && targeted?.isTargeted == true)
    }

    @Test func aTargetedProbeRunsOnceAtATime() throws {
        let now = ContinuousClock.now
        var ledger = ProbeLedger(reprobeInterval: .seconds(60))
        // A mutating call cannot sit inside #require: the macro calls it on an immutable copy.
        let issued = ledger.targetedTicket(for: Self.host, brands: [.samsung], at: now)
        let first = try #require(issued)
        let whileRunning = ledger.targetedTicket(for: Self.host, brands: [.samsung], at: now)
        #expect(whileRunning == nil)
        #expect(ledger.sweepTicket(for: Self.host, at: now)?.brands == [.lg, .roku, .androidTV])
        ledger.finish(first, answered: [.samsung], at: now)
        let tooSoon = ledger.targetedTicket(for: Self.host, brands: [.samsung], at: now + .seconds(59))
        #expect(tooSoon == nil)
        let later = ledger.targetedTicket(for: Self.host, brands: [.samsung], at: now + .seconds(60))
        #expect(later != nil)
    }

    @Test func aNewNetworkForgetsEverything() throws {
        let now = ContinuousClock.now
        var ledger = ProbeLedger(reprobeInterval: .seconds(60))
        let issued = ledger.targetedTicket(for: Self.host, brands: [.samsung], at: now)
        let ticket = try #require(issued)
        ledger.forget()
        // A probe from the old network records nothing.
        ledger.finish(ticket, answered: [.samsung], at: now)
        #expect(ledger.sweepTicket(for: Self.host, at: now)?.brands == ProbeBrand.everyBrand)
        let again = ledger.targetedTicket(for: Self.host, brands: [.samsung], at: now)
        #expect(again != nil)
    }
}
