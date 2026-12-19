import Foundation
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// Scans of a network where the TV announces itself (issue #28): an announcement leads to the TV, and a
/// TV that announces itself but answers nothing is reported as unreachable.
@Suite("Scans with announcements")
struct AnnouncementScanTests {
    private static let tvHost = Announcement.tvHost
    private static let unreachable = UnreachableTV(
        id: HardwareID.uuid(Announcement.uuid),
        tvProtocol: .samsungTizen,
        host: tvHost
    )

    /// Only announcements and saved addresses lead to a TV: there is no sweep.
    private static var withoutSweep: DiscoveryService.Configuration {
        var configuration = DiscoveryService.Configuration.fast
        configuration.sweepDelay = .seconds(60)
        return configuration
    }

    private static func network(isAnswering: @escaping @Sendable () -> Bool = { true }) throws -> TestNetwork {
        var network = TestNetwork()
        network.interfaces = .small
        network.isMulticastEntitled = true
        network.http = try FreshInstallTests.samsungHTTP(isAnswering: isAnswering)
        return network
    }

    /// The TV at `tvHost` refuses every connection until `isUp()`, and so does the host `other`.
    private static func startingTV(
        other: String? = nil,
        isUp: @escaping @Sendable () -> Bool
    ) throws -> FakeHTTPClient {
        let json = try BrandAnswers.samsungJSON()
        return FakeHTTPClient { request in
            let host = request.url.host
            guard host == tvHost || host == other else { throw TransportError.connectionFailed }
            guard host == tvHost, isUp(), request.url.port == 8001 else { throw TransportError.connectionRefused }
            return HTTPResponse(status: 200, body: json)
        }
    }

    // MARK: - Found by its announcement

    @Test func anAnnouncementLeadsToTheTV() async throws {
        let network = try Self.network()
        let tv = AnnouncingTV(Announcement.samsung(), on: network.announcements)
        defer { tv.stop() }
        let recorder = SnapshotRecorder(network.service(Self.withoutSweep).discover())
        defer { recorder.stop() }

        let found = await recorder.wait(timeout: .seconds(20)) { !$0.devices.isEmpty }
        #expect(found?.devices.map(\.host) == [Self.tvHost])
        #expect(found?.results.first?.sources == [.unicastProbe])
        #expect(found?.unreachableTVs == [])
        #expect(network.streams.requests.isEmpty)
    }

    /// Without the entitlement iOS delivers nothing, so there is no point in listening.
    @Test func nobodyListensWithoutTheEntitlement() async throws {
        var network = try Self.network()
        network.isMulticastEntitled = false
        let saved = TVDevice(tvProtocol: .samsungTizen, name: "Den", host: Self.tvHost)
        let recorder = SnapshotRecorder(network.service(Self.withoutSweep).discover(knownDevices: [saved]))
        defer { recorder.stop() }

        #expect(await recorder.wait(timeout: .seconds(20)) { !$0.devices.isEmpty } != nil)
        #expect(network.announcements.isUntouched)
    }

    /// The socket may not open, for example while iOS asks for local network access.
    @Test func aListenerThatDoesNotOpenIsTriedAgain() async throws {
        var network = try Self.network()
        network.announcements = FakeAnnouncements(failedOpenings: 2)
        let tv = AnnouncingTV(Announcement.samsung(), on: network.announcements)
        defer { tv.stop() }
        let recorder = SnapshotRecorder(network.service(Self.withoutSweep).discover())
        defer { recorder.stop() }

        #expect(await recorder.wait(timeout: .seconds(20)) { !$0.devices.isEmpty } != nil)
    }

    /// A device that invents TVs does not keep the scan busy: only the first 32 addresses are asked.
    @Test func inventedTVsAreNotAllAsked() async throws {
        var network = try Self.network { false }
        network.interfaces = TestInterfaces()
        let http = network.http
        let announcements = network.announcements
        let recorder = SnapshotRecorder(network.service(Self.withoutSweep).discover())
        defer { recorder.stop() }

        #expect(await eventually(timeout: .seconds(20)) { !announcements.networks.isEmpty })
        for number in 100..<200 {
            let uuid = "00000\(number)-0000-4000-8000-000000000000"
            announcements.send(Announcement.samsung(uuid: uuid, from: "192.168.1.\(number)"))
        }
        let limit = AnnouncedTVs.maximumCount
        let askedHosts = { Set(http.requests.compactMap(\.url.host)).count }
        #expect(await eventually(timeout: .seconds(20)) { askedHosts() >= limit })
        #expect(await recorder.wait(timeout: .seconds(20)) { $0.unreachableTVs.count == limit } != nil)
        #expect(askedHosts() == limit)
    }

    /// The listener follows the device to another network, where the last one's TVs do not count, and
    /// closes with the scan.
    @Test func theListenerFollowsTheNetwork() async throws {
        let network = try Self.network { false }
        let interfaces = network.interfaces
        let announcements = network.announcements
        let tv = AnnouncingTV(Announcement.samsung(), on: announcements)
        defer { tv.stop() }
        let recorder = SnapshotRecorder(network.service(Self.withoutSweep).discover())
        defer { recorder.stop() }

        #expect(await recorder.wait(timeout: .seconds(20)) { !$0.unreachableTVs.isEmpty } != nil)
        let otherNetwork = NetworkInterface(name: "en0", address: "10.0.0.2", netmask: "255.255.255.224")
        interfaces.set([otherNetwork])
        #expect(await eventually(timeout: .seconds(20)) { announcements.networks == [otherNetwork] })
        #expect(await recorder.wait(timeout: .seconds(20)) { $0.unreachableTVs.isEmpty } != nil)
        recorder.stop()
        #expect(await eventually(timeout: .seconds(20)) { announcements.networks.isEmpty })
    }

    // MARK: - Unreachable

    /// The TV of issue #28: it is on, but no connection gets through. It is asked with every
    /// announcement, so it is found the moment that changes.
    @Test func aTVThatAnswersNothingIsUnreachableUntilItAnswers() async throws {
        let isReachable = TestFlag()
        let network = try Self.network { isReachable.isSet }
        let http = network.http
        let tv = AnnouncingTV(Announcement.samsung(), on: network.announcements)
        defer { tv.stop() }
        let recorder = SnapshotRecorder(network.service(Self.withoutSweep).discover())
        defer { recorder.stop() }

        let silent = await recorder.wait(timeout: .seconds(20)) { !$0.unreachableTVs.isEmpty }
        #expect(silent?.unreachableTVs == [Self.unreachable])
        #expect(silent?.results.isEmpty == true)
        #expect(silent?.access == .undetermined)
        let asked = http.requests.count
        #expect(await eventually(timeout: .seconds(20)) { http.requests.count >= asked + 3 })
        isReachable.set()
        let found = await recorder.wait(timeout: .seconds(20)) { !$0.devices.isEmpty }
        #expect(found?.unreachableTVs == [])
    }

    /// A saved TV is named, also when its address changed.
    @Test func anUnreachableSavedTVIsNamed() async throws {
        let network = try Self.network { false }
        let id = HardwareID.uuid(Announcement.uuid)
        let saved = TVDevice(tvProtocol: .samsungTizen, name: "Den", host: "192.168.1.25", hardwareIDs: [id])
        let tv = AnnouncingTV(Announcement.samsung(), on: network.announcements)
        defer { tv.stop() }
        let recorder = SnapshotRecorder(network.service(Self.withoutSweep).discover(knownDevices: [saved]))
        defer { recorder.stop() }

        let silent = await recorder.wait(timeout: .seconds(20)) { !$0.unreachableTVs.isEmpty }
        var expected = Self.unreachable
        expected.knownDevice = saved
        #expect(silent?.unreachableTVs == [expected])
    }

    @Test(arguments: [true, false])
    func aTVThatIsSwitchedOffLeavesTheList(saysGoodbye: Bool) async throws {
        let network = try Self.network { false }
        let tv = AnnouncingTV(Announcement.samsung(), on: network.announcements)
        defer { tv.stop() }
        var configuration = Self.withoutSweep
        if !saysGoodbye {
            configuration.announcementLifetime = .seconds(1)
        }
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        #expect(await recorder.wait(timeout: .seconds(20)) { !$0.unreachableTVs.isEmpty } != nil)
        await tv.switchOff()
        if saysGoodbye {
            network.announcements.send(Announcement.samsung(type: "down"))
        }
        #expect(await recorder.wait(timeout: .seconds(20)) { $0.unreachableTVs.isEmpty } != nil)
    }

    /// While iOS blocks the app, no TV can answer, so none is to blame.
    @Test func noTVIsUnreachableWhileIOSBlocksTheApp() async throws {
        let isOpen = TestFlag()
        var network = try Self.network { false }
        network.connectionChecker = FakeConnectionChecker { _ in isOpen.isSet ? .silent : .blocked }
        let http = network.http
        let tv = AnnouncingTV(Announcement.samsung(), on: network.announcements)
        defer { tv.stop() }
        let recorder = SnapshotRecorder(network.service(Self.withoutSweep).discover())
        defer { recorder.stop() }

        #expect(await recorder.wait(timeout: .seconds(20)) { $0.access == .denied } != nil)
        let asked = http.requests.count
        #expect(await eventually(timeout: .seconds(20)) { http.requests.count >= asked + 10 })
        let blocked = await recorder.wait { _ in true }
        #expect(blocked?.access == .denied)
        #expect(blocked?.unreachableTVs == [])
        isOpen.set()
        let open = await recorder.wait(timeout: .seconds(20)) { !$0.unreachableTVs.isEmpty }
        #expect(open?.access == .undetermined)
    }

    // MARK: - Starting up

    /// A TV that is starting up refuses connections at first (samsung.md §14.1). It is not unreachable,
    /// and it is asked again and again, also when it does not announce itself meanwhile.
    @Test func aTVThatRefusesIsAskedUntilItIsUp() async throws {
        let isUp = TestFlag()
        var network = try Self.network()
        network.http = try Self.startingTV { isUp.isSet }
        let http = network.http
        let tv = AnnouncingTV(Announcement.samsung(), on: network.announcements)
        defer { tv.stop() }
        var configuration = Self.withoutSweep
        configuration.startupRetryInterval = .milliseconds(100)
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        #expect(await eventually(timeout: .seconds(20)) { !http.requests.isEmpty })
        await tv.switchOff()
        let asked = http.requests.count
        #expect(await eventually(timeout: .seconds(20)) { http.requests.count >= asked + 10 })
        let refused = await recorder.wait { _ in true }
        #expect(refused?.access == .granted)
        #expect(refused?.unreachableTVs == [])
        isUp.set()
        let found = await recorder.wait(timeout: .seconds(20)) { !$0.devices.isEmpty }
        #expect(found?.devices.map(\.host) == [Self.tvHost])
    }

    /// The same for a saved TV at its last address. Once it is found elsewhere, nobody asks there any more.
    @Test func aSavedTVsAddressThatRefusesIsAskedUntilTheTVIsFound() async throws {
        let isUp = TestFlag()
        let lastHost = "192.168.1.25"
        var network = try Self.network()
        network.http = try Self.startingTV(other: lastHost) { isUp.isSet }
        let http = network.http
        let id = HardwareID.uuid(Announcement.uuid)
        let saved = TVDevice(tvProtocol: .samsungTizen, name: "Den", host: lastHost, hardwareIDs: [id])
        var configuration = Self.withoutSweep
        configuration.startupRetryInterval = .milliseconds(100)
        let recorder = SnapshotRecorder(network.service(configuration).discover(knownDevices: [saved]))
        defer { recorder.stop() }

        let questions = { http.requests.filter { $0.url.host == lastHost }.count }
        #expect(await eventually(timeout: .seconds(20)) { questions() >= 6 })
        isUp.set()
        let tv = AnnouncingTV(Announcement.samsung(), on: network.announcements)
        defer { tv.stop() }
        let found = await recorder.wait(timeout: .seconds(20)) { !$0.devices.isEmpty }
        #expect(found?.devices.map(\.id) == [saved.id])
        #expect(found?.devices.map(\.host) == [Self.tvHost])
        let asked = questions()
        try await Task.sleep(for: .milliseconds(500))
        #expect(questions() <= asked + 2)  // one attempt, on both ports, may have been on its way
    }
}
