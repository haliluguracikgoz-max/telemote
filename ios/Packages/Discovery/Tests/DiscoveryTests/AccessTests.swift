import Foundation
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// What a scan tells about local network access, and what it does once connections get out (issue
/// #28).
@Suite("Local network access")
struct AccessTests {
    /// iOS can let Bonjour in and still block the app's connections, so a TV that only announces
    /// itself proves nothing.
    @Test func aBonjourServiceAloneIsNoProofOfAccess() async throws {
        var network = TestNetwork()
        network.bonjour = FakeBonjourBrowser(
            events: [.found(BonjourService(name: "Den TV", type: BonjourServiceType.androidTVRemote))],
            addresses: ["Den TV": ["192.168.1.40"]]
        )
        let recorder = SnapshotRecorder(network.service().discover())
        defer { recorder.stop() }

        let snapshot = try #require(await recorder.wait { !$0.devices.isEmpty })
        withKnownIssue("#28: a Bonjour service counts as proof of access") {
            #expect(snapshot.access == .undetermined)
        }
    }

    /// While iOS's prompt is up, every multicast search fails. That must not turn multicast off for
    /// the rest of the scan.
    @Test func multicastIsTriedAgainOnceConnectionsGetOut() async throws {
        let prompt = TestFlag()
        let bonjour = ScriptedBonjourBrowser()
        var network = TestNetwork()
        network.isMulticastEntitled = true
        network.bonjour = bonjour
        network.channel = FakeDatagramChannel(failsMulticast: !prompt.isSet)
        let recorder = SnapshotRecorder(network.service().discover())
        defer { recorder.stop() }

        // The first round fell back to unicast searches.
        let channel = network.channel
        #expect(await eventually { !channel.sent.isEmpty && bonjour.isBrowsing })
        prompt.set()
        bonjour.report(.found(FreshInstallTests.appleTV))
        let active = await recorder.wait(timeout: .seconds(5)) { $0.isMulticastActive }
        withKnownIssue("#28: one failed multicast round turns multicast off") {
            #expect(active != nil)
        }
    }
}
