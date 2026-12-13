#if canImport(Network) && canImport(Security)
import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import AndroidTVRemote

/// End to end against the mock TV on this Mac, with Network.framework TLS and a Keychain client
/// certificate. Start the mock with a fixed nonce, so the test knows the code it shows:
/// `node tools/mock-tvs/androidtv/server.mjs --nonce a1b2`, then run
/// `TELEMOTE_INTEGRATION=1 swift test --package-path ios/Packages/Protocols --filter MockTVIntegrationTests`.
@Suite(
    "Android TV against the mock TV",
    .enabled(if: ProcessInfo.processInfo.environment["TELEMOTE_INTEGRATION"] == "1"),
    .timeLimit(.minutes(1))
)
struct MockTVIntegrationTests {
    /// The mock's pairing nonce (`--nonce a1b2`).
    static let nonce: [UInt8] = [0xA1, 0xB2]
    static let serverCertificate = "tools/mock-tvs/androidtv/certs/server-a.cert.pem"

    /// Types the code the mock shows: the check byte from both certificates, then the fixed nonce.
    final class MockTVPairing: PairingInteraction {
        let identities: any ClientIdentityProviding

        init(identities: any ClientIdentityProviding) {
            self.identities = identities
        }

        func show(_ prompt: PairingPrompt) async {}

        func requestCode(_ format: CodeFormat, attempt: Int) async throws -> String {
            let client = try await identities.identity(
                label: AndroidTVRemoteAdapter.clientIdentityLabel,
                commonName: "Telemote"
            )
            let alpha = try PairingSecret.alpha(
                clientCertificate: client.certificateDER,
                serverCertificate: Fixtures.pemCertificate(MockTVIntegrationTests.serverCertificate),
                nonce: MockTVIntegrationTests.nonce
            )
            let checkByte = try #require(alpha.first)
            return Hex.string([checkByte] + MockTVIntegrationTests.nonce)
        }

        func finish() async {}
    }

    @Test func pairsControlsAndReconnects() async throws {
        let identities = KeychainClientIdentityProvider(
            accessGroup: nil,
            labelPrefix: "app.telemote.integration.",
            usesDataProtectionKeychain: false
        )
        let store = InMemoryCredentialStore()
        let dependencies = AdapterDependencies(
            webSockets: FakeWebSocketConnector { _ in throw TransportError.unsupportedOnThisPlatform },
            http: FakeHTTPClient { _ in throw TransportError.unsupportedOnThisPlatform },
            streams: NWStreamConnector(),
            datagrams: FakeDatagramSender(),
            clientIdentities: identities,
            credentials: store,
            clientName: "Telemote"
        )
        let device = TVDevice(tvProtocol: .androidTVRemote, name: "Mock TV", host: "127.0.0.1", port: 6_466)
        let controller = AndroidTVRemoteAdapter.makeController(for: device, dependencies: dependencies)

        try await controller.connect(pairing: MockTVPairing(identities: identities))
        let state = await controller.state
        #expect(state.connection == .connected)
        #expect(state.capabilities.isSuperset(of: [.dpad, .keyboard, .appLaunch, .volume]))
        let stored = try await store.credentials(for: device.id)
        #expect(stored?.pinnedCertificateSHA256 != nil)

        try await controller.perform(.launchApp(id: "com.google.android.youtube.tv", deepLink: nil))
        await eventually { await controller.state.foregroundAppID == "com.google.android.youtube.tv" }
        if let before = state.volume?.level, before < 100 {
            try await controller.perform(.key(.volumeUp, .tap))
            await eventually { await controller.state.volume?.level != before }
        }
        // Without VOICE the mock's SEARCH key opens a search field.
        try await controller.perform(.key(.search, .tap))
        await eventually { await controller.state.isTextInputFocused }
        try await controller.perform(.text("stranger"))
        await controller.disconnect()
        #expect(await controller.state.connection == .disconnected)

        // Stored credentials: a new controller connects without pairing, with the pinned certificate.
        let again = AndroidTVRemoteAdapter.makeController(for: device, dependencies: dependencies)
        try await again.connect(pairing: nil)
        #expect(await again.state.connection == .connected)
        await again.disconnect()
        try? await identities.deleteIdentity(label: AndroidTVRemoteAdapter.clientIdentityLabel)
    }
}
#endif
