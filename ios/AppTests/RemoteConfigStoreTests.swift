import BackendClient
import Foundation
import RemoteCore
import Synchronization
import Testing
import Transport

@testable import Telemote

/// The cached remote configuration, driven by the real BackendClient against the DEBUG stub.
@Suite("Remote config store")
struct RemoteConfigStoreTests {
    @Test func startsWithNothingSwitchedOff() async {
        let store = RemoteConfigStore(fileURL: nil)
        #expect(store.current == nil)
        for tvProtocol in TVProtocol.allCases {
            #expect(await store.isDisabled(tvProtocol) == false)
        }
    }

    @Test func appliesKillSwitchesAndKeepsThemForTheNextLaunch() async throws {
        let fileURL = try temporaryFile()
        defer { removeDirectory(of: fileURL) }
        let backend = try client(killSwitches: ["samsung"])

        let store = RemoteConfigStore(fileURL: fileURL)
        let answered = await store.refresh { try await backend.remoteConfig(previous: $0) }
        #expect(answered)
        #expect(await store.isDisabled(.samsungTizen))
        #expect(await store.isDisabled(.lgWebOS) == false)
        #expect(store.current?.config.freeWindowHours == 24)

        let nextLaunch = RemoteConfigStore(fileURL: fileURL)
        #expect(nextLaunch.isDisabledNow(.samsungTizen))
        #expect(nextLaunch.current?.etag == store.current?.etag)
    }

    @Test func theFreeWindowNoticeShows24HoursUntilTheServerSendsAWindow() async {
        let store = RemoteConfigStore(fileURL: nil)
        #expect(store.freeWindowHours == 24)

        await store.refresh { _ in RemoteConfigSnapshot(config: RemoteConfig(), etag: nil) }
        #expect(store.freeWindowHours == 24)
    }

    @Test func theFreeWindowNoticeFollowsTheServersWindow() async {
        let store = RemoteConfigStore(fileURL: nil)
        await store.refresh { _ in RemoteConfigSnapshot(config: RemoteConfig(freeWindowHours: 48), etag: nil) }
        #expect(store.freeWindowHours == 48)

        // No free window: the notice hides itself.
        await store.refresh { _ in RemoteConfigSnapshot(config: RemoteConfig(freeWindowHours: 0), etag: nil) }
        #expect(store.freeWindowHours == 0)
    }

    @Test func needsNoUpdateBeforeTheFirstDocument() {
        #expect(!RemoteConfigStore(fileURL: nil).requiresUpdate(appVersion: "0.1.0"))
    }

    @Test(arguments: [
        ("1.2.0", "1.1.9", true),
        ("1.2.0", "1.2", false),
        ("1.2.0", "1.10.0", false),
        ("1.10", "1.9.5", true),
        ("2", "1.99.99", true),
        ("not a version", "0.1.0", false),
        ("1.0.0", "1.0.0-beta", false),
    ])
    func comparesTheMinimumVersionNumerically(minimum: String, appVersion: String, requiresUpdate: Bool) async {
        let store = RemoteConfigStore(fileURL: nil)
        await store.refresh { _ in RemoteConfigSnapshot(config: RemoteConfig(minimumAppVersion: minimum), etag: nil) }
        #expect(store.requiresUpdate(appVersion: appVersion) == requiresUpdate)
    }

    @Test func neverSwitchesOffTheDemoTV() async {
        let store = RemoteConfigStore(fileURL: nil)
        await store.refresh { _ in
            RemoteConfigSnapshot(config: RemoteConfig(killSwitches: ["demo": true, "roku": true]), etag: nil)
        }
        #expect(store.isDisabledNow(.rokuECP))
        #expect(store.isDisabledNow(.demo) == false)
    }

    @Test func revalidatesWithTheCachedETag() async throws {
        let backend = try client(killSwitches: ["roku"])
        let store = RemoteConfigStore(fileURL: nil)
        await store.refresh { try await backend.remoteConfig(previous: $0) }
        let first = try #require(store.current)

        let recorder = ETagRecorder()
        let answered = await store.refresh { previous in
            recorder.record(previous?.etag)
            return try await backend.remoteConfig(previous: previous)
        }
        #expect(answered)
        #expect(recorder.value == first.etag)
        #expect(store.current == first)
    }

    @Test func keepsTheCachedDocumentWhenOffline() async throws {
        let fileURL = try temporaryFile()
        defer { removeDirectory(of: fileURL) }
        let store = RemoteConfigStore(fileURL: fileURL)
        let online = try client(killSwitches: ["lg"])
        await store.refresh { try await online.remoteConfig(previous: $0) }

        let offline = try client(http: UnusedTransport())
        let answered = await store.refresh { try await offline.remoteConfig(previous: $0) }
        #expect(answered == false)
        #expect(store.isDisabledNow(.lgWebOS))
        #expect(RemoteConfigStore(fileURL: fileURL).isDisabledNow(.lgWebOS))
    }

    @Test func ignoresAnUnreadableCache() throws {
        let fileURL = try temporaryFile()
        defer { removeDirectory(of: fileURL) }
        try Data("not json".utf8).write(to: fileURL)
        let store = RemoteConfigStore(fileURL: fileURL)
        #expect(store.current == nil)
        #expect(store.isDisabledNow(.samsungTizen) == false)
    }

    // MARK: - Helpers

    private final class ETagRecorder: Sendable {
        private let storage = Mutex<String?>(nil)

        var value: String? { storage.withLock { $0 } }

        func record(_ etag: String?) {
            storage.withLock { $0 = etag }
        }
    }

    private func client(killSwitches: Set<String>) throws -> BackendClient {
        try client(http: StubBackend(behavior: StubBackend.Behavior(killSwitches: killSwitches)))
    }

    private func client(http: any HTTPClient) throws -> BackendClient {
        let baseURL = try #require(StubBackend.baseURL)
        return BackendClient(
            configuration: BackendConfiguration(baseURL: baseURL, appVersion: "0.1.0", build: "1"),
            http: http,
            tokenStore: InMemoryTokenStore()
        )
    }

    private func temporaryFile() throws -> URL {
        let directory = URL.temporaryDirectory.appending(path: "RemoteConfigStoreTests-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        return directory.appending(path: "remote-config.json")
    }

    private func removeDirectory(of fileURL: URL) {
        try? FileManager.default.removeItem(at: fileURL.deletingLastPathComponent())
    }
}
