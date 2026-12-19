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
/// - The router hands broadcasts on to its Wi-Fi devices one by one. The others wait in a buffer, and a
///   full buffer loses some (`Rules`).
/// - A device that gets the request answers, however late that is. The phone knows the way from then on.
struct HomeRouter: Sendable {
    /// What a router does with broadcasts. On one router 22 to 35 per second were measured; how many it
    /// holds, and which ones it drops, is not known. The defaults are the worst case: the slowest rate
    /// and what Linux does.
    struct Rules: Hashable, Sendable {
        var broadcastsPerSecond = 22
        var bufferSize = 128
        /// Whether a full buffer drops the broadcast that waits longest, or the one that just came.
        var dropsOldest = true

        static let all: [Rules] = [22, 33].flatMap { rate in
            [128, 512].flatMap { size in
                [true, false].map { Rules(broadcastsPerSecond: rate, bufferSize: size, dropsOldest: $0) }
            }
        }
    }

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

    /// The address of the only device, nil when there is none. Nobody has any other address.
    let device: String?
    let rules: Rules
    /// Requests the phone broadcast, and broadcasts the router dropped.
    private(set) var requests = 0
    private(set) var dropped = 0
    /// When the first request for each address reached the Wi-Fi devices.
    private(set) var handedOn: [String: Duration] = [:]

    private var addresses: [String: Address] = [:]
    /// The address each broadcast asks for, nil when it asks for none. Those before `next` are gone.
    private var broadcasts: [String?] = []
    private var next = 0
    private var nextHandOn: Duration = .zero

    init(device: String?, rules: Rules = Rules()) {
        self.device = device
        self.rules = rules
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
        return host == device && handedOn[host] != nil
    }

    /// Takes a request for `host`, or any other packet to everyone, such as a multicast search.
    private mutating func broadcast(requesting host: String?, at now: Duration) {
        handOn(until: now)
        if broadcasts.count - next == rules.bufferSize {
            dropped += 1
            guard rules.dropsOldest else { return }
            next += 1
        }
        broadcasts.append(host)
    }

    /// Hands on the broadcasts whose turn came by `now`.
    private mutating func handOn(until now: Duration) {
        let interval = Duration.seconds(1) / rules.broadcastsPerSecond
        while next < broadcasts.count, nextHandOn <= now {
            if let host = broadcasts[next], handedOn[host] == nil {
                handedOn[host] = nextHandOn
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
            \.sweepHostInterval, \.sweepConnectTimeout, \.sweepRepeatInterval, \.targetedProbeTimeout,
            \.resweepInterval, \.reprobeInterval, \.multicastSearchInterval, \.interfaceCheckInterval,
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

/// The sweep behind that router. One scan at a time: they make many connections.
@Suite("Sweep through a home router", .serialized)
struct HomeRouterSweepTests {
    /// The order in which the sweep of the phone's /24 asks its hosts.
    private static let hosts = SweepPlan.likelyFirst(
        SubnetPlanner.sweepHosts(around: TestInterfaces.homeWiFi),
        around: TestInterfaces.homeWiFi.address
    )

    /// A fresh install, in short real time: no TV is saved, and only the sweep can find this one. It is
    /// the 63rd host or the last one. The sweep of build 11 asked for every address up to four times
    /// within 5 s, and this router lost its requests for the 63rd.
    @Test(arguments: [63, 253])
    func aTVIsFoundWhereverItsAddressIs(_ place: Int) async throws {
        try #require(Self.hosts.count == 253)
        let network = RouterNetwork(tvHost: Self.hosts[place - 1])
        let recorder = SnapshotRecorder(try network.testNetwork().service(.sped).discover())
        defer { recorder.stop() }

        let found = await recorder.wait(timeout: .seconds(20)) { !$0.devices.isEmpty }
        #expect(found?.devices.map(\.host) == [network.tvHost])
        #expect(network.state.dropped == 0)
    }

    /// The app's own timings, in the router's time, whatever the router does with too many requests:
    /// none gets lost, and a TV is reached within 5 s at a likely address, within 21 s at any other one.
    @Test(arguments: HomeRouter.Rules.all)
    func everyAddressIsReachedInTime(_ rules: HomeRouter.Rules) throws {
        let configuration = DiscoveryService.Configuration()
        var generator = SeededGenerator(seed: 28)
        var router = HomeRouter(device: nil, rules: rules)
        // The first search round is on its way, too.
        for _ in 0..<8 {
            _ = router.send(to: SSDP.multicastAddress, at: .zero)
        }
        var looks: [String: [Duration]] = [:]
        for (index, host) in SweepPlan.requests(for: Self.hosts, using: &generator).enumerated() {
            let now = configuration.sweepHostInterval * index
            _ = router.send(to: host, at: now)
            looks[host, default: []].append(now)
        }
        #expect(router.dropped == 0)
        for (index, host) in Self.hosts.enumerated() {
            let answered = try #require(router.handedOn[host])
            // The look that still waits for the answer gets through, or else the next one.
            let times = looks[host] ?? []
            let look = try #require(times.first { answered <= $0 + configuration.sweepConnectTimeout })
            let reached = max(look, answered)
            let limit: Duration = index < SweepPlan.likelyCount ? .seconds(5) : .seconds(21)
            #expect(reached <= limit)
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
        let isKnown = router.isKnown("host \(position)", at: .seconds(10))
        #expect(isKnown == isReached)
        #expect(router.dropped == 171)
    }

    /// The same, when the router keeps what it has: the first one leaves, and the next 128 find room.
    @Test(arguments: [(0, true), (128, true), (129, false), (299, false)])
    func aFullBufferMayDropTheNewestRequests(_ position: Int, isReached: Bool) {
        var router = HomeRouter(device: "host \(position)", rules: .init(dropsOldest: false))
        for host in 0..<300 {
            _ = router.send(to: "host \(host)", at: .zero)
        }
        let isKnown = router.isKnown("host \(position)", at: .seconds(10))
        #expect(isKnown == isReached)
        #expect(router.dropped == 171)
    }

    /// The first sweep of build 11: every address of a /24 four times within 5 s, 128 at once. Every
    /// router loses hundreds of those requests.
    @Test(arguments: HomeRouter.Rules.all)
    func aFloodLosesRequests(_ rules: HomeRouter.Rules) {
        var router = HomeRouter(device: nil, rules: rules)
        for wave in 0..<4 {
            for host in 0..<253 {
                let batch = 2 * wave + host / 128
                _ = router.send(to: "host \(host)", at: .milliseconds(600 * batch))
            }
        }
        #expect(router.dropped > 300)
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
