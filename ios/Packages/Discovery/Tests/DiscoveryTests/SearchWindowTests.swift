import Foundation
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// The active search (issue #28): `isSearching` for `searchDuration` of running time; searches and
/// sweeps on their schedules, dense at first, then at a calm pace.
@Suite("Search window")
struct SearchWindowTests {
    /// A /28: 13 hosts besides the phone.
    private static var smallNetwork: TestInterfaces {
        TestInterfaces([NetworkInterface(name: "en0", address: "192.168.1.10", netmask: "255.255.255.240")])
    }

    /// Search rounds start on the schedule, then every interval (a minute here); each round
    /// searches the saved TV twice.
    @Test func searchRoundsFollowTheScheduleThenTheInterval() async throws {
        var network = TestNetwork()
        network.interfaces = Self.smallNetwork
        var configuration = DiscoveryService.Configuration.fast
        configuration.searchSchedule = [.zero, .milliseconds(200), .milliseconds(500), .milliseconds(900)]
        let saved = TVDevice(tvProtocol: .rokuECP, name: "Den", host: "192.168.1.9")
        let recorder = SnapshotRecorder(network.service(configuration).discover(knownDevices: [saved]))
        defer { recorder.stop() }

        let channel = network.channel
        let searches = {
            channel.sent.count(where: { $0.host == saved.host && $0.text.contains("\r\nST: roku:ecp\r\n") })
        }
        #expect(await eventually { searches() == 8 })
        try await Task.sleep(for: .milliseconds(800))
        #expect(searches() == 8)
    }

    /// A sweep never starts sooner after the last one ended than that one took, whatever the
    /// schedule says: on a large subnet sweeping takes at most half the time.
    @Test func aSweepRestsAtLeastAsLongAsTheLastOneTook() {
        let start = ContinuousClock.now
        // A short sweep keeps the schedule.
        let short = ScanSession.nextSweepStart(started: start, ended: start + .seconds(5), gap: .seconds(20))
        #expect(short == start + .seconds(20))
        // A 40 s sweep rests 40 s.
        let long = ScanSession.nextSweepStart(started: start, ended: start + .seconds(40), gap: .seconds(20))
        #expect(long == start + .seconds(80))
        // The 90 s pace holds for it.
        let paced = ScanSession.nextSweepStart(started: start, ended: start + .seconds(40), gap: .seconds(90))
        #expect(paced == start + .seconds(90))
    }

    @Test func schedulesGiveTheirGapsThenTheInterval() {
        let schedule: [Duration] = [.zero, .seconds(20), .seconds(45), .seconds(90)]
        let gaps = (0...5).map { ScanSession.gap(before: $0, in: schedule, then: .seconds(90)) }
        #expect(gaps == [.zero, .seconds(20), .seconds(25), .seconds(45), .seconds(90), .seconds(90)])
        #expect(ScanSession.gap(before: 1, in: [], then: .seconds(45)) == .seconds(45))
        #expect(ScanSession.gap(before: 1, in: [.zero], then: .zero) == .milliseconds(10))
    }

    /// The window is long enough here that a busy test pool (all suites start at once) cannot
    /// hide its start.
    @Test func isSearchingForTheWholeWindow() async throws {
        var configuration = DiscoveryService.Configuration.fast
        configuration.searchDuration = .seconds(4)
        let clock = ContinuousClock()
        let started = clock.now
        let recorder = SnapshotRecorder(TestNetwork().service(configuration).discover())
        defer { recorder.stop() }

        let first = try #require(await recorder.wait { _ in true })
        #expect(first.isSearching)
        #expect(await recorder.wait { !$0.isSearching } != nil)
        #expect(clock.now - started >= .seconds(4))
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
