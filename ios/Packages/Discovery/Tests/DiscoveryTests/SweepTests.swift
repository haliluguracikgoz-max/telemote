import Foundation
import RemoteCore
import Synchronization
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// The subnet sweep (issue #28). A TV that answers no search and no mDNS question, like a 2023
/// Samsung CU7100 (samsung.md §14.1), is found by its address alone: the sweep must reach it soon,
/// wherever its address is and whatever else was found, without asking for many addresses at once.
@Suite("Subnet sweep")
struct SweepTests {
    /// How long a TV may take to be listed here, on a busy test machine. Whatever these tests rule
    /// out takes longer.
    private static let limit: Duration = .seconds(20)

    // MARK: - Always

    /// One TV answers the multicast search, the other one only a request to its own address.
    /// Build 10 ran no sweep in this home.
    @Test func aSecondTVThatAnswersNoSearchIsFoundToo() async throws {
        let rokuHost = DiscoveryServiceTests.rokuHost
        var network = try Self.network(with: .samsung, at: "192.168.1.42")
        let samsung = network.http
        let roku = try rokuHTTP(host: rokuHost)
        network.http = FakeHTTPClient { request in
            let tv = request.url.host == rokuHost ? roku : samsung
            return try await tv.send(request)
        }
        network.channel = try DiscoveryServiceTests.rokuChannel(answering: SSDP.multicastAddress)
        var configuration = DiscoveryService.Configuration.fast
        // The sweep starts once the search has found its TV.
        configuration.sweepDelay = .seconds(1)
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        #expect(await recorder.wait { $0.isMulticastActive && !$0.devices.isEmpty } != nil)
        let both = await recorder.wait(timeout: Self.limit) { $0.devices.count == 2 }
        #expect(both != nil)
    }

    /// One look finds a TV of any brand, whether it refuses or drops what it does not expect. The TV
    /// has the first address here, and the sweep asks nobody else within a minute.
    @Test(arguments: ProbeBrand.allCases, [false, true])
    func oneLookFindsATV(_ brand: ProbeBrand, dropsOtherConnections: Bool) async throws {
        let tvHost = "192.168.1.1"
        let network = try Self.network(with: brand, at: tvHost, dropsOtherConnections: dropsOtherConnections)
        let recorder = SnapshotRecorder(network.service(Self.oneHostAMinute).discover())
        defer { recorder.stop() }

        let found = await recorder.wait(timeout: Self.limit) { !$0.devices.isEmpty }
        #expect(found?.devices.map(\.host) == [tvHost])
        #expect(found?.results.first?.sources == [.unicastProbe])
    }

    /// A TV that is starting up refuses connections until its service runs. The sweep leaves it alone
    /// for `reprobeInterval`, then asks it again.
    @Test func aTVThatIsStartingUpIsAskedAgain() async throws {
        let tvHost = "192.168.1.20"
        let isRunning = TestFlag()
        let json = try BrandAnswers.samsungJSON()
        var network = TestNetwork()
        network.interfaces = .small
        network.http = FakeHTTPClient { request in
            guard request.url.host == tvHost else { throw TransportError.connectionFailed }
            guard isRunning.isSet, request.url.port == 8001 else { throw TransportError.connectionRefused }
            return HTTPResponse(status: 200, body: json)
        }
        network.streams = FakeStreamConnector { request in
            guard request.host == tvHost else { throw TransportError.connectionFailed }
            guard isRunning.isSet, request.port == 8001 else { throw TransportError.connectionRefused }
            return FakeStreamConnection()
        }
        var configuration = DiscoveryService.Configuration.fast
        configuration.reprobeInterval = .milliseconds(200)
        configuration.sweepSchedule = [.zero, .seconds(1)]
        configuration.resweepInterval = .seconds(1)
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        #expect(await recorder.wait { $0.access == .granted } != nil)
        isRunning.set()
        let found = await recorder.wait(timeout: Self.limit) { !$0.devices.isEmpty }
        #expect(found?.devices.map(\.host) == [tvHost])
    }

    // MARK: - Starting over

    /// A network that appears while the old one is swept does not wait for that sweep to end.
    @Test func aNewNetworkCutsTheRunningSweepShort() async throws {
        let interfaces = TestInterfaces()
        var network = try Self.network(with: .samsung, at: "10.0.0.1")
        network.interfaces = interfaces
        let recorder = SnapshotRecorder(network.service(Self.oneHostAMinute).discover())
        defer { recorder.stop() }

        let streams = network.streams
        #expect(await eventually { streams.requests.count == 4 })
        interfaces.set([NetworkInterface(name: "en0", address: "10.0.0.2", netmask: "255.255.255.0")])
        let found = await recorder.wait(timeout: Self.limit) { !$0.devices.isEmpty }
        #expect(found?.devices.map(\.host) == ["10.0.0.1"])
    }

    /// Nor does the sweep that the first answer after iOS's prompt asks for.
    @Test func theFirstAnswerAfterThePromptCutsTheRunningSweepShort() async throws {
        let prompt = TestFlag()
        let bonjour = ScriptedBonjourBrowser()
        var network = try Self.network(with: .samsung, at: "192.168.1.1") { prompt.isSet }
        network.bonjour = bonjour
        var configuration = Self.oneHostAMinute
        configuration.sweepHostInterval = .milliseconds(500)
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        // The TV was asked first, in vain. Its next turn comes after 64 others, half a minute later.
        let streams = network.streams
        #expect(await eventually { streams.requests.count > 4 && bonjour.isBrowsing })
        prompt.set()
        bonjour.report(.found(FreshInstallTests.appleTV))
        let found = await recorder.wait(timeout: Self.limit) { !$0.devices.isEmpty }
        #expect(found?.devices.map(\.host) == ["192.168.1.1"])
    }

    /// When nothing is blocked, everything gets out, also what nobody answers. So the first answer
    /// starts neither the search nor the sweep over.
    @Test func theFirstAnswerRepeatsNothingThatGotOut() async throws {
        var network = try Self.network(with: .samsung, at: "192.168.1.9")
        network.interfaces = .small
        var configuration = DiscoveryService.Configuration.fast
        // Only a second sweep could ask a host again within the test.
        configuration.sweepRepeatInterval = .seconds(60)
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        let found = await recorder.wait(timeout: Self.limit) { !$0.devices.isEmpty }
        #expect(found?.access == .granted)
        let streams = network.streams
        #expect(await eventually { streams.requests.count == 29 * 4 })
        try await Task.sleep(for: .milliseconds(500))
        #expect(streams.requests.count == 29 * 4)
        #expect(network.channel.sent.count == 2 * SSDP.SearchTarget.all.count)
    }

    // MARK: - Pace

    /// Each address that the phone does not know yet costs a broadcast, however many connections go
    /// there. So the sweep asks one host after the other, every brand at once, and nobody again soon.
    /// The silence of one host does not hold up the next one.
    @Test func hostsAreAskedOneAfterTheOther() async throws {
        let interval: Duration = .milliseconds(20)
        let log = FirstRequests()
        var network = TestNetwork()
        network.interfaces = .small
        network.streams = FakeStreamConnector { request in
            log.note(request.host)
            try await Task.sleep(for: request.connectTimeout)
            throw TransportError.timedOut
        }
        var configuration = DiscoveryService.Configuration.fast
        configuration.sweepHostInterval = interval
        configuration.sweepRepeatInterval = .seconds(60)
        configuration.sweepConnectTimeout = .seconds(30)
        let started = ContinuousClock.now
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        let streams = network.streams
        #expect(await eventually { streams.requests.count == 29 * 4 })
        for (place, time) in log.times.enumerated() {
            #expect(time - started >= interval * place)
        }
        try await Task.sleep(for: .milliseconds(300))
        let requests = streams.requests
        #expect(requests.count == 29 * 4)
        let ports = Dictionary(grouping: requests, by: \.host).mapValues { Set($0.map(\.port)) }
        #expect(ports.count == 29)
        #expect(ports.values.allSatisfy { $0 == [8001, 3001, 8060, 6466] })
    }

    /// A request that went out late does not delay the next one, but a long delay never ends in a
    /// burst: how late (in milliseconds) a request was, and how long after its time the next one comes.
    @Test(arguments: [(0, 60), (10, 60), (30, 60), (40, 70), (5_000, 5_030)])
    func requestsNeverBunchUp(_ lateness: Int, next: Int) {
        let due = ContinuousClock.now
        let sent = due + .milliseconds(lateness)
        let following = ScanSession.nextRequest(after: due, sentAt: sent, interval: .milliseconds(60))
        #expect(following == due + .milliseconds(next))
    }

    /// The app's own numbers (README, "Timings" and "Load").
    @Test func theDefaultsSpareTheRouterAndReachATVInTime() {
        let configuration = DiscoveryService.Configuration()
        let interval = configuration.sweepHostInterval
        let brands = ProbeBrand.allCases.count
        // The router hands the requests on faster than they come.
        #expect(interval * HomeRouter.Rules().broadcastsPerSecond > .seconds(1))
        // The likely addresses have their turn within 5 s, all those of a /24 within 21 s.
        #expect(configuration.sweepDelay + interval * SweepPlan.likelyCount <= .seconds(5))
        #expect(configuration.sweepDelay + interval * (253 + SweepPlan.likelyCount) <= .seconds(21))
        // After 1 s TCP sends another packet, and that costs another broadcast. Timers may run 10% late.
        #expect(configuration.sweepConnectTimeout * 11 / 10 < .seconds(1))
        // iOS holds back 1,024 packets for addresses without an answer, each for up to 14 s.
        #expect(interval * 1_024 > Duration.seconds(14) * brands)
        // iOS lets an app have 256 files and sockets open.
        #expect(configuration.sweepConcurrency * brands <= 128)
        #expect(configuration.maximumConcurrentJobs * brands <= 64)
        // Silent hosts never make the sweep wait: a connection ends 200 ms after its timeout at the latest.
        let longestLook = configuration.sweepConnectTimeout + .milliseconds(200)
        #expect(longestLook < interval * configuration.sweepConcurrency)
        // The second pass asks most of the hosts again that refused in the first one.
        #expect(configuration.reprobeInterval < interval * 253)
    }

    // MARK: - Load

    /// Without a pace, the number of hosts at once is the only limit. Each connection here ends long
    /// before its deadline, so it makes room itself.
    @Test func aSweepHoldsAtMost128Connections() async {
        let connections = ConnectionCounter()
        var network = TestNetwork()
        network.streams = FakeStreamConnector { _ in
            connections.open()
            try? await Task.sleep(for: .milliseconds(30))
            connections.close()
            throw TransportError.timedOut
        }
        var configuration = DiscoveryService.Configuration.fast
        configuration.sweepHostInterval = .zero
        configuration.sweepConnectTimeout = .seconds(5)
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        let streams = network.streams
        #expect(await eventually(timeout: Self.limit) { streams.requests.count >= 253 * 4 })
        #expect(connections.peak <= 128)
    }

    /// The sweep has its own connections: it never holds back a TV that a strategy points at. This
    /// one is on another subnet, so only the hint leads to it.
    @Test func aHintIsFollowedWhileTheSweepHoldsAllItsConnections() async throws {
        let tvHost = "192.168.2.20"
        let airPlay = try FreshInstallTests.samsungAirPlay()
        let bonjour = ScriptedBonjourBrowser(addresses: [airPlay.name: [tvHost]])
        var network = try Self.network(with: .samsung, at: tvHost)
        network.bonjour = bonjour
        var configuration = DiscoveryService.Configuration.fast
        configuration.sweepConnectTimeout = .seconds(60)
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        let streams = network.streams
        let connections = configuration.sweepConcurrency * ProbeBrand.allCases.count
        #expect(await eventually { streams.requests.count == connections && bonjour.isBrowsing })
        bonjour.report(.found(airPlay))
        let found = await recorder.wait(timeout: Self.limit) { !$0.devices.isEmpty }
        #expect(found?.devices.map(\.host) == [tvHost])
    }

    // MARK: - Networks

    /// The first host is asked at once, the second one a minute later, and answers may take their time.
    private static var oneHostAMinute: DiscoveryService.Configuration {
        var configuration = DiscoveryService.Configuration.fast
        configuration.sweepHostInterval = .seconds(60)
        configuration.sweepConnectTimeout = .seconds(30)
        configuration.targetedProbeTimeout = .seconds(30)
        return configuration
    }

    /// A network with the multicast entitlement and one TV, at `tvHost`. It answers on its brand's
    /// port, and refuses every other port at once unless it drops them. No other address answers
    /// anything. While `isOpen()` does not hold, every connection fails at once, as under iOS's prompt.
    private static func network(
        with brand: ProbeBrand,
        at tvHost: String,
        dropsOtherConnections: Bool = false,
        isOpen: @escaping @Sendable () -> Bool = { true }
    ) throws -> TestNetwork {
        let samsungInfo = try BrandAnswers.samsungJSON()
        let rokuInfo = try Fixtures.data(FixtureFiles.rokuBody("bodies/device-info-tv.xml"))
        let lgConnection = try BrandAnswers.lgConnection()
        let tvPort = ProbePorts.standard.first(of: brand)
        // Returns when the TV accepts the connection.
        let connect: @Sendable (String?, Int?, Duration) async throws -> Void = { host, port, timeout in
            guard isOpen() else { throw TransportError.connectionFailed }
            if host == tvHost {
                if port == tvPort { return }
                if !dropsOtherConnections { throw TransportError.connectionRefused }
            }
            try await Task.sleep(for: timeout)
            throw TransportError.timedOut
        }
        var network = TestNetwork()
        network.isMulticastEntitled = true
        network.http = FakeHTTPClient { request in
            try await connect(request.url.host, request.url.port, request.timeout)
            return HTTPResponse(status: 200, body: brand == .roku ? rokuInfo : samsungInfo)
        }
        network.webSockets = FakeWebSocketConnector { request in
            try await connect(request.url.host, request.url.port, request.connectTimeout)
            return lgConnection
        }
        network.streams = FakeStreamConnector { request in
            try await connect(request.host, Int(request.port), request.connectTimeout)
            return FakeStreamConnection()
        }
        return network
    }
}

/// When each host was asked first.
private final class FirstRequests: Sendable {
    private let first = Mutex<[String: ContinuousClock.Instant]>([:])

    /// The earliest first.
    var times: [ContinuousClock.Instant] {
        first.withLock { $0.values.sorted() }
    }

    func note(_ host: String) {
        let now = ContinuousClock.now
        first.withLock { $0[host] = $0[host] ?? now }
    }
}

/// Counts the connections that are open at once.
private final class ConnectionCounter: Sendable {
    private struct Counts {
        var open = 0
        var peak = 0
    }

    private let counts = Mutex(Counts())

    var peak: Int {
        counts.withLock { $0.peak }
    }

    func open() {
        counts.withLock { counts in
            counts.open += 1
            counts.peak = max(counts.peak, counts.open)
        }
    }

    func close() {
        counts.withLock { $0.open -= 1 }
    }
}
