import RemoteCore
import Testing

@testable import Discovery

/// Whether a saved TV that does not answer is on (`AnnouncementPresence`).
@Suite("Presence")
struct PresenceTests {
    private static let saved = TVDevice(
        tvProtocol: .samsungTizen,
        name: "Den",
        host: Announcement.tvHost,
        hardwareIDs: [HardwareID.uuid(Announcement.uuid)]
    )

    private static func presence(
        of announcements: FakeAnnouncements,
        on interfaces: TestInterfaces = .small,
        isMulticastEntitled: Bool = true,
        listeningTime: Duration = .seconds(60)
    ) -> AnnouncementPresence {
        AnnouncementPresence(
            interfaces: interfaces,
            isMulticastEntitled: isMulticastEntitled,
            listeningTime: listeningTime,
            makeChannel: { try announcements.open(on: $0) }
        )
    }

    /// The answer about `saved` while `announcement` comes every 50 ms. Long before the listening time
    /// is over, and nobody listens any more.
    private static func answer(to announcement: ReceivedDatagram) async -> Bool {
        let announcements = FakeAnnouncements()
        let tv = AnnouncingTV(announcement, on: announcements)
        defer { tv.stop() }
        let clock = ContinuousClock()
        let start = clock.now
        let isAnnouncing = await presence(of: announcements).isAnnouncing(saved)
        #expect(clock.now - start < .seconds(30))
        #expect(announcements.networks.isEmpty)
        return isAnnouncing
    }

    @Test func aTVThatAnnouncesItselfIsOn() async {
        #expect(await Self.answer(to: Announcement.samsung()))
        // It has a new address now.
        #expect(await Self.answer(to: Announcement.samsung(from: "192.168.1.25")))
    }

    @Test func aTVThatSaysGoodbyeIsNotOn() async {
        #expect(await Self.answer(to: Announcement.samsung(type: "down")) == false)
    }

    /// The announcement of another TV says nothing about this one, not even from its old address.
    @Test func anotherTVIsNotThisOne() async {
        let announcements = FakeAnnouncements()
        let other = AnnouncingTV(Announcement.samsung(uuid: "0000-0001"), on: announcements)
        defer { other.stop() }
        let presence = Self.presence(of: announcements, listeningTime: .milliseconds(300))
        #expect(await presence.isAnnouncing(Self.saved) == false)
        #expect(announcements.networks.isEmpty)
    }

    /// Only Samsung TVs are known to announce themselves.
    @Test(arguments: [TVProtocol.lgWebOS, .rokuECP, .androidTVRemote])
    func otherBrandsAreNeverHeard(_ tvProtocol: TVProtocol) async {
        let device = TVDevice(tvProtocol: tvProtocol, name: "Den", host: Announcement.tvHost)
        let announcements = FakeAnnouncements()
        #expect(await Self.presence(of: announcements).isAnnouncing(device) == false)
        #expect(announcements.isUntouched)
        #expect(await AnnouncementPresence.live(isMulticastEntitled: true).isAnnouncing(device) == false)
    }

    /// Without the entitlement, without a network and when the socket does not open: at once.
    @Test func withoutAListenerTheAnswerIsNo() async {
        let announcements = FakeAnnouncements(failedOpenings: 1)
        let notEntitled = Self.presence(of: announcements, isMulticastEntitled: false)
        #expect(await notEntitled.isAnnouncing(Self.saved) == false)
        let offline = Self.presence(of: announcements, on: TestInterfaces([]))
        #expect(await offline.isAnnouncing(Self.saved) == false)
        #expect(await Self.presence(of: announcements).isAnnouncing(Self.saved) == false)
        #expect(announcements.isUntouched)
    }

    @Test func cancellingEndsTheListening() async {
        let announcements = FakeAnnouncements()
        let presence = Self.presence(of: announcements)
        let clock = ContinuousClock()
        let start = clock.now
        let question = Task { await presence.isAnnouncing(Self.saved) }
        #expect(await eventually { !announcements.networks.isEmpty })
        question.cancel()
        #expect(await question.value == false)
        #expect(announcements.networks.isEmpty)
        #expect(clock.now - start < .seconds(30))
    }
}
