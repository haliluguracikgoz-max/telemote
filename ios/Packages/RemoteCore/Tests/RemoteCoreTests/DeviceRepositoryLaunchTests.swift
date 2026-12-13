import Foundation
import Testing

@testable import RemoteCore

@Suite("Device repository: reading at launch", .timeLimit(.minutes(1)))
struct DeviceRepositoryLaunchTests {
    private let bedroom = TVDevice.sample(name: "Bedroom", host: "192.168.1.21")
    private let kitchen = TVDevice.sample(name: "Kitchen", host: "192.168.1.22")

    @Test func theSavedTVsAreReadyRightAway() async throws {
        let folder = TemporaryFolder()
        defer { folder.remove() }
        let store = JSONFileDeviceStore(directory: folder.url)
        try await store.save(SavedDevices(devices: [bedroom, kitchen], lastUsedID: kitchen.id))

        let repository = DeviceRepository(directory: folder.url, credentials: InMemoryCredentialStore())
        #expect(repository.saved.devices == [bedroom, kitchen])
        #expect(repository.saved.lastUsed == kitchen)
        let read = try store.read()
        #expect(read == repository.saved)
    }

    @Test func aMissingOrDamagedFileStartsEmpty() async throws {
        let folder = TemporaryFolder()
        defer { folder.remove() }
        let missing = folder.url.appendingPathComponent("Missing", isDirectory: true)
        let fresh = DeviceRepository(directory: missing, credentials: InMemoryCredentialStore())
        #expect(fresh.saved == SavedDevices())

        let store = JSONFileDeviceStore(directory: folder.url)
        try await store.save(SavedDevices(devices: [bedroom]))
        try Data("{ not json".utf8).write(to: store.fileURL)
        let damaged = DeviceRepository(directory: folder.url, credentials: InMemoryCredentialStore())
        #expect(damaged.saved == SavedDevices())
        let movedAside = folder.file(JSONFileDeviceStore.damagedFileName)
        #expect(FileManager.default.fileExists(atPath: movedAside.path))
    }

    @Test func changesBuildOnWhatWasRead() async throws {
        let folder = TemporaryFolder()
        defer { folder.remove() }
        let store = JSONFileDeviceStore(directory: folder.url)
        try await store.save(SavedDevices(devices: [bedroom], lastUsedID: bedroom.id))

        let repository = DeviceRepository(directory: folder.url, credentials: InMemoryCredentialStore())
        _ = try await repository.save(kitchen)
        try await repository.markUsed(kitchen.id)
        let written = try store.read()
        #expect(written.devices.map(\.id) == [bedroom.id, kitchen.id])
        #expect(written.lastUsedID == kitchen.id)
        #expect(repository.saved == written)
    }

    @Test func removalsLeftFromLastTimeFinishAtLoad() async throws {
        let folder = TemporaryFolder()
        defer { folder.remove() }
        let gone = DeviceID.random()
        let store = JSONFileDeviceStore(directory: folder.url)
        try await store.save(SavedDevices(devices: [bedroom], pendingRemovals: [gone]))
        let credentials = InMemoryCredentialStore([gone: DeviceCredentials(token: "token-1")])
        let log = RemovalLog()

        let repository = DeviceRepository(
            directory: folder.url,
            credentials: credentials,
            onRemove: { try log.record($0) }
        )
        #expect(repository.saved.pendingRemovals == [gone])
        try await repository.load()
        #expect(repository.saved.pendingRemovals.isEmpty)
        #expect(log.removed == [gone])
        let left = try await credentials.credentials(for: gone)
        #expect(left == nil)
        let written = try store.read()
        #expect(written == SavedDevices(devices: [bedroom]))
    }
}
