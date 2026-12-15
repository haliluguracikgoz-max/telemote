import Foundation
import RemoteCore
import Synchronization
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// A fresh install (issue #28): the list's first scan starts while iOS asks for local network
/// access, and nothing is saved to probe. Every test here failed before the fix: the first sweep
/// marked every host as probed for a minute, so the hints that came after the prompt were dropped.
@Suite("Fresh install")
struct FreshInstallTests {
    static let tvHost = "192.168.1.20"

    /// The owner's case: the first search round and sweep fail while the prompt is up. After
    /// Allow, Bonjour reports the TV (AirPlay, manufacturer Samsung): it is identified at once.
    @Test func aTVThatBonjourReportsAfterTheAccessPromptIsFoundAtOnce() async throws {
        let prompt = TestFlag()
        let airPlay = try Self.samsungAirPlay()
        let bonjour = ScriptedBonjourBrowser(addresses: [airPlay.name: [Self.tvHost]])
        var network = TestNetwork()
        network.http = try Self.samsungHTTP { prompt.isSet }
        network.bonjour = bonjour
        let recorder = SnapshotRecorder(network.service().discover())
        defer { recorder.stop() }

        let http = network.http
        #expect(await eventually { http.requests.contains { $0.url.host == Self.tvHost } && bonjour.isBrowsing })
        prompt.set()
        bonjour.report(.found(airPlay))
        let found = await recorder.wait(timeout: .seconds(5)) { !$0.devices.isEmpty }
        let device = try #require(found?.devices.first)
        #expect(device.tvProtocol == .samsungTizen)
        #expect(device.host == Self.tvHost)
        #expect(device.name == "[TV] Samsung Q80 Series (55)")
        #expect(found?.access == .granted)
    }

    /// No hint for the TV at all: the first answer after Allow (an Apple TV's AirPlay service here)
    /// sweeps the subnet again at once, and that sweep finds the TV.
    @Test func theFirstAnswerAfterThePromptSweepsAgainAtOnce() async throws {
        let prompt = TestFlag()
        let bonjour = ScriptedBonjourBrowser()
        var network = TestNetwork()
        network.http = try Self.samsungHTTP { prompt.isSet }
        network.bonjour = bonjour
        let recorder = SnapshotRecorder(network.service().discover())
        defer { recorder.stop() }

        let http = network.http
        #expect(await eventually { http.requests.contains { $0.url.host == Self.tvHost } && bonjour.isBrowsing })
        prompt.set()
        bonjour.report(.found(Self.appleTV))
        let found = await recorder.wait(timeout: .seconds(5)) { !$0.devices.isEmpty }
        #expect(found?.devices.first?.host == Self.tvHost)
        // Only a sweep reaches the TV, and the next one after the first is a minute away.
        #expect(found?.results.first?.sources == [.unicastProbe])
    }

    /// A probe that got no answer holds nothing back: the TV answers a search after the sweep
    /// found it silent, and it is probed again at once.
    @Test func aSilentSweepProbeDoesNotHoldBackASearchAnswer() async throws {
        let isAwake = TestFlag()
        var network = TestNetwork()
        network.http = try Self.samsungHTTP { isAwake.isSet }
        // Access is known before the first sweep: no sweep runs again because of the prompt.
        network.bonjour = FakeBonjourBrowser(events: [.found(Self.appleTV)])
        let recorder = SnapshotRecorder(network.service().discover())
        defer { recorder.stop() }

        let http = network.http
        #expect(await eventually { http.requests.contains { $0.url.host == Self.tvHost } })
        isAwake.set()
        network.channel.deliver(try Self.samsungSearchAnswer())
        let found = await recorder.wait(timeout: .seconds(5)) { !$0.devices.isEmpty }
        #expect(found?.devices.first?.tvProtocol == .samsungTizen)
        let probes = http.requests.filter { $0.url.host == Self.tvHost && $0.url.port == 8001 }
        #expect(probes.first?.timeout == DiscoveryService.Configuration.fast.probeTimeout)
        #expect(probes.map(\.timeout).contains(DiscoveryService.Configuration.fast.targetedProbeTimeout))
    }

    /// A host that refuses every other brand's port but stays silent on 8001 within the sweep's
    /// short timeout gets a second, longer look there (samsung.md §2: references wait up to 5 s).
    @Test func aHostThatAnswersElsewhereGetsASecondLookAtASilentPort() async throws {
        let json = try BrandAnswers.samsungJSON()
        let answers = TestCounter()
        var network = TestNetwork()
        network.http = FakeHTTPClient { request in
            guard request.url.host == Self.tvHost else { throw TransportError.connectionFailed }
            guard request.url.port == 8001 else { throw TransportError.connectionRefused }
            // The sweep's probe times out; the second look gets the answer.
            guard answers.next() > 1 else { throw TransportError.timedOut }
            return HTTPResponse(status: 200, body: json)
        }
        network.webSockets = FakeWebSocketConnector { request in
            throw request.url.host == Self.tvHost ? TransportError.connectionRefused : TransportError.connectionFailed
        }
        network.streams = FakeStreamConnector { request in
            throw request.host == Self.tvHost ? TransportError.connectionRefused : TransportError.connectionFailed
        }
        network.bonjour = FakeBonjourBrowser(events: [.found(Self.appleTV)])
        let configuration = DiscoveryService.Configuration.fast
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        let found = await recorder.wait(timeout: .seconds(5)) { !$0.devices.isEmpty }
        #expect(found?.devices.first?.tvProtocol == .samsungTizen)
        let probes = network.http.requests.filter { $0.url.host == Self.tvHost && $0.url.port == 8001 }
        let timeouts = probes.map(\.timeout)
        #expect(timeouts.first == configuration.probeTimeout)
        #expect(timeouts.contains(configuration.targetedProbeTimeout))
    }

    /// A 2023 Samsung answered its info within about 2 s (samsung.md §2). The sweep waits for it,
    /// even when no other port answers (a TV that drops packets to closed ports gets no second look).
    @Test func aTVThatAnswersAfterTwoSecondsIsFoundByTheSweep() async throws {
        let json = try BrandAnswers.samsungJSON()
        var network = TestNetwork()
        network.http = FakeHTTPClient { request in
            guard request.url.host == Self.tvHost, request.url.port == 8001 else {
                throw TransportError.connectionFailed
            }
            try await Task.sleep(for: .seconds(2))
            return HTTPResponse(status: 200, body: json)
        }
        var configuration = DiscoveryService.Configuration.fast
        configuration.probeTimeout = DiscoveryService.Configuration().probeTimeout
        // A second sweep soon after the first, in case a busy test pool delays the first answer
        // past its deadline. With the old 1.5 s timeout no sweep ever found this TV.
        configuration.sweepSchedule = [.zero, .zero]
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        let found = await recorder.wait(timeout: .seconds(15)) { !$0.devices.isEmpty }
        #expect(found?.devices.first?.host == Self.tvHost)
        #expect(found?.results.first?.sources == [.unicastProbe])
    }

    /// A TV that just appeared can be slow to resolve: a failed resolution is tried again.
    @Test func aBonjourServiceThatFailsToResolveIsTriedAgain() async throws {
        let airPlay = try Self.samsungAirPlay()
        let bonjour = ScriptedBonjourBrowser(addresses: [airPlay.name: [Self.tvHost]], failedResolutions: 1)
        var network = TestNetwork()
        network.http = try Self.samsungHTTP { true }
        network.bonjour = bonjour
        var configuration = DiscoveryService.Configuration.fast
        // No sweep in this test: only Bonjour can find the TV.
        configuration.sweepDelay = .seconds(60)
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        #expect(await eventually { bonjour.isBrowsing })
        bonjour.report(.found(airPlay))
        let found = await recorder.wait(timeout: .seconds(5)) { !$0.devices.isEmpty }
        #expect(found?.devices.first?.host == Self.tvHost)
        #expect(bonjour.resolutions == 2)
    }

    // MARK: - Fixtures

    /// An Apple TV's AirPlay service: not a TV to probe, but proof of local network access.
    static let appleTV = BonjourService(
        name: "Living Room",
        type: BonjourServiceType.airPlay,
        txt: TXTRecord(["manufacturer": "Apple Inc.", "model": "AppleTV14,1"])
    )

    /// The Samsung TV's AirPlay service (shared/protocol-fixtures/samsung/discovery.json).
    static func samsungAirPlay() throws -> BonjourService {
        let entries = try #require(try Fixtures.json(FixtureFiles.samsungDiscovery)["bonjour"])
        let entry = try #require(entries.element(where: "id", is: "airplay"))
        let name = try #require(entry["instanceName"]?.stringValue)
        let manufacturer = try #require(entry["txt"]?["manufacturer"]?.stringValue)
        let model = try #require(entry["txt"]?["model"]?.stringValue)
        return BonjourService(
            name: name,
            type: BonjourServiceType.airPlay,
            txt: TXTRecord(["manufacturer": manufacturer, "model": model])
        )
    }

    /// The Samsung TV's answer to a search for its remote control receiver, from 192.168.1.20.
    static func samsungSearchAnswer() throws -> ReceivedDatagram {
        let responses = try #require(try Fixtures.json(FixtureFiles.samsungDiscovery)["ssdp"]?["responses"])
        let raw = try #require(responses.element(where: "id", is: "colon-max-age")?["raw"]?.stringValue)
        return ReceivedDatagram(payload: Data(raw.utf8), host: tvHost, port: 1900)
    }

    /// The TV at `tvHost` answers its info on 8001 while `isAnswering()` holds; other hosts, and
    /// the TV otherwise, stay silent (no such host, or iOS's prompt still up).
    static func samsungHTTP(isAnswering: @escaping @Sendable () -> Bool) throws -> FakeHTTPClient {
        let json = try BrandAnswers.samsungJSON()
        return FakeHTTPClient { request in
            guard isAnswering(), request.url.host == tvHost, request.url.port == 8001 else {
                throw TransportError.connectionFailed
            }
            return HTTPResponse(status: 200, body: json)
        }
    }
}

/// A switch a test flips while a scan runs: the end of iOS's Local Network prompt, a TV waking up.
final class TestFlag: Sendable {
    private let state = Mutex(false)

    var isSet: Bool {
        state.withLock { $0 }
    }

    func set() {
        state.withLock { $0 = true }
    }
}

/// Counts calls from any task.
final class TestCounter: Sendable {
    private let count = Mutex(0)

    /// The number of this call, from 1.
    func next() -> Int {
        count.withLock { count in
            count += 1
            return count
        }
    }
}

/// A Bonjour browser whose services the test reports while the scan runs. A service resolves to
/// its `addresses` entry, after `failedResolutions` failed resolutions.
final class ScriptedBonjourBrowser: BonjourBrowsing {
    private let continuations = Mutex<[AsyncStream<BonjourEvent>.Continuation]>([])
    private let addresses: [String: [String]]
    private let failedResolutions: Int
    private let resolutionCount = Mutex(0)

    init(addresses: [String: [String]] = [:], failedResolutions: Int = 0) {
        self.addresses = addresses
        self.failedResolutions = failedResolutions
    }

    /// True once a scan browses.
    var isBrowsing: Bool {
        continuations.withLock { !$0.isEmpty }
    }

    /// Resolutions so far.
    var resolutions: Int {
        resolutionCount.withLock { $0 }
    }

    func browse(serviceTypes: [String]) -> AsyncStream<BonjourEvent> {
        let (stream, continuation) = AsyncStream.makeStream(of: BonjourEvent.self)
        continuations.withLock { $0.append(continuation) }
        return stream
    }

    /// Sends `event` to every browse.
    func report(_ event: BonjourEvent) {
        for continuation in continuations.withLock({ $0 }) {
            continuation.yield(event)
        }
    }

    func resolve(_ service: BonjourService, timeout: Duration) async -> [String] {
        let attempt = resolutionCount.withLock { count in
            count += 1
            return count
        }
        guard attempt > failedResolutions else { return [] }
        return addresses[service.name] ?? []
    }
}
