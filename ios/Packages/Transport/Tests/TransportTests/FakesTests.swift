import Foundation
import Testing
import Transport
import TransportTesting

@Suite("Transport fakes")
struct FakesTests {
    @Test func webSocketFakeRecordsAndAnswers() async throws {
        let connection = FakeWebSocketConnection { message in
            guard case .text(let text) = message else { return [] }
            return [.text("echo:\(text)")]
        }
        try await connection.send(.text("ping"))
        var iterator = connection.messages.makeAsyncIterator()
        let reply = try await iterator.next()
        #expect(reply == .text("echo:ping"))
        #expect(connection.sentText == ["ping"])

        await connection.close()
        let end = try await iterator.next()
        #expect(end == nil)
        await #expect(throws: TransportError.closed) {
            try await connection.send(.text("late"))
        }
    }

    @Test func connectorRecordsRequests() async throws {
        let connection = FakeWebSocketConnection()
        let connector = FakeWebSocketConnector { _ in connection }
        let url = try #require(URL(string: "wss://192.168.1.20:8002/api/v2/channels/samsung.remote.control"))
        _ = try await connector.connect(WebSocketRequest(url: url, trust: .trustOnFirstUse(pinnedSHA256: nil)))
        #expect(connector.requests.map(\.url) == [url])
    }

    @Test func httpFakeEnforcesTheResponseLimit() async throws {
        let client = FakeHTTPClient { _ in HTTPResponse(status: 200, body: Data(count: 11)) }
        let url = try #require(URL(string: "http://192.168.1.30:8060/query/device-info"))
        await #expect(throws: TransportError.responseTooLarge) {
            try await client.send(HTTPRequest(url: url, maximumResponseBytes: 10))
        }
        #expect(client.requests.count == 1)
    }

    @Test func fixturesResolveFromTheRepositoryRoot() {
        #expect(FileManager.default.fileExists(atPath: Fixtures.url("CLAUDE.md").path))
    }
}

@Suite("Client identity fakes")
struct ClientIdentityFakesTests {
    @Test func identitiesAreCreatedOncePerLabelAndDeleted() async throws {
        let provider = FakeClientIdentityProvider { label, _ in
            FakeClientIdentity(certificateDER: Data(label.utf8))
        }
        let first = try await provider.identity(label: "tv-1", commonName: "Telemote")
        let again = try await provider.identity(label: "tv-1", commonName: "ignored")
        #expect(first.certificateDER == again.certificateDER)
        try await provider.deleteIdentity(label: "tv-1")
        #expect(provider.deletedLabels == ["tv-1"])
    }
}
