import Foundation
import Testing
import Transport
import TransportTesting

@testable import BackendClient

@Suite struct ConfigurationTests {
    @Test func readsTheInfoDictionary() throws {
        let info: [String: Any] = [
            "TMAPIBaseURL": "https://api-production.example.app",
            "CFBundleShortVersionString": "0.1.0",
            "CFBundleVersion": "7",
        ]
        let configuration = try #require(BackendConfiguration(infoDictionary: info))
        #expect(configuration.baseURL.absoluteString == "https://api-production.example.app")
        #expect(configuration.appVersion == "0.1.0")
        #expect(configuration.build == "7")
        #expect(configuration.platform == "ios")
    }

    static let unsafeBaseURLs = [
        "$(API_BASE_URL)", "", "http://api.example.app", "ftp://api.example.app", "https://", "https://a.app/?x=1",
    ]

    @Test(arguments: ConfigurationTests.unsafeBaseURLs)
    func rejectsUnsafeBaseURLs(text: String) {
        #expect(BackendConfiguration(infoDictionary: ["TMAPIBaseURL": text]) == nil)
    }

    @Test func allowsPlainHTTPOnlyToThisMachine() {
        #expect(BackendConfiguration(infoDictionary: ["TMAPIBaseURL": "http://localhost:3000"]) != nil)
        #expect(BackendConfiguration(infoDictionary: ["TMAPIBaseURL": "http://127.0.0.1:3000"]) != nil)
        #expect(BackendConfiguration(infoDictionary: [:]) == nil)
    }
}
