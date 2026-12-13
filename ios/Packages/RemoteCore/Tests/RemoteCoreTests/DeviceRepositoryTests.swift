import Foundation
import Testing

@testable import RemoteCore

@Suite("Device repository: saving and matching", .timeLimit(.minutes(1)))
struct DeviceRepositoryTests {
    private let mac = MACAddress("AA:BB:CC:DD:EE:01")

    @Test func savesTVsAndRemembersTheLastUsedOne() async throws {
        let store = InMemoryDeviceStore()
        let repository = DeviceRepository.inMemory(store: store)
        let living = try await repository.save(.sample(name: "Living Room"))
        let bedroom = try await repository.save(.sample(name: "Bedroom", host: "192.168.1.21"))
        try await repository.markUsed(bedroom.id)

        let reloaded = DeviceRepository.inMemory(store: store)
        let saved = try await reloaded.load()
        #expect(saved.devices.map(\.id) == [living.id, bedroom.id])
        #expect(saved.lastUsed == bedroom)
        #expect(reloaded.saved == saved)
    }

    @Test func theSameMACAddressIsTheSameTV() async throws {
        let credentials = InMemoryCredentialStore()
        let log = RemovalLog()
        let repository = DeviceRepository.inMemory(credentials: credentials, log: log)
        let first = try await repository.save(.sample(name: "LG", host: "192.168.1.20", mac: mac))
        try await credentials.setCredentials(DeviceCredentials(clientKey: "client-key-1"), for: first.id)
        try await repository.rename(first.id, to: "Kitchen TV")
        try await repository.markUsed(first.id)

        let again = TVDevice.sample(name: "LG", host: "192.168.1.30", mac: mac)
        try await credentials.setCredentials(DeviceCredentials(clientKey: "client-key-2"), for: again.id)
        let saved = try await repository.save(again)

        #expect(repository.saved.devices == [saved])
        #expect(saved.id == again.id)
        #expect(saved.host == "192.168.1.30")
        #expect(saved.customName == "Kitchen TV")
        #expect(repository.saved.lastUsedID == again.id)
        let old = try await credentials.credentials(for: first.id)
        let new = try await credentials.credentials(for: again.id)
        #expect(old == nil)
        #expect(new?.clientKey == "client-key-2")
        #expect(log.removed == [first.id])
        #expect(repository.saved.pendingRemovals.isEmpty)
    }

    @Test func differentMACAddressesAreDifferentTVsAtTheSameAddress() async throws {
        let repository = DeviceRepository.inMemory()
        try await repository.save(.sample(name: "Old", mac: MACAddress("AA:BB:CC:DD:EE:01")))
        try await repository.save(.sample(name: "New", mac: MACAddress("AA:BB:CC:DD:EE:02")))
        #expect(repository.saved.devices.map(\.name) == ["Old", "New"])
    }

    @Test func aSharedHardwareIDIsTheSameTV() async throws {
        let repository = DeviceRepository.inMemory()
        var first = TVDevice.sample(host: "192.168.1.20")
        first.hardwareIDs = ["uuid:1", "serial:a"]
        var second = TVDevice.sample(host: "192.168.1.40")
        second.hardwareIDs = ["serial:a"]
        try await repository.save(first)
        let saved = try await repository.save(second)
        #expect(repository.saved.devices == [saved])
        #expect(saved.id == second.id)
        #expect(saved.host == "192.168.1.40")
        #expect(saved.hardwareIDs == ["uuid:1", "serial:a"])
    }

    @Test func theSameHostIsTheSameTVOnlyForTheSameProtocol() async throws {
        let repository = DeviceRepository.inMemory()
        try await repository.save(.sample(name: "LG", host: "192.168.1.20"))
        try await repository.save(TVDevice(tvProtocol: .rokuECP, name: "Roku", host: "192.168.1.20"))
        try await repository.save(.sample(name: "LG again", host: "192.168.1.20"))
        #expect(repository.saved.devices.map(\.name) == ["LG again", "Roku"])
    }

    @Test func aMACAddressMatchBeatsAHostMatch() async throws {
        let repository = DeviceRepository.inMemory()
        let byHost = try await repository.save(.sample(name: "At this address", host: "192.168.1.20"))
        try await repository.save(.sample(name: "With MAC", host: "192.168.1.30", mac: mac))
        let fresh = TVDevice.sample(name: "Fresh", host: "192.168.1.20", mac: mac)
        try await repository.save(fresh)
        #expect(repository.saved.devices.map(\.id) == [byHost.id, fresh.id])
        #expect(repository.saved.devices.map(\.name) == ["At this address", "Fresh"])
    }

    @Test func updatesKeepWhatFreshDataLacks() async throws {
        let repository = DeviceRepository.inMemory()
        let tvMAC = MACAddress("AA:BB:CC:DD:EE:03")
        let original = TVDevice(
            tvProtocol: .samsungTizen,
            manufacturer: "Samsung",
            model: "QN90",
            name: "Samsung TV",
            host: "192.168.1.50",
            port: 8_002,
            macAddress: tvMAC,
            capabilities: [.dpad, .volume],
            lastSeen: Date(timeIntervalSince1970: 2_000),
            hardwareIDs: ["uuid:x"]
        )
        try await repository.save(original)
        try await repository.rename(original.id, to: "Den")
        try await repository.setRoom("Basement", for: original.id)

        let fresh = TVDevice(
            id: original.id,
            tvProtocol: .samsungTizen,
            name: "",
            host: "192.168.1.51",
            lastSeen: Date(timeIntervalSince1970: 1_000),
            hardwareIDs: ["serial:y"]
        )
        let saved = try await repository.save(fresh)
        let expected = TVDevice(
            id: original.id,
            tvProtocol: .samsungTizen,
            manufacturer: "Samsung",
            model: "QN90",
            name: "Samsung TV",
            customName: "Den",
            host: "192.168.1.51",
            port: 8_002,
            macAddress: tvMAC,
            room: "Basement",
            capabilities: [.dpad, .volume],
            lastSeen: Date(timeIntervalSince1970: 2_000),
            hardwareIDs: ["uuid:x", "serial:y"]
        )
        #expect(saved == expected)
        #expect(repository.saved.devices == [expected])
    }

    @Test func matchingFindsTheSavedTV() async throws {
        let repository = DeviceRepository.inMemory()
        let saved = try await repository.save(.sample(host: "192.168.1.20", mac: mac))
        let found = try await repository.device(matching: .sample(host: "192.168.1.99", mac: mac))
        let missing = try await repository.device(matching: .sample(host: "192.168.1.77"))
        #expect(found == saved)
        #expect(missing == nil)
    }
}

@Suite("Device repository: names, removal and changes", .timeLimit(.minutes(1)))
struct DeviceRepositoryChangeTests {
    @Test func namesAndRoomsAreCleaned() async throws {
        let repository = DeviceRepository.inMemory()
        let tv = try await repository.save(.sample(name: "LG TV"))
        func current() -> TVDevice? {
            repository.saved.device(tv.id)
        }

        try await repository.rename(tv.id, to: "  Kitchen\nTV  ")
        #expect(current()?.customName == "Kitchen TV")
        try await repository.rename(tv.id, to: "LG TV")
        #expect(current()?.customName == nil)
        try await repository.rename(tv.id, to: String(repeating: "é", count: 100))
        #expect(current()?.customName?.count == DeviceRepository.maximumNameLength)
        try await repository.rename(tv.id, to: "   ")
        #expect(current()?.customName == nil)
        try await repository.setRoom("  Living room ", for: tv.id)
        #expect(current()?.room == "Living room")
        try await repository.setRoom("", for: tv.id)
        #expect(current()?.room == nil)

        let before = repository.saved
        try await repository.rename(.random(), to: "Ghost")
        #expect(repository.saved == before)
    }

    @Test func removingATVDeletesItsSecrets() async throws {
        let store = InMemoryDeviceStore()
        let credentials = InMemoryCredentialStore()
        let log = RemovalLog()
        let repository = DeviceRepository.inMemory(store: store, credentials: credentials, log: log)
        let tv = try await repository.save(.sample())
        try await credentials.setCredentials(DeviceCredentials(token: "token-1"), for: tv.id)
        try await repository.markUsed(tv.id)

        try await repository.remove(tv.id)
        #expect(repository.saved == SavedDevices())
        let left = try await credentials.credentials(for: tv.id)
        #expect(left == nil)
        #expect(log.removed == [tv.id])
        let stored = try await store.load()
        #expect(stored == SavedDevices())

        try await repository.remove(tv.id)
        #expect(log.removed == [tv.id])
    }

    @Test func aFailedCleanupIsRetriedAtTheNextLoad() async throws {
        let store = InMemoryDeviceStore()
        let log = RemovalLog(failures: 1)
        let first = DeviceRepository.inMemory(store: store, log: log)
        let tv = try await first.save(.sample())
        try await first.remove(tv.id)
        #expect(first.saved.devices.isEmpty)
        #expect(first.saved.pendingRemovals == [tv.id])
        let stored = try await store.load()
        #expect(stored.pendingRemovals == [tv.id])

        let second = DeviceRepository.inMemory(store: store, log: log)
        let loaded = try await second.load()
        #expect(loaded.pendingRemovals.isEmpty)
        #expect(log.removed == [tv.id, tv.id])
        let cleaned = try await store.load()
        #expect(cleaned.pendingRemovals.isEmpty)
    }

    @Test func savingATVAgainCancelsItsPendingCleanup() async throws {
        let credentials = InMemoryCredentialStore()
        let log = RemovalLog(failures: 1)
        let repository = DeviceRepository.inMemory(credentials: credentials, log: log)
        let tv = try await repository.save(.sample())
        try await repository.remove(tv.id)
        #expect(repository.saved.pendingRemovals == [tv.id])

        try await repository.save(tv)
        try await credentials.setCredentials(DeviceCredentials(clientKey: "client-key-3"), for: tv.id)
        try await repository.markUsed(tv.id)
        #expect(repository.saved == SavedDevices(devices: [tv], lastUsedID: tv.id))
        let kept = try await credentials.credentials(for: tv.id)
        #expect(kept?.clientKey == "client-key-3")
        #expect(log.removed == [tv.id])
    }

    @Test func removeAllClearsEveryTV() async throws {
        let credentials = InMemoryCredentialStore()
        let log = RemovalLog()
        let repository = DeviceRepository.inMemory(credentials: credentials, log: log)
        let first = try await repository.save(.sample(name: "A", host: "192.168.1.20"))
        let second = try await repository.save(.sample(name: "B", host: "192.168.1.21"))
        try await credentials.setCredentials(DeviceCredentials(token: "token-2"), for: first.id)
        try await credentials.setCredentials(DeviceCredentials(token: "token-3"), for: second.id)

        try await repository.removeAll()
        #expect(repository.saved == SavedDevices())
        #expect(Set(log.removed) == [first.id, second.id])
        let firstLeft = try await credentials.credentials(for: first.id)
        let secondLeft = try await credentials.credentials(for: second.id)
        #expect(firstLeft == nil)
        #expect(secondLeft == nil)
    }

    @Test func aFailedWriteChangesNothing() async throws {
        let store = FlakyDeviceStore()
        let repository = DeviceRepository.inMemory(store: store)
        let tv = try await repository.save(.sample())
        await store.setFailsSaves(true)
        await #expect(throws: StoreFailure.self) {
            try await repository.rename(tv.id, to: "Den")
        }
        #expect(repository.saved.devices == [tv])

        await store.setFailsSaves(false)
        try await repository.rename(tv.id, to: "Den")
        #expect(repository.saved.devices.first?.customName == "Den")
    }

    @Test func concurrentChangesAreAllWritten() async throws {
        let store = InMemoryDeviceStore()
        let repository = DeviceRepository.inMemory(store: store)
        try await withThrowingTaskGroup(of: Void.self) { group in
            for index in 0..<20 {
                group.addTask {
                    _ = try await repository.save(.sample(name: "TV \(index)", host: "192.168.1.\(100 + index)"))
                }
            }
            try await group.waitForAll()
        }
        let stored = try await store.load()
        #expect(stored.devices.count == 20)
        #expect(stored == repository.saved)
    }

    @Test func changesArePublished() async throws {
        let repository = DeviceRepository.inMemory()
        try await repository.load()
        var updates = repository.updates().makeAsyncIterator()
        let tv = try await repository.save(.sample())
        let first = await updates.next()
        let second = await updates.next()
        #expect(first == SavedDevices())
        #expect(second?.devices == [tv])
    }
}
