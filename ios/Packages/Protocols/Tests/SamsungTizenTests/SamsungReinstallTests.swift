import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import SamsungTizen

/// Pair once across a reinstall (#29, docs/protocols/samsung.md §4.2). A reinstall erases the saved
/// TVs but keeps the Keychain. Discovery then finds the TV under a new id, and nothing is stored
/// under that id (#28). The identity the repository kept leads back to the old id. Under that id
/// the adapter finds the token and the pinned certificate, so the TV is not asked again.
@Suite("Samsung: the same TV after a reinstall", .timeLimit(.minutes(1)))
struct SamsungReinstallTests {
    /// Every year that keeps a token for port 8002. 2016 sets pair by name on port 8001 and keep no
    /// secret (§4.1).
    static let tokenYears = SamsungSourceKeyTests.years.filter { $0.credentials.token != nil }

    /// The Keychain, which a reinstall keeps: the TVs' secrets and the identities of the saved TVs.
    private let keychain = InMemoryCredentialStore()
    private let identities = InMemoryDeviceIdentityIndex()

    @Test(arguments: tokenYears)
    func aReaddedTVConnectsWithItsTokenAndAsksNothing(_ year: SamsungModelYear) async throws {
        let pairedID = try await pairInFirstInstallation(year)
        let stored = try await keychain.credentials(for: pairedID)
        #expect(stored?.token == SamsungTestTV.token)

        // After the reinstall, discovery finds the TV under a new id with nothing stored (#28).
        let foundAgain = try Self.discovered(year.info)
        #expect(try await keychain.credentials(for: foundAgain.id) == nil)
        let remembered = try await installApp().rememberedID(for: foundAgain)
        #expect(remembered == pairedID)

        // The app adds the TV under its old id (#29). The adapter sends the token and holds the TV
        // to the certificate it showed when it was paired.
        var readded = foundAgain
        readded.id = try #require(remembered)
        let tv = try SamsungTestTV(info: year.info, device: readded, keychain: keychain)
        try await tv.connectPaired(fixture: year.handshake, pairing: tv.pairing)
        #expect(await tv.controller.state.connection == .connected)
        let withToken = ChannelURL.secure + "&token=" + SamsungTestTV.token
        #expect(tv.connector.requests.map(\.url.absoluteString) == [withToken])
        let request = try #require(tv.connector.requests.first)
        #expect(request.trust == .trustOnFirstUse(pinnedSHA256: SamsungTestTV.certificate.sha256))
        #expect(await tv.pairing.prompts.isEmpty)
        #expect(try await tv.storedCredentials() == stored)
    }

    /// A set may report another MAC address after it moves between Wi-Fi and Ethernet (§12 item 6).
    /// Its UUID alone still leads back.
    @Test func anotherMACAddressStillLeadsBack() async throws {
        let year = try #require(Self.tokenYears.first { $0.info == "rest-device-info-2020" })
        let pairedID = try await pairInFirstInstallation(year)

        var foundAgain = try Self.discovered(year.info)
        foundAgain.macAddress = MACAddress("02:00:00:65:43:21")
        let remembered = try await installApp().rememberedID(for: foundAgain)
        #expect(remembered == pairedID)
    }

    /// The first installation: discovery finds the TV and the user chooses Allow on the TV. The app
    /// then saves the TV, followed by what the TV reported about itself (`AppModel.pairingSucceeded`,
    /// then the session's refresh). Returns the TV's id.
    private func pairInFirstInstallation(_ year: SamsungModelYear) async throws -> DeviceID {
        let tv = try SamsungTestTV(info: year.info, device: Self.discovered(year.info), keychain: keychain)
        let controller = tv.controller
        let pairing = tv.pairing
        let connect = try SamsungFixtures.tvFrame("ws-connect-token-new", event: "ms.channel.connect")
        let task = Task { try await controller.connect(pairing: pairing) }
        let socket = try await tv.socket()
        try await tv.waitForSleepers(1)
        tv.clock.advance(by: SamsungTiming.promptShown)
        try await tv.waitForConnection(.pairing(.acceptOnTV))
        socket.receive(.text(connect))
        try await tv.finish(task)
        #expect(await pairing.prompts == [.acceptOnTV])

        let repository = installApp()
        let saved = try await repository.save(controller.device)
        let reported = try #require(await controller.refreshedDevice())
        try await repository.refresh(reported)
        // The app is deleted, and its connection ends with it.
        await controller.disconnect()
        return saved.id
    }

    /// A new installation of the app: an empty TV list, and the Keychain as it was.
    private func installApp() -> DeviceRepository {
        DeviceRepository(store: InMemoryDeviceStore(), credentials: keychain, identities: identities)
    }

    /// The TV as discovery reports it from the device info in fixture `info`, under a new id.
    /// Discovery's `CandidateFactory.samsung` records `device.id` (`uuid:<UUID>`) lower-cased as a
    /// hardware id, along with the Wi-Fi MAC address.
    static func discovered(_ info: String) throws -> TVDevice {
        let device = try SamsungFixtures.load(info)["exchanges"]?[0]?["response"]?["json"]?["device"]
        guard let uuid = device?["id"]?.stringValue, uuid.hasPrefix("uuid:"),
            let macText = device?["wifiMac"]?.stringValue, let mac = MACAddress(macText)
        else { throw FixtureError(description: "no uuid or Wi-Fi MAC address in \(info)") }
        return TVDevice(
            tvProtocol: .samsungTizen,
            name: "Test TV",
            host: SamsungTestTV.host,
            macAddress: mac,
            hardwareIDs: [uuid.lowercased()]
        )
    }
}
