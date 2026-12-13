import Foundation
import Testing
import Transport
import TransportTesting

@testable import BackendClient

@Suite struct RemoteConfigTests {
    private static let document = """
        {"minimumAppVersion":"0.1.0","freeTier":{"maxTVs":1,"maxMacros":"two"},\
        "paywall":{"placement":"after_first_session","variant":"default"},\
        "killSwitches":{"samsung":false,"lg":true,"newBrand":false},\
        "features":{"aiAssistant":true,"casting":false,"mirroring":"yes"},"future":{"x":1}}
        """

    @Test func decodesLenientlyAndRevalidatesWithTheETag() async throws {
        let http = FakeHTTPClient { request in
            if request.headers["If-None-Match"] == #""v1""# {
                return HTTPResponse(status: 304, headers: ["etag": #""v1""#])
            }
            return HTTPResponse(status: 200, headers: ["etag": #""v1""#], body: Data(Self.document.utf8))
        }
        let client = Fixture.client(http: http)

        let first = try await client.remoteConfig()

        #expect(first.etag == #""v1""#)
        #expect(first.config.minimumAppVersion == "0.1.0")
        #expect(first.config.freeTier == ["maxTVs": 1])
        #expect(first.config.maxFreeTVs == 1)
        #expect(first.config.paywallPlacement == "after_first_session")
        #expect(first.config.paywallVariant == "default")
        #expect(first.config.isKillSwitchOn("lg"))
        #expect(!first.config.isKillSwitchOn("samsung"))
        #expect(!first.config.isKillSwitchOn("unknown"))
        #expect(first.config.isFeatureEnabled("aiAssistant"))
        #expect(!first.config.isFeatureEnabled("mirroring"))
        let request = try #require(http.requests.first)
        let components = try #require(URLComponents(url: request.url, resolvingAgainstBaseURL: false))
        #expect(components.path == "/v1/config")
        let expectedQuery = [
            URLQueryItem(name: "platform", value: "ios"),
            URLQueryItem(name: "appVersion", value: "1.2.3"),
        ]
        #expect(components.queryItems == expectedQuery)
        #expect(request.headers["Authorization"] == nil)

        let second = try await client.remoteConfig(previous: first)

        #expect(second == first)
        #expect(http.requests.last?.headers["If-None-Match"] == #""v1""#)
    }

    @Test func aMissingDocumentFallsBackToDefaults() throws {
        let config = try JSONDecoder().decode(RemoteConfig.self, from: Data("{}".utf8))
        #expect(config == RemoteConfig())
        #expect(!config.requiresUpdate(appVersion: "0.1.0"))
    }

    @Test func snapshotsRoundTripThroughJSON() throws {
        let snapshot = RemoteConfigSnapshot(config: RemoteConfig(freeTier: ["maxTVs": 1]), etag: "abc")
        let data = try JSONEncoder().encode(snapshot)
        #expect(try JSONDecoder().decode(RemoteConfigSnapshot.self, from: data) == snapshot)
    }

    @Test func appVersionsCompareNumerically() throws {
        #expect(AppVersion("0.1.0") == AppVersion("0.1"))
        #expect(AppVersion("1") == AppVersion("1.0.0"))
        let older = try #require(AppVersion("0.9.9"))
        let newer = try #require(AppVersion("0.10"))
        #expect(older < newer)
        #expect(AppVersion("1.a") == nil)
        #expect(AppVersion("1.2.3.4") == nil)
        #expect(AppVersion("") == nil)
        #expect(AppVersion("1..2") == nil)
        #expect(RemoteConfig(minimumAppVersion: "0.2.0").requiresUpdate(appVersion: "0.1.9"))
        #expect(!RemoteConfig(minimumAppVersion: "0.2.0").requiresUpdate(appVersion: "0.2"))
        #expect(!RemoteConfig(minimumAppVersion: "garbage").requiresUpdate(appVersion: "0.1"))
    }
}
