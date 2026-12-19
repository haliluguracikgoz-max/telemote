import RemoteCore
import Testing

@testable import Discovery

/// TVs that announce themselves on the network (issue #28).
@Suite("Announcements")
struct AnnouncementTests {
    /// Only Samsung TVs are known to announce themselves.
    @Test(arguments: [TVProtocol.lgWebOS, .rokuECP, .androidTVRemote])
    func otherTVsAreNeverHeard(_ tvProtocol: TVProtocol) async {
        let device = TVDevice(tvProtocol: tvProtocol, name: "Den", host: "192.168.1.20")
        #expect(await AnnouncementPresence.live(isMulticastEntitled: true).isAnnouncing(device) == false)
    }
}
