import Foundation
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// The subnet sweep (issue #28). A TV that answers no search and no mDNS question, like a 2023
/// Samsung CU7100 (samsung.md §14.1), is found by its address alone: the sweep must reach it soon,
/// wherever its address is and whatever else was found.
@Suite("Subnet sweep")
struct SweepTests {
    /// How long a TV that answers only unicast HTTP may take to be listed on a /24.
    private static let limit: Duration = .seconds(5)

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

    /// A network that appears while the old one is swept does not wait for that sweep to end.
    @Test func aNewNetworkCutsTheRunningSweepShort() async throws {
        let interfaces = TestInterfaces()
        var network = try Self.network(with: .samsung, at: "10.0.0.7")
        network.interfaces = interfaces
        var configuration = DiscoveryService.Configuration.fast
        configuration.quickConnectTimeout = .seconds(60)
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        let streams = network.streams
        let slots = configuration.quickSweepConcurrency
        #expect(await eventually { streams.requests.count == slots })
        interfaces.set([NetworkInterface(name: "en0", address: "10.0.0.2", netmask: "255.255.255.0")])
        let found = await recorder.wait(timeout: Self.limit) { !$0.devices.isEmpty }
        #expect(found?.devices.map(\.host) == ["10.0.0.7"])
    }

    /// Nor does the sweep that the first answer after iOS's prompt asks for.
    @Test func theFirstAnswerAfterThePromptCutsTheRunningSweepShort() async throws {
        let prompt = TestFlag()
        let bonjour = ScriptedBonjourBrowser()
        var network = try Self.network(with: .samsung, at: "192.168.1.20") { prompt.isSet }
        network.bonjour = bonjour
        var configuration = DiscoveryService.Configuration.fast
        configuration.quickConnectTimeout = .milliseconds(50)
        configuration.probeTimeout = .seconds(60)
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        // The patient pass waits for the TV's address, which still fails.
        let http = network.http
        #expect(await eventually { http.requests.contains { $0.url.host == "192.168.1.20" } && bonjour.isBrowsing })
        prompt.set()
        bonjour.report(.found(FreshInstallTests.appleTV))
        let found = await recorder.wait(timeout: Self.limit) { !$0.devices.isEmpty }
        #expect(found?.devices.map(\.host) == ["192.168.1.20"])
    }

    // MARK: - Soon

    /// The app's own timings. Every other host of the /24 stays silent until its probe times out.
    @Test(arguments: [64, 253])
    func aTVIsListedInTimeWhereverItsAddressIs(_ position: Int) async throws {
        let hosts = SubnetPlanner.sweepHosts(around: TestInterfaces.homeWiFi)
        try #require(hosts.count == 253)
        let tvHost = hosts[position - 1]
        let network = try Self.network(with: .samsung, at: tvHost)
        let recorder = SnapshotRecorder(network.service(DiscoveryService.Configuration()).discover())
        defer { recorder.stop() }

        let found = await recorder.wait(timeout: Self.limit) { !$0.devices.isEmpty }
        #expect(found?.devices.map(\.host) == [tvHost])
    }

    /// Only the first wave can run here: silent hosts hold their connections for a minute. A TV that
    /// refuses the first brand's port exists, so its own port is tried at once.
    @Test(arguments: ProbeBrand.allCases)
    func aTVThatRefusesClosedPortsIsFoundInTheFirstWave(_ brand: ProbeBrand) async throws {
        let network = try Self.network(with: brand, at: "192.168.1.60")
        var configuration = DiscoveryService.Configuration.fast
        configuration.quickConnectTimeout = .seconds(60)
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        let found = await recorder.wait(timeout: Self.limit) { !$0.devices.isEmpty }
        #expect(found?.devices.map(\.host) == ["192.168.1.60"])
        #expect(found?.results.first?.sources == [.unicastProbe])
    }

    /// A TV may also drop what it does not expect. The quick pass still tries each brand's port on
    /// every host: the last one of the /24 here, while the patient pass would take minutes.
    @Test(arguments: ProbeBrand.allCases)
    func aTVThatDropsOtherConnectionsIsFoundByTheQuickPass(_ brand: ProbeBrand) async throws {
        let tvHost = "192.168.1.254"
        let network = try Self.network(with: brand, at: tvHost, dropsOtherConnections: true)
        var configuration = DiscoveryService.Configuration.fast
        configuration.quickConnectTimeout = .milliseconds(50)
        configuration.probeTimeout = .seconds(60)
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        let found = await recorder.wait(timeout: Self.limit) { !$0.devices.isEmpty }
        #expect(found?.devices.map(\.host) == [tvHost])
    }

    @Test func theDefaultsCoverASubnetInTimeAndLeaveConnectionsForTheApp() {
        let configuration = DiscoveryService.Configuration()
        let waves = ProbeBrand.sweepWaves
        #expect(waves.compactMap(\.first) == ProbeBrand.allCases)
        #expect(waves.allSatisfy { Set($0) == ProbeBrand.everyBrand && $0.count == waves.count })

        let quickBatches = Self.batches(of: configuration.quickSweepConcurrency)
        let quickPass = configuration.quickConnectTimeout * (quickBatches * waves.count)
        #expect(configuration.sweepDelay + quickPass <= Self.limit)
        // iOS lets an app have 256 files and sockets open.
        #expect(configuration.quickSweepConcurrency <= 128)
        #expect(configuration.sweepConcurrency * waves.count <= 128)
        #expect(configuration.maximumConcurrentJobs * waves.count <= 64)

        // One sweep asks nobody twice, and the next one asks everybody again. Sweeps rest as long
        // as they took, and a silent host holds its slot 200 ms longer than its probe may take.
        let patientProbe = configuration.probeTimeout + .milliseconds(200)
        let sweep = quickPass + patientProbe * Self.batches(of: configuration.sweepConcurrency)
        #expect(configuration.reprobeInterval > sweep)
        #expect(configuration.reprobeInterval < sweep * 2)
    }

    /// A TV that is starting up refuses connections until its service runs: the next sweep asks it
    /// again.
    @Test func aTVThatIsStartingUpIsFoundByTheNextSweep() async throws {
        let tvHost = "192.168.1.60"
        let isRunning = TestFlag()
        let json = try BrandAnswers.samsungJSON()
        var network = TestNetwork()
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

    // MARK: - Load

    /// Each connection here ends long before its deadline, so it frees its slot itself.
    @Test func aSweepHoldsAtMost128Connections() async {
        let connections = ConcurrencyCounter()
        let hold: @Sendable () async -> TransportError = {
            connections.start(0)
            try? await Task.sleep(for: .milliseconds(30))
            connections.finish()
            return .timedOut
        }
        var network = TestNetwork()
        network.http = FakeHTTPClient { _ in throw await hold() }
        network.webSockets = FakeWebSocketConnector { _ in throw await hold() }
        network.streams = FakeStreamConnector { _ in throw await hold() }
        var configuration = DiscoveryService.Configuration.fast
        configuration.quickConnectTimeout = .seconds(5)
        configuration.probeTimeout = .seconds(5)
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        // The quick pass tries four ports on each host; the patient pass sends two requests there.
        let (http, streams) = (network.http, network.streams)
        #expect(await eventually(timeout: .seconds(20)) { http.requests.count == 2 * 253 })
        #expect(streams.requests.count >= 4 * 253)
        #expect(connections.counts.peak <= 128)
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
        configuration.quickConnectTimeout = .seconds(60)
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        let streams = network.streams
        let slots = configuration.quickSweepConcurrency
        #expect(await eventually { streams.requests.count == slots && bonjour.isBrowsing })
        bonjour.report(.found(airPlay))
        let found = await recorder.wait(timeout: Self.limit) { !$0.devices.isEmpty }
        #expect(found?.devices.map(\.host) == [tvHost])
    }

    // MARK: - Networks

    /// How many batches of `size` hosts make up a /24.
    private static func batches(of size: Int) -> Int {
        (253 + size - 1) / size
    }

    /// A network with the multicast entitlement and one TV, at `tvHost` while `isOn()` holds. It
    /// answers on its brand's port, and refuses every other port at once unless it drops them. No
    /// other address answers anything.
    private static func network(
        with brand: ProbeBrand,
        at tvHost: String,
        dropsOtherConnections: Bool = false,
        isOn: @escaping @Sendable () -> Bool = { true }
    ) throws -> TestNetwork {
        let samsungInfo = try BrandAnswers.samsungJSON()
        let rokuInfo = try Fixtures.data(FixtureFiles.rokuBody("bodies/device-info-tv.xml"))
        let lgConnection = try BrandAnswers.lgConnection()
        let tvPort = ProbePorts.standard.first(of: brand)
        // Returns when the TV accepts the connection.
        let connect: @Sendable (String?, Int?, Duration) async throws -> Void = { host, port, timeout in
            if host == tvHost, isOn() {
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
