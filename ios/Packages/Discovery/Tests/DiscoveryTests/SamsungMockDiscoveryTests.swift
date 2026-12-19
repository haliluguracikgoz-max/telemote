#if os(macOS)
import Foundation
import RemoteCore
import Synchronization
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// Discovery against the mock Samsung TV (`tools/mock-tvs/samsung`, profile 2020) through the real
/// URLSession transport (issue #28). They run on macOS when `TELEMOTE_INTEGRATION=1` is set:
///
///     TELEMOTE_INTEGRATION=1 swift test --package-path ios/Packages/Discovery \
///         --filter SamsungMockDiscoveryTests
///
/// Each test starts its own mock on free ports (`node` must be on the PATH) and stops it at the end.
@Suite(
    "Discovery against the mock Samsung TV",
    .serialized,
    .enabled(if: MockSamsungServer.isEnabled, "Needs macOS and TELEMOTE_INTEGRATION=1"),
    .timeLimit(.minutes(1))
)
struct SamsungMockDiscoveryTests {
    /// The sweep's look over the real TCP transport: an open port gets the TV's info from there, a
    /// closed one refuses at once and gets it over TLS.
    @Test func theSweepTellsAnOpenPortFromAClosedOne() async throws {
        let mock = try await MockSamsungServer.start()
        defer { mock.stop() }
        var network = TestNetwork()
        network.http = Self.http(reaching: MockSamsungServer.host)
        var dependencies = network.dependencies
        dependencies.streams = NWStreamConnector()
        // Nothing listens on TCP port 1 of the loopback interface.
        for port in [mock.ports.samsungHTTP, 1] {
            var ports = mock.ports
            ports.samsungHTTP = port
            let report = await BrandProber(dependencies: dependencies, ports: ports).look(
                for: .samsung,
                at: MockSamsungServer.host,
                connectTimeout: .seconds(3),
                timeout: .seconds(3)
            )
            #expect(report.candidates.first?.tvProtocol == .samsungTizen)
            let connection: ConnectionResult = port == 1 ? .refused : .open
            #expect(report.connections == [connection])
        }
        let urls = network.http.requests.map(\.url.absoluteString)
        #expect(
            urls == [
                "http://127.0.0.1:\(mock.ports.samsungHTTP)/api/v2/",
                "https://127.0.0.1:\(mock.ports.samsungHTTPS)/api/v2/",
            ]
        )
    }

    /// An open port accepts a connection check and a closed one refuses it: both are answers.
    @Test func aConnectionCheckGetsAnAnswerFromAnyPort() async throws {
        let mock = try await MockSamsungServer.start()
        defer { mock.stop() }
        // Nothing listens on TCP port 1 of the loopback interface.
        for port in [UInt16(clamping: mock.ports.samsungHTTP), 1] {
            let checker = platformConnectionChecker()
            let result = await checker.check(host: MockSamsungServer.host, port: port, timeout: .seconds(3))
            #expect(result == .answered)
        }
    }

    /// The app's probe identifies the TV on its plain port.
    @Test func theProbeIdentifiesTheTV() async throws {
        let mock = try await MockSamsungServer.start()
        defer { mock.stop() }
        var network = TestNetwork()
        network.http = Self.http(reaching: MockSamsungServer.host)
        let timeout = DiscoveryService.Configuration().targetedProbeTimeout
        let report = await BrandProber(dependencies: network.dependencies, ports: mock.ports)
            .probe(host: MockSamsungServer.host, brands: [.samsung], timeout: timeout)
        let candidate = try #require(report.candidates.first)
        #expect(candidate.tvProtocol == .samsungTizen)
        #expect(candidate.name?.text == "[TV] Samsung Q80 Series (55)")
        #expect(candidate.hardwareIDs.contains("uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee"))
        #expect(network.http.requests.map(\.url.port) == [mock.ports.samsungHTTP])
    }

    /// A TV that takes 2 s to answer its info (a 2023 Samsung did, samsung.md §2) is identified over
    /// the network within the probe's deadline.
    @Test func aTVThatAnswersAfterTwoSecondsIsIdentified() async throws {
        let mock = try await MockSamsungServer.start()
        defer { mock.stop() }
        var network = TestNetwork()
        network.http = Self.http(reaching: MockSamsungServer.host, delay: .seconds(2))
        let timeout = DiscoveryService.Configuration().targetedProbeTimeout
        let prober = BrandProber(dependencies: network.dependencies, ports: mock.ports)
        // Twice at most, in case a busy test pool delays the answer past its deadline once; with
        // the old 1.5 s timeout neither try could succeed.
        var report = await prober.probe(host: MockSamsungServer.host, brands: [.samsung], timeout: timeout)
        if report.candidates.isEmpty {
            report = await prober.probe(host: MockSamsungServer.host, brands: [.samsung], timeout: timeout)
        }
        #expect(report.candidates.first?.tvProtocol == .samsungTizen)
    }

    /// A closed plain port refuses at once; the same info answers over TLS, with the self-signed
    /// certificate trusted on first use (samsung.md §2).
    @Test func aClosedPlainPortFallsBackToTLS() async throws {
        let mock = try await MockSamsungServer.start()
        defer { mock.stop() }
        var ports = mock.ports
        // Nothing listens on TCP port 1 of the loopback interface.
        ports.samsungHTTP = 1
        var network = TestNetwork()
        network.http = Self.http(reaching: MockSamsungServer.host)
        let timeout = DiscoveryService.Configuration().targetedProbeTimeout
        let report = await BrandProber(dependencies: network.dependencies, ports: ports)
            .probe(host: MockSamsungServer.host, brands: [.samsung], timeout: timeout)
        let candidate = try #require(report.candidates.first)
        #expect(candidate.hardwareIDs.contains("uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee"))
        let urls = network.http.requests.map(\.url.absoluteString)
        #expect(urls == ["http://127.0.0.1:1/api/v2/", "https://127.0.0.1:\(ports.samsungHTTPS)/api/v2/"])
    }

    /// The owner's fresh install end to end: the first sweep fails while iOS asks for local network
    /// access; after Allow, Bonjour reports the TV and the scan identifies it over the network.
    @Test func findsTheTVThatBonjourReportsAfterTheAccessPrompt() async throws {
        let mock = try await MockSamsungServer.start()
        defer { mock.stop() }
        let prompt = TestFlag()
        let airPlay = try FreshInstallTests.samsungAirPlay()
        let bonjour = ScriptedBonjourBrowser(addresses: [airPlay.name: [FreshInstallTests.tvHost]])
        var network = TestNetwork()
        network.http = Self.http(reaching: FreshInstallTests.tvHost) { prompt.isSet }
        network.bonjour = bonjour
        var configuration = DiscoveryService.Configuration.fast
        configuration.ports = mock.ports
        configuration.targetedProbeTimeout = .seconds(3)
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        let streams = network.streams
        let tvHost = FreshInstallTests.tvHost
        #expect(await eventually { streams.requests.contains { $0.host == tvHost } && bonjour.isBrowsing })
        prompt.set()
        bonjour.report(.found(airPlay))
        let found = await recorder.wait(timeout: .seconds(10)) { !$0.devices.isEmpty }
        let device = try #require(found?.devices.first)
        #expect(device.tvProtocol == .samsungTizen)
        #expect(device.host == FreshInstallTests.tvHost)
        #expect(device.hardwareIDs.contains("uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee"))
    }

    /// The real URLSession transport behind a recording fake. Requests to `tvHost` go to the mock
    /// on this Mac, `delay` late, while `isOpen()` holds; every other request fails at once, like a
    /// missing host.
    static func http(
        reaching tvHost: String,
        delay: Duration = .zero,
        isOpen: @escaping @Sendable () -> Bool = { true }
    ) -> FakeHTTPClient {
        let client = URLSessionHTTPClient()
        return FakeHTTPClient { request in
            guard isOpen(), request.url.host == tvHost else { throw TransportError.connectionFailed }
            if delay > .zero {
                try await Task.sleep(for: delay)
            }
            var local = request
            local.url = try MockSamsungServer.loopback(request.url)
            return try await client.send(local)
        }
    }
}

/// A mock Samsung TV process for one test: `node tools/mock-tvs/samsung/server.mjs` on free ports,
/// without Wake-on-LAN, stopped with SIGTERM, or SIGKILL when that does not end it. Every wait has
/// a limit, and no test thread blocks on a read.
final class MockSamsungServer: @unchecked Sendable {
    // @unchecked: the process is only touched from the test task that owns this object.
    static let host = "127.0.0.1"

    static var isEnabled: Bool {
        ProcessInfo.processInfo.environment["TELEMOTE_INTEGRATION"] == "1"
    }

    private let process = Process()
    /// Drained by its readability handler for the life of the process, so the mock never writes to
    /// a full or closed pipe.
    private let output = Pipe()
    private let printed = PrintedOutput()
    /// The ports the mock listens on: info and REST in plain HTTP, the same over TLS.
    private(set) var ports = ProbePorts.standard

    /// Starts the mock and returns once it listens on every port.
    static func start() async throws -> MockSamsungServer {
        let mock = MockSamsungServer()
        do {
            try await mock.run()
        } catch {
            mock.stop()
            throw error
        }
        return mock
    }

    /// `url` with the mock's address in place of its host.
    static func loopback(_ url: URL) throws -> URL {
        var components = URLComponents(url: url, resolvingAgainstBaseURL: false)
        components?.host = host
        guard let local = components?.url else { throw TransportError.invalidURL }
        return local
    }

    /// Ends the mock: SIGTERM, then SIGKILL when it still runs three seconds later.
    func stop() {
        if process.isRunning {
            process.terminate()
            if !waitForExit(within: .seconds(3)) {
                kill(process.processIdentifier, SIGKILL)
                _ = waitForExit(within: .seconds(2))
            }
        }
        output.fileHandleForReading.readabilityHandler = nil
    }

    private func run() async throws {
        let script = Fixtures.url("tools/mock-tvs/samsung/server.mjs").path
        process.executableURL = URL(fileURLWithPath: "/usr/bin/env")
        process.arguments = ["node", script, "--http-port", "0", "--https-port", "0", "--no-wol", "--quiet"]
        process.standardInput = FileHandle.nullDevice
        process.standardOutput = output
        process.standardError = FileHandle.nullDevice
        // Read on a dispatch queue: a blocking read would hold a thread of the test pool.
        output.fileHandleForReading.readabilityHandler = { [printed] handle in
            let data = handle.availableData
            if data.isEmpty {
                handle.readabilityHandler = nil  // the end of the output
            }
            printed.append(data)
        }
        try process.run()
        // The banner ends with the control API line, printed once every port listens.
        let deadline = ContinuousClock.now + .seconds(15)
        while !printed.contains("control API") {
            guard process.isRunning, ContinuousClock.now < deadline else {
                throw TransportError.timedOut
            }
            try await Task.sleep(for: .milliseconds(20))
        }
        let banner = printed.text
        let plain = Self.port(in: banner, on: "info + REST")
        let secure = Self.port(in: banner, on: "TLS (wss")
        guard let plain, let secure else { throw TransportError.invalidURL }
        ports = ProbePorts(samsungHTTP: plain, samsungHTTPS: secure)
    }

    /// The port in the banner line that contains `label`
    /// (`  info + REST + ws://  http://127.0.0.1:53124/api/v2/`).
    private static func port(in banner: String, on label: String) -> Int? {
        let lines = banner.split(separator: "\n")
        guard let line = lines.first(where: { $0.contains(label) }), let address = line.range(of: host + ":") else {
            return nil
        }
        return Int(line[address.upperBound...].prefix(while: \.isNumber))
    }

    /// Polls for the end of the process; false when it still runs at the limit.
    private func waitForExit(within limit: Duration) -> Bool {
        let deadline = ContinuousClock.now + limit
        while process.isRunning {
            guard ContinuousClock.now < deadline else { return false }
            usleep(10_000)
        }
        return true
    }
}

/// What the mock printed so far, appended by the pipe's readability handler.
private final class PrintedOutput: Sendable {
    private let bytes = Mutex(Data())

    var text: String {
        bytes.withLock { String(bytes: $0, encoding: .utf8) ?? "" }
    }

    func append(_ data: Data) {
        bytes.withLock { $0.append(data) }
    }

    func contains(_ text: String) -> Bool {
        bytes.withLock { $0.range(of: Data(text.utf8)) != nil }
    }
}
#endif
