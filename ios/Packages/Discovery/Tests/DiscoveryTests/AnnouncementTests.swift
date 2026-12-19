import Foundation
import RemoteCore
import Testing

@testable import Discovery

/// What a Samsung TV announces (samsung.md §2).
enum Announcement {
    /// The TV of the 2020 fixture, as in its device info (`BrandAnswers.samsungJSON`).
    static let uuid = "687c3c28-b68e-4a1d-9e6b-53f30b319fee"
    static let tvHost = FreshInstallTests.tvHost

    static func samsung(
        type: String = "alive",
        uuid: String = Announcement.uuid,
        from host: String = Announcement.tvHost
    ) -> ReceivedDatagram {
        let service = "http://\(host):8001"
        let json = """
            {"data":{"v1":{"uri":"\(service)/ms/1.0/"},"v2":{"uri":"\(service)/api/v2/"}},"remote":"1.0",\
            "sid":"uuid:\(uuid)","ttl":8000,"type":"\(type)"}
            """
        return ReceivedDatagram(payload: Data(json.utf8), host: host, port: 8001)
    }
}

/// TVs that announce themselves on the network (issue #28). Announcements come from anybody there, so
/// only a whole and consistent one counts.
@Suite("Announcements")
struct AnnouncementTests {
    private static func read(_ payload: Data, from host: String = Announcement.tvHost) -> SamsungAnnouncement? {
        let datagram = ReceivedDatagram(payload: payload, host: host, port: 8001)
        return SamsungAnnouncement(datagram, on: TestInterfaces.homeWiFi)
    }

    /// An announcement with one more member: `depth` arrays inside each other.
    private static func nested(_ depth: Int) -> Data {
        let arrays = String(repeating: "[", count: depth) + String(repeating: "]", count: depth)
        return Data("{\"x\":\(arrays),".utf8) + Announcement.samsung().payload.dropFirst()
    }

    @Test(arguments: ["alive", "up", "down"])
    func readsWhatATVAnnounces(_ type: String) throws {
        let datagram = Announcement.samsung(type: type)
        let announcement = try #require(SamsungAnnouncement(datagram, on: TestInterfaces.homeWiFi))
        #expect(announcement.host == Announcement.tvHost)
        #expect(announcement.uuid == Announcement.uuid)
        #expect(announcement.isGoodbye == (type == "down"))
    }

    /// Every combination of good and bad parts: one bad part spoils the message.
    @Test func everyPartHasToBeRight() {
        let types = ["\"alive\"": true, "\"up\"": true, "\"discover\"": false, "\"ALIVE\"": false, "1": false]
        let ids = [
            "\"uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee\"": true, "\"687C3C28-B68E-4A1D-9E6B-53F30B319FEE\"": true,
            "\"uuid:Den TV\"": false, "\"\"": false, "null": false,
        ]
        let locations = [
            "\"http://192.168.1.20:8001/api/v2/\"": true, "\"http://192.168.1.20/\"": true,
            "\"http://192.168.1.21:8001/api/v2/\"": false, "\"https://192.168.1.20:8002/api/v2/\"": false,
            "\"http://user@192.168.1.20:8001/\"": false, "\"http://example.com/\"": false, "\"\"": false, "7": false,
        ]
        for (type, isTypeRight) in types {
            for (id, isIDRight) in ids {
                for (location, isLocationRight) in locations {
                    let json = "{\"data\":{\"v2\":{\"uri\":\(location)}},\"sid\":\(id),\"type\":\(type)}"
                    let isAccepted = Self.read(Data(json.utf8)) != nil
                    #expect(isAccepted == (isTypeRight && isIDRight && isLocationRight), "\(json)")
                }
            }
        }
    }

    /// A TV that goes off has no service to point at any more. One that does must still point at itself.
    @Test func aGoodbyeNeedsNoAddress() {
        let id = "\"sid\":\"uuid:\(Announcement.uuid)\""
        #expect(Self.read(Data("{\(id),\"type\":\"down\"}".utf8))?.isGoodbye == true)
        #expect(Self.read(Data("{\(id),\"type\":\"alive\"}".utf8)) == nil)
        let elsewhere = "\"data\":{\"v2\":{\"uri\":\"http://192.168.1.21:8001/api/v2/\"}}"
        #expect(Self.read(Data("{\(elsewhere),\(id),\"type\":\"down\"}".utf8)) == nil)
    }

    @Test(arguments: ["192.168.2.20", "10.0.0.20", "8.8.8.8", "127.0.0.1", "", "fe80::1"])
    func onlyTheOwnNetworkCounts(_ host: String) {
        let datagram = Announcement.samsung(from: host)
        #expect(SamsungAnnouncement(datagram, on: TestInterfaces.homeWiFi) == nil)
    }

    @Test func sizeAndDepthAreLimited() {
        let payload = Announcement.samsung().payload
        let limit = SamsungAnnouncement.maximumDatagramBytes
        let fitting = payload + Data(repeating: 0x20, count: limit - payload.count)
        #expect(Self.read(fitting) != nil)
        #expect(Self.read(fitting + Data([0x20])) == nil)
        #expect(Self.read(Data(repeating: 0x7B, count: 65_507)) == nil)
        #expect(Self.read(Self.nested(7)) != nil)
        #expect(Self.read(Self.nested(8)) == nil)
    }

    @Test func aCutAnnouncementIsNone() {
        let payload = Announcement.samsung().payload
        let accepted = payload.indices.filter { Self.read(payload.prefix($0)) != nil }
        #expect(accepted.isEmpty)
    }

    /// Whatever is read from changed and random bytes names its sender and a plain UUID.
    @Test func anyInputKeepsTheGuarantees() async {
        var generator = SeededGenerator(seed: 0x5EED_0201)
        let payload = Announcement.samsung().payload
        var accepted = 0
        for _ in 0..<3_000 {
            await Task.yield()
            guard let announcement = Self.read(Mutator.mutate(payload, using: &generator)) else { continue }
            accepted += 1
            #expect(announcement.host == Announcement.tvHost)
            #expect(Guarantees.isCanonicalUUID(announcement.uuid))
        }
        #expect(accepted > 0)
        for _ in 0..<1_000 {
            await Task.yield()
            let announcement = Self.read(Mutator.randomBytes(maximumCount: 300, using: &generator))
            #expect(announcement == nil)
        }
    }

    /// A saved TV is known by its UUID, whatever its address is now. Only one that was saved without a
    /// UUID is known by its address.
    @Test func knowsASavedTVAgain() {
        let host = Announcement.tvHost
        let id = HardwareID.uuid(Announcement.uuid)
        let saved = TVDevice(tvProtocol: .samsungTizen, name: "Den", host: "192.168.1.30", hardwareIDs: [id])
        #expect(saved.isAnnounced(as: Announcement.uuid, at: host))
        let other = TVDevice(tvProtocol: .samsungTizen, name: "Den", host: host, hardwareIDs: ["uuid:0000-0001"])
        #expect(!other.isAnnounced(as: Announcement.uuid, at: host))
        let bare = TVDevice(tvProtocol: .samsungTizen, name: "Den", host: host, hardwareIDs: ["mac:02:00:00:00:00:01"])
        #expect(bare.isAnnounced(as: Announcement.uuid, at: host))
        #expect(!bare.isAnnounced(as: Announcement.uuid, at: "192.168.1.30"))
        let roku = TVDevice(tvProtocol: .rokuECP, name: "Den", host: host)
        #expect(!roku.isAnnounced(as: Announcement.uuid, at: host))
    }
}

/// Which TVs announce themselves, and since when.
@Suite("Announced TVs")
struct AnnouncedTVsTests {
    private static let wait = Duration.seconds(6)
    private let start = ContinuousClock.now

    private static func announcement(
        type: String = "alive",
        uuid: String = Announcement.uuid,
        from host: String = Announcement.tvHost
    ) throws -> SamsungAnnouncement {
        let datagram = Announcement.samsung(type: type, uuid: uuid, from: host)
        return try #require(SamsungAnnouncement(datagram, on: TestInterfaces.homeWiFi))
    }

    /// The TVs that have announced themselves for 6 s, `seconds` after the start.
    private func present(in tvs: AnnouncedTVs, after seconds: Double) -> [String] {
        tvs.present(for: Self.wait, at: start + .seconds(seconds)).map(\.uuid)
    }

    @Test func aTVIsPresentFromItsFirstAnnouncementUntilItFallsSilent() throws {
        var tvs = AnnouncedTVs(lifetime: .seconds(8))
        for second in [0, 2, 4, 6] {
            tvs.hear(try Self.announcement(), at: start + .seconds(second))
        }
        #expect(present(in: tvs, after: 5.9).isEmpty)
        #expect(present(in: tvs, after: 6) == [Announcement.uuid])
        #expect(present(in: tvs, after: 14) == [Announcement.uuid])
        #expect(present(in: tvs, after: 14.1).isEmpty)
    }

    @Test func aLongBreakStartsItsTimeOver() throws {
        var tvs = AnnouncedTVs(lifetime: .seconds(8))
        for second in [0, 9, 11, 13, 15] {
            tvs.hear(try Self.announcement(), at: start + .seconds(second))
        }
        #expect(present(in: tvs, after: 14.9).isEmpty)
        #expect(present(in: tvs, after: 15) == [Announcement.uuid])
    }

    @Test func aGoodbyeCountsFromTheTVOnly() throws {
        var tvs = AnnouncedTVs(lifetime: .seconds(60))
        tvs.hear(try Self.announcement(), at: start)
        tvs.hear(try Self.announcement(type: "down", from: "192.168.1.21"), at: start + .seconds(1))
        #expect(present(in: tvs, after: 6) == [Announcement.uuid])
        tvs.hear(try Self.announcement(type: "down"), at: start + .seconds(7))
        #expect(present(in: tvs, after: 8).isEmpty)
        // It may be back at this address after a restart.
        #expect(tvs.hosts == [Announcement.tvHost])
    }

    @Test func aNewAddressStartsItsTimeOver() throws {
        var tvs = AnnouncedTVs(lifetime: .seconds(60))
        tvs.hear(try Self.announcement(), at: start)
        tvs.hear(try Self.announcement(from: "192.168.1.30"), at: start + .seconds(5))
        #expect(present(in: tvs, after: 10).isEmpty)
        let hosts = tvs.present(for: Self.wait, at: start + .seconds(11)).map(\.host)
        #expect(hosts == ["192.168.1.30"])
        #expect(tvs.hosts == [Announcement.tvHost, "192.168.1.30"])
    }

    @Test func theTimeCanStartOver() throws {
        var tvs = AnnouncedTVs(lifetime: .seconds(60))
        tvs.hear(try Self.announcement(), at: start)
        tvs.startOver(at: start + .seconds(5))
        #expect(present(in: tvs, after: 10).isEmpty)
        #expect(present(in: tvs, after: 11) == [Announcement.uuid])
    }

    /// Somebody who invents TVs neither fills the memory nor pushes out a real one.
    @Test func theNumberOfTVsIsLimited() throws {
        var tvs = AnnouncedTVs(lifetime: .seconds(60))
        tvs.hear(try Self.announcement(), at: start)
        for number in 100..<200 {
            let uuid = "00000\(number)-0000-4000-8000-000000000000"
            tvs.hear(try Self.announcement(uuid: uuid, from: "192.168.1.\(number)"), at: start)
        }
        let uuids = present(in: tvs, after: 6)
        #expect(uuids.count == AnnouncedTVs.maximumCount)
        #expect(uuids.first == Announcement.uuid)
        #expect(tvs.hosts.count == AnnouncedTVs.maximumCount)
    }
}
