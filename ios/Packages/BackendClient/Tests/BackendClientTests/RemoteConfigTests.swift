import Foundation
import Testing
import Transport
import TransportTesting

@testable import BackendClient

@Suite struct RemoteConfigTests {
    /// The documented shape, plus retired (`freeTier`, `paywall`) and unknown keys.
    private static let document = """
        {"minimumAppVersion":"0.1.0","freeWindowHours":24,"freeTier":{"maxTVs":1},\
        "paywall":{"placement":"after_first_session"},\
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
        #expect(first.config.freeWindowHours == 24)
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

    static let invalidHours = [
        #"{"freeWindowHours":721}"#,
        #"{"freeWindowHours":-1}"#,
        #"{"freeWindowHours":"24"}"#,
        #"{"freeWindowHours":24.5}"#,
        #"{"freeWindowHours":null}"#,
    ]

    @Test(arguments: RemoteConfigTests.invalidHours)
    func anInvalidFreeWindowIsDropped(json: String) throws {
        let config = try JSONDecoder().decode(RemoteConfig.self, from: Data(json.utf8))
        #expect(config.freeWindowHours == nil)
    }

    @Test func theFreeWindowRangeIsInclusive() throws {
        let none = try JSONDecoder().decode(RemoteConfig.self, from: Data(#"{"freeWindowHours":0}"#.utf8))
        let longest = try JSONDecoder().decode(RemoteConfig.self, from: Data(#"{"freeWindowHours":720}"#.utf8))
        #expect(none.freeWindowHours == 0)
        #expect(longest.freeWindowHours == 720)
    }

    @Test func snapshotsRoundTripThroughJSON() throws {
        let snapshot = RemoteConfigSnapshot(config: RemoteConfig(freeWindowHours: 24), etag: "abc")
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
