import Foundation
import RemoteCore
import Synchronization
import Testing
import Transport
import TransportTesting

@testable import Discovery

// Shared test support: fixture paths, fakes for the platform dependencies and a snapshot recorder.

enum FixtureFiles {
    static let roku = "shared/protocol-fixtures/roku/manifest.json"
    static let lgSSDP = "shared/protocol-fixtures/lg/ssdp.json"
    static let lgHandshake = "shared/protocol-fixtures/lg/handshake.json"
    static let samsungDiscovery = "shared/protocol-fixtures/samsung/discovery.json"

    static func rokuBody(_ file: String) -> String {
        "shared/protocol-fixtures/roku/" + file
    }

    static func samsungDeviceInfo(_ name: String) -> String {
        "shared/protocol-fixtures/samsung/rest-device-info-\(name).json"
    }
}

extension FixtureJSON {
    /// The bytes of a fixture body: text under `textKey`, base64 under `base64Key`, or `generate`
    /// pieces (`text` repeated `count` times).
    func bytes(text textKey: String, base64 base64Key: String) throws -> Data {
        if let text = self[textKey]?.stringValue {
            return Data(text.utf8)
        }
        if let encoded = self[base64Key]?.stringValue {
            return try #require(Data(base64Encoded: encoded))
        }
        let pieces = try #require(self["generate"]?.arrayValue)
        var data = Data()
        for piece in pieces {
            let text = try #require(piece["text"]?.stringValue)
            let count = try #require(piece["count"]?.intValue)
            for _ in 0..<count {
                data.append(contentsOf: text.utf8)
            }
        }
        return data
    }

    /// The first element of an array whose `key` is `value`.
    func element(where key: String, is value: String) -> FixtureJSON? {
        arrayValue?.first { $0[key]?.stringValue == value }
    }
}

/// A Bonjour browser that reports fixed events and resolves services by name.
struct FakeBonjourBrowser: BonjourBrowsing {
    var events: [BonjourEvent] = []
    var addresses: [String: [String]] = [:]

    func browse(serviceTypes: [String]) -> AsyncStream<BonjourEvent> {
        let events = self.events
        return AsyncStream { continuation in
            for event in events {
                continuation.yield(event)
            }
        }
    }

    func resolve(_ service: BonjourService, timeout: Duration) async -> [String] {
        addresses[service.name] ?? []
    }
}

/// A connection checker that answers each check with `result(host)` and remembers the hosts.
final class FakeConnectionChecker: ConnectionChecking {
    private let result: @Sendable (String) -> ConnectionCheckResult
    private let log = Mutex<[String]>([])

    init(_ result: @escaping @Sendable (String) -> ConnectionCheckResult) {
        self.result = result
    }

    /// The checked hosts, in order.
    var hosts: [String] {
        log.withLock { $0 }
    }

    func check(host: String, port: UInt16, timeout: Duration) async -> ConnectionCheckResult {
        log.withLock { $0.append(host) }
        return result(host)
    }
}

struct SentDatagram: Hashable, Sendable {
    var payload: Data
    var host: String
    var port: UInt16

    var text: String {
        String(bytes: payload, encoding: .utf8) ?? ""
    }
}

/// A UDP channel that records what discovery sends and lets a responder play the devices.
final class FakeDatagramChannel: DatagramChannel {
    let datagrams: AsyncStream<ReceivedDatagram>
    private let continuation: AsyncStream<ReceivedDatagram>.Continuation
    private let responder: @Sendable (SentDatagram) -> [ReceivedDatagram]
    private let failsMulticast: @Sendable () -> Bool
    private let log = Mutex<[SentDatagram]>([])
    private let closedState = Mutex(false)

    /// `failsMulticast` is read at every send to the multicast group.
    init(
        failsMulticast: @autoclosure @escaping @Sendable () -> Bool = false,
        responder: @escaping @Sendable (SentDatagram) -> [ReceivedDatagram] = { _ in [] }
    ) {
        self.failsMulticast = failsMulticast
        self.responder = responder
        let (stream, continuation) = AsyncStream.makeStream(of: ReceivedDatagram.self)
        datagrams = stream
        self.continuation = continuation
    }

    var sent: [SentDatagram] {
        log.withLock { $0 }
    }

    var isClosed: Bool {
        closedState.withLock { $0 }
    }

    func send(_ payload: Data, to host: String, port: UInt16) async throws {
        if host == SSDP.multicastAddress, failsMulticast() {
            throw DatagramChannelError.sendFailed(65)
        }
        let datagram = SentDatagram(payload: payload, host: host, port: port)
        log.withLock { $0.append(datagram) }
        for reply in responder(datagram) {
            continuation.yield(reply)
        }
    }

    /// A datagram from a device that nobody asked (an announcement).
    func deliver(_ datagram: ReceivedDatagram) {
        continuation.yield(datagram)
    }

    func close() {
        closedState.withLock { $0 = true }
        continuation.finish()
    }
}

/// What the TVs announce to everyone. Each listener gets a channel of its own, and hears what is sent
/// while it listens.
final class FakeAnnouncements: Sendable {
    private struct Listener {
        let interface: NetworkInterface
        let channel: FakeDatagramChannel
    }

    private let listeners = Mutex<[Listener]>([])
    private let failuresLeft: Mutex<Int>

    /// The first `failedOpenings` listeners get no channel.
    init(failedOpenings: Int = 0) {
        failuresLeft = Mutex(failedOpenings)
    }

    /// The networks that somebody listens on now.
    var networks: [NetworkInterface] {
        listeners.withLock { $0 }.filter { !$0.channel.isClosed }.map { $0.interface }
    }

    /// Whether nobody ever listened.
    var isUntouched: Bool {
        listeners.withLock { $0.isEmpty }
    }

    func open(on interface: NetworkInterface) throws -> any DatagramChannel {
        let fails = failuresLeft.withLock { count in
            guard count > 0 else { return false }
            count -= 1
            return true
        }
        guard !fails else { throw DatagramChannelError.socketUnavailable }
        let listener = Listener(interface: interface, channel: FakeDatagramChannel())
        listeners.withLock { $0.append(listener) }
        return listener.channel
    }

    func send(_ announcement: ReceivedDatagram) {
        for listener in listeners.withLock({ $0 }) {
            listener.channel.deliver(announcement)
        }
    }
}

/// A TV that announces itself every 50 ms until it is switched off.
final class AnnouncingTV: Sendable {
    private let task: Task<Void, Never>

    init(_ announcement: ReceivedDatagram, on announcements: FakeAnnouncements) {
        task = Task {
            while !Task.isCancelled {
                announcements.send(announcement)
                try? await Task.sleep(for: .milliseconds(50))
            }
        }
    }

    /// Returns when nothing more comes.
    func switchOff() async {
        task.cancel()
        await task.value
    }

    /// For the end of a test.
    func stop() {
        task.cancel()
    }
}

/// Interfaces that the test can change while a scan runs.
final class TestInterfaces: NetworkInterfaceProviding {
    static let homeWiFi = NetworkInterface(name: "en0", address: "192.168.1.10", netmask: "255.255.255.0")
    /// A /27: 192.168.1.1 to .30. Sweeping a /24 takes thousands of tasks, and the tests that run at
    /// the same time share a few threads, so this is for every test that needs no larger network.
    static var small: TestInterfaces {
        TestInterfaces([NetworkInterface(name: "en0", address: "192.168.1.10", netmask: "255.255.255.224")])
    }
    /// The connections of one whole sweep of `small` while nobody answers: three times to each of its
    /// 29 hosts, one for each of the 4 brands.
    static let connectionsOfASmallSweep = 3 * 29 * 4

    private let current: Mutex<[NetworkInterface]>

    init(_ interfaces: [NetworkInterface] = [TestInterfaces.homeWiFi]) {
        current = Mutex(interfaces)
    }

    func set(_ interfaces: [NetworkInterface]) {
        current.withLock { $0 = interfaces }
    }

    func currentInterfaces() -> [NetworkInterface] {
        current.withLock { $0 }
    }
}

/// The fakes behind one `DiscoveryService`. Everything fails or stays silent unless a test says
/// otherwise.
struct TestNetwork {
    var http = FakeHTTPClient { _ in throw TransportError.connectionFailed }
    var webSockets = FakeWebSocketConnector { _ in throw TransportError.connectionFailed }
    var streams = FakeStreamConnector { _ in throw TransportError.connectionFailed }
    var connectionChecker: any ConnectionChecking = UnavailableConnectionChecker()
    var bonjour: any BonjourBrowsing = FakeBonjourBrowser()
    var interfaces = TestInterfaces()
    var channel = FakeDatagramChannel()
    /// Heard only with `isMulticastEntitled`.
    var announcements = FakeAnnouncements()
    var isMulticastEntitled = false

    var dependencies: DiscoveryService.Dependencies {
        let channel = self.channel
        let announcements = self.announcements
        return DiscoveryService.Dependencies(
            http: http,
            webSockets: webSockets,
            streams: streams,
            connectionChecker: connectionChecker,
            bonjour: bonjour,
            interfaces: interfaces,
            makeDatagramChannel: { channel },
            makeAnnouncementChannel: { try announcements.open(on: $0) },
            isMulticastEntitled: isMulticastEntitled
        )
    }

    func service(_ configuration: DiscoveryService.Configuration = .fast) -> DiscoveryService {
        DiscoveryService(dependencies: dependencies, configuration: configuration)
    }
}

extension DiscoveryService.Configuration {
    /// Short timings for tests.
    static var fast: Self {
        var configuration = Self()
        configuration.sweepHostInterval = .milliseconds(5)
        configuration.sweepConnectTimeout = .milliseconds(150)
        configuration.sweepRepeatInterval = .milliseconds(50)
        configuration.targetedProbeTimeout = .milliseconds(500)
        configuration.descriptionTimeout = .milliseconds(500)
        configuration.resolveTimeout = .milliseconds(500)
        configuration.sweepDelay = .milliseconds(50)
        configuration.resweepInterval = .seconds(60)
        configuration.multicastSearchInterval = .seconds(60)
        configuration.unicastSearchInterval = .seconds(60)
        configuration.interfaceCheckInterval = .milliseconds(100)
        configuration.searchDuration = .milliseconds(200)
        configuration.connectionCheckInterval = .milliseconds(200)
        configuration.blockedCheckInterval = .milliseconds(50)
        configuration.blockedAfter = .milliseconds(150)
        // One search round and one sweep, then nothing for a minute, unless a test says otherwise.
        configuration.searchSchedule = [.zero]
        configuration.sweepSchedule = [.zero]
        configuration.searchBurstSize = 1024
        // Nothing is asked again because of it, and no TV is forgotten, unless a test says otherwise.
        configuration.startupRetryInterval = .seconds(60)
        configuration.announcementLifetime = .seconds(60)
        configuration.unreachableAfter = .milliseconds(200)
        return configuration
    }
}

/// Collects the snapshots of a scan in the background, so a test can wait for several states.
final class SnapshotRecorder: Sendable {
    private let latest: LockedValue<DiscoverySnapshot?>
    private let count: LockedValue<Int>
    private let task: Task<Void, Never>

    init(_ stream: AsyncStream<DiscoverySnapshot>) {
        let latest = LockedValue<DiscoverySnapshot?>(nil)
        let count = LockedValue(0)
        self.latest = latest
        self.count = count
        task = Task {
            for await snapshot in stream {
                latest.set(snapshot)
                count.set(count.value + 1)
            }
        }
    }

    var snapshotCount: Int {
        count.value
    }

    /// The first recorded state that satisfies `predicate`, or nil after `timeout`.
    func wait(
        timeout: Duration = .seconds(10),
        until predicate: (DiscoverySnapshot) -> Bool
    ) async -> DiscoverySnapshot? {
        let clock = ContinuousClock()
        let deadline = clock.now + timeout
        while clock.now < deadline {
            if let snapshot = latest.value, predicate(snapshot) {
                return snapshot
            }
            try? await Task.sleep(for: .milliseconds(20))
        }
        return nil
    }

    func stop() {
        task.cancel()
    }
}

/// Polls `condition` until it holds; false after `timeout`.
func eventually(timeout: Duration = .seconds(10), _ condition: () -> Bool) async -> Bool {
    let clock = ContinuousClock()
    let deadline = clock.now + timeout
    while clock.now < deadline {
        if condition() {
            return true
        }
        try? await Task.sleep(for: .milliseconds(20))
    }
    return condition()
}

/// SplitMix64: a small seedable generator, so fuzz runs repeat exactly.
struct SeededGenerator: RandomNumberGenerator {
    private var state: UInt64

    init(seed: UInt64) {
        state = seed
    }

    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var value = state
        value = (value ^ (value >> 30)) &* 0xBF58_476D_1CE4_E5B9
        value = (value ^ (value >> 27)) &* 0x94D0_49BB_1331_11EB
        return value ^ (value >> 31)
    }
}

/// TCP connections to one TV, which the sweep tries first: `host` accepts them on `port` while `isOn()`
/// holds. Every other connection fails at once.
func tvStreams(
    host: String,
    port: UInt16,
    isOn: @escaping @Sendable () -> Bool = { true }
) -> FakeStreamConnector {
    FakeStreamConnector { request in
        guard request.host == host, request.port == port, isOn() else { throw TransportError.connectionFailed }
        return FakeStreamConnection()
    }
}

/// Answers the fixture's device-info for one Roku address; every other request fails.
func rokuHTTP(host: String, bodyFile: String = "bodies/device-info-tv.xml") throws -> FakeHTTPClient {
    let body = try Fixtures.data(FixtureFiles.rokuBody(bodyFile))
    let headers = ["server": "Roku/16.1.0 UPnP/1.0 Roku/16.1.0", "content-type": "text/xml; charset=\"utf-8\""]
    return FakeHTTPClient { request in
        guard request.url.host == host, request.url.port == 8060, request.url.path == "/query/device-info" else {
            throw TransportError.connectionFailed
        }
        return HTTPResponse(status: 200, headers: headers, body: body)
    }
}
