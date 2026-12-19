import Foundation
import RemoteCore
import Synchronization
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// The way to a TV whose address the phone does not know yet, through a home router (issue #28). The
/// numbers come from measurements of one router and from the sources of iOS (xnu,
/// `bsd/netinet/in_arp.c`) and Linux (`net/mac80211/tx.c`):
///
/// - The phone asks the whole network for such an address, with one broadcast in every second in which
///   it sends something there. After 5 requests without an answer it rejects every connection to the
///   address for 20 s.
/// - The router hands broadcasts on to its Wi-Fi devices one by one, 22 per second. The others wait in
///   a buffer for 128, and a full buffer drops the oldest one.
/// - A device that gets the request answers, however late that is. The phone knows the way from then on.
struct HomeRouter: Sendable {
    static let broadcastsPerSecond = 22
    static let bufferSize = 128
    static let requestsBeforeRejection = 5
    static let rejection: Duration = .seconds(20)

    /// What becomes of a packet to an address.
    enum Reply: Hashable, Sendable {
        case delivered
        /// Nobody answered for the address so far.
        case waiting
        case rejected
    }

    private struct Address {
        var requests = 0
        var lastRequest: Int64?
        var rejectedUntil: Duration = .zero
    }

    /// The address of the only device. Nobody has any other address.
    let device: String
    /// Requests the phone broadcast, and broadcasts the router dropped.
    private(set) var requests = 0
    private(set) var dropped = 0

    private var addresses: [String: Address] = [:]
    /// The address each broadcast asks for, nil when it asks for none. Those before `next` are gone.
    private var broadcasts: [String?] = []
    private var next = 0
    private var nextHandOn: Duration = .zero
    private var isDeviceKnown = false

    init(device: String) {
        self.device = device
    }

    /// Sends a packet to `host` at `now`, which never goes back.
    mutating func send(to host: String, at now: Duration) -> Reply {
        if host == SSDP.multicastAddress {
            broadcast(requesting: nil, at: now)
            return .delivered
        }
        if isKnown(host, at: now) {
            return .delivered
        }
        var address = addresses[host] ?? Address()
        guard now >= address.rejectedUntil else { return .rejected }
        let second = now.components.seconds
        guard address.lastRequest != second else { return .waiting }
        if address.requests == Self.requestsBeforeRejection {
            addresses[host] = Address(rejectedUntil: now + Self.rejection)
            return .rejected
        }
        address.requests += 1
        address.lastRequest = second
        addresses[host] = address
        requests += 1
        broadcast(requesting: host, at: now)
        return .waiting
    }

    /// Whether the phone knows the way to `host` by `now`.
    mutating func isKnown(_ host: String, at now: Duration) -> Bool {
        handOn(until: now)
        return host == device && isDeviceKnown
    }

    /// Takes a request for `host`, or any other packet to everyone, such as a multicast search.
    private mutating func broadcast(requesting host: String?, at now: Duration) {
        handOn(until: now)
        if broadcasts.count - next == Self.bufferSize {
            next += 1
            dropped += 1
        }
        broadcasts.append(host)
    }

    /// Hands on the broadcasts whose turn came by `now`.
    private mutating func handOn(until now: Duration) {
        let interval = Duration.seconds(1) / Self.broadcastsPerSecond
        while next < broadcasts.count, nextHandOn <= now {
            if broadcasts[next] == device {
                isDeviceKnown = true
            }
            next += 1
            nextHandOn += interval
        }
        if next == broadcasts.count {
            nextHandOn = max(nextHandOn, now)
        }
    }
}

/// A scan's network behind a `HomeRouter` whose time runs `speed` times as fast as the real one. The
/// only device is a Samsung TV that answers nothing but connections to its own address.
final class RouterNetwork: Sendable {
    static let speed = 10

    let tvHost: String
    private let router: Mutex<HomeRouter>
    private let started = ContinuousClock.now

    init(tvHost: String) {
        self.tvHost = tvHost
        router = Mutex(HomeRouter(device: tvHost))
    }

    /// The router as it is now.
    var state: HomeRouter {
        router.withLock { $0 }
    }

    /// The dependencies of a scan here, with the multicast entitlement.
    func testNetwork() throws -> TestNetwork {
        let info = try BrandAnswers.samsungJSON()
        var network = TestNetwork()
        network.isMulticastEntitled = true
        network.http = FakeHTTPClient { request in
            try await self.connect(to: request.url.host, port: request.url.port, timeout: request.timeout)
            return HTTPResponse(status: 200, body: info)
        }
        network.webSockets = FakeWebSocketConnector { request in
            try await self.connect(to: request.url.host, port: request.url.port, timeout: request.connectTimeout)
            throw TransportError.connectionRefused
        }
        network.streams = FakeStreamConnector { request in
            try await self.connect(to: request.host, port: Int(request.port), timeout: request.connectTimeout)
            return FakeStreamConnection()
        }
        network.channel = FakeDatagramChannel { sent in
            _ = self.send(to: sent.host)
            return []
        }
        return network
    }

    /// The router's time.
    private var now: Duration {
        (ContinuousClock.now - started) * Self.speed
    }

    private func send(to host: String) -> HomeRouter.Reply {
        let now = self.now
        return router.withLock { $0.send(to: host, at: now) }
    }

    private func isKnown(_ host: String) -> Bool {
        let now = self.now
        return router.withLock { $0.isKnown(host, at: now) }
    }

    /// A TCP connection: a packet at once and, like iOS, one more after every second without an
    /// answer. The TV accepts it on 8001 and refuses it on every other port.
    private func connect(to host: String?, port: Int?, timeout: Duration) async throws {
        guard let host else { throw TransportError.invalidURL }
        let started = ContinuousClock.now
        let second = Duration.seconds(1) / Self.speed
        var nextPacket: Duration = .zero
        while true {
            let elapsed: Duration = ContinuousClock.now - started
            if isKnown(host) {
                guard port == 8001 else { throw TransportError.connectionRefused }
                return
            }
            guard elapsed < timeout else { throw TransportError.timedOut }
            if elapsed >= nextPacket {
                nextPacket += second
                let reply = send(to: host)
                guard reply != .rejected else { throw TransportError.connectionFailed }
            }
            // Only the TV can answer, so only a connection to it looks for an answer often.
            let pause: Duration = host == tvHost ? .milliseconds(2) : nextPacket - elapsed
            try await Task.sleep(for: min(pause, timeout - elapsed))
        }
    }
}

extension DiscoveryService.Configuration {
    /// The app's own timings, as fast as a `RouterNetwork`.
    static var sped: Self {
        let speed = RouterNetwork.speed
        let durations: [WritableKeyPath<Self, Duration>] = [
            \.quickConnectTimeout, \.probeTimeout, \.targetedProbeTimeout, \.resweepInterval, \.reprobeInterval,
            \.multicastSearchInterval, \.interfaceCheckInterval,
        ]
        var configuration = Self()
        for duration in durations {
            configuration[keyPath: duration] /= speed
        }
        configuration.sweepSchedule = configuration.sweepSchedule.map { $0 / speed }
        configuration.searchSchedule = configuration.searchSchedule.map { $0 / speed }
        return configuration
    }
}

/// The sweep behind that router, in short real time.
@Suite("Sweep through a home router")
struct HomeRouterSweepTests {
    /// How long somebody looks at the list before giving up, in the router's time.
    private static let shortScan: Duration = .seconds(25)

    /// A fresh install: no TV is saved, and only the sweep can find this one. The sweep tries the
    /// nearest addresses first, and the TV is the 63rd.
    @Test(.disabled("#28: misses the TV, and its load slows other tests down. The paced sweep turns it on."))
    func aTVInTheMiddleOfTheSweepIsFoundInAShortScan() async throws {
        let hosts = SubnetPlanner.sweepHosts(around: TestInterfaces.homeWiFi)
        try #require(hosts.count == 253)
        let network = RouterNetwork(tvHost: hosts[62])
        let recorder = SnapshotRecorder(try network.testNetwork().service(.sped).discover())
        defer { recorder.stop() }

        let limit = Self.shortScan / RouterNetwork.speed
        // Not every time: on a busy test machine the requests may come slowly enough.
        await withKnownIssue("#28: the sweep asks for more addresses than the router hands on", isIntermittent: true) {
            let found = await recorder.wait(timeout: limit) { !$0.devices.isEmpty }
            #expect(found?.devices.map(\.host) == [network.tvHost])
            #expect(network.state.dropped == 0)
        }
    }
}

/// The router's own rules, in its own time.
@Suite("Home router")
struct HomeRouterTests {
    private static let device = "192.168.1.64"
    private static let silentHost = "192.168.1.200"

    @Test func anAddressIsRequestedOnceASecond() {
        var router = HomeRouter(device: Self.device)
        let times = [0, 1, 500, 999, 1_000, 1_001, 2_500]
        let replies = times.map { router.send(to: Self.silentHost, at: .milliseconds($0)) }
        #expect(replies == Array(repeating: HomeRouter.Reply.waiting, count: times.count))
        #expect(router.requests == 3)
    }

    @Test func fiveRequestsWithoutAnAnswerRejectTheAddressFor20Seconds() {
        var router = HomeRouter(device: Self.device)
        let replies = (0..<28).map { router.send(to: Self.silentHost, at: .seconds($0)) }
        #expect(replies.prefix(5).allSatisfy { $0 == .waiting })
        #expect(replies[5..<25].allSatisfy { $0 == .rejected })
        #expect(replies.suffix(3).allSatisfy { $0 == .waiting })
        #expect(router.requests == 8)
    }

    /// 300 requests at once: the first one leaves, and the last 128 find room.
    @Test(arguments: [(0, true), (100, false), (171, false), (172, true), (299, true)])
    func aFullBufferDropsTheOldestRequests(_ position: Int, isReached: Bool) {
        var router = HomeRouter(device: "host \(position)")
        for host in 0..<300 {
            _ = router.send(to: "host \(host)", at: .zero)
        }
        let isKnown = router.isKnown(router.device, at: .seconds(10))
        #expect(isKnown == isReached)
        #expect(router.dropped == 171)
    }

    /// The TV's request waits 3 s behind 66 others. The connection that asked is gone by then, and the
    /// next one gets through at once.
    @Test func aLateAnswerHelpsTheNextConnection() {
        var router = HomeRouter(device: Self.device)
        for host in 0..<66 {
            _ = router.send(to: "host \(host)", at: .zero)
        }
        let first = router.send(to: Self.device, at: .zero)
        let isKnownEarly = router.isKnown(Self.device, at: .milliseconds(2_900))
        let next = router.send(to: Self.device, at: .seconds(4))
        #expect(first == .waiting)
        #expect(!isKnownEarly)
        #expect(next == .delivered)
    }
}
