import Foundation
import Testing

@testable import RemoteCore

/// A reinstall erases the saved TVs but keeps the Keychain: a new repository over an empty list,
/// with the same credentials and identities.
@Suite("Device repository: the same TV after a reinstall", .timeLimit(.minutes(1)))
struct DeviceRepositoryReinstallTests {
    private let credentials = InMemoryCredentialStore()
    private let identities = RecordingIdentityIndex()

    @Test func aReinstalledAppGetsTheTVsIDBack() async throws {
        let paired = try await pair(.foundSamsung(), in: installApp())
        let writes = await identities.writes

        let found = TVDevice.foundSamsung(host: "192.168.1.44")
        #expect(found.id != paired.id)
        let remembered = try await installApp().rememberedID(for: found)
        #expect(remembered == paired.id)
        let writesAfterLookup = await identities.writes
        #expect(writesAfterLookup == writes)
    }

    @Test func aMACAddressAloneFindsTheTV() async throws {
        let mac = DeviceIdentityTests.mac
        let lg = TVDevice(tvProtocol: .lgWebOS, name: "LG", host: "192.168.1.21", macAddress: mac)
        let paired = try await pair(lg, in: installApp())

        let found = TVDevice(tvProtocol: .lgWebOS, name: "LG", host: "192.168.1.50", macAddress: mac)
        let remembered = try await installApp().rememberedID(for: found)
        #expect(remembered == paired.id)
    }

    @Test func anotherTVIsNeverTakenForIt() async throws {
        try await pair(.foundSamsung(), in: installApp())
        let repository = installApp()

        var otherProtocol = TVDevice.foundSamsung()
        otherProtocol.tvProtocol = .lgWebOS
        let sameAddressOnly = TVDevice(tvProtocol: .samsungTizen, name: "Samsung", host: "192.168.1.20")
        let otherTV = TVDevice.foundSamsung(uuid: "uuid:1111", mac: MACAddress("AA:BB:CC:DD:EE:02"))
        for device in [otherProtocol, sameAddressOnly, otherTV] {
            let remembered = try await repository.rememberedID(for: device)
            #expect(remembered == nil)
        }
    }

    @Test func aTVTheUserRemovedIsForgotten() async throws {
        let repository = installApp()
        let paired = try await pair(.foundSamsung(), in: repository)
        try await repository.remove(paired.id)

        let kept = try await identities.identities()
        #expect(kept.isEmpty)
        let remembered = try await installApp().rememberedID(for: .foundSamsung())
        #expect(remembered == nil)
    }

    @Test func aTVWhoseSecretsAreGoneIsNotRemembered() async throws {
        let paired = try await pair(.foundSamsung(), in: installApp())
        try await credentials.setCredentials(nil, for: paired.id)

        let remembered = try await installApp().rememberedID(for: .foundSamsung())
        #expect(remembered == nil)
        // The lookup forgets nothing: only the user's removal does.
        let kept = try await identities.identities()
        #expect(kept.map(\.id) == [paired.id])
    }

    @Test func aSavedTVsIDIsNeverGivenAgain() async throws {
        let repository = installApp()
        try await pair(.foundSamsung(), in: repository)

        // The same TV while it is saved: discovery already gives it the saved TV's id.
        let sameTV = try await repository.rememberedID(for: .foundSamsung(host: "192.168.1.44"))
        #expect(sameTV == nil)
        // Another TV with the saved TV's uuid but its own MAC address is not the saved TV.
        let impostor = try await repository.rememberedID(for: .foundSamsung(mac: MACAddress("AA:BB:CC:DD:EE:02")))
        #expect(impostor == nil)
    }

    @Test func theNewestTVWithSecretsWins() async throws {
        let found = TVDevice.foundSamsung()
        let keys = DeviceIdentity.keys(for: found)
        let older = DeviceID(rawValue: "older")
        let newer = DeviceID(rawValue: "newer")
        let newest = DeviceID(rawValue: "newest")
        for (id, seconds) in [(older, 100.0), (newer, 200.0), (newest, 300.0)] {
            let identity = DeviceIdentity(id: id, keys: keys, updated: Date(timeIntervalSince1970: seconds))
            try await identities.save(identity)
        }
        for id in [older, newer] {
            try await credentials.setCredentials(DeviceCredentials(token: "test-token"), for: id)
        }

        let remembered = try await installApp().rememberedID(for: found)
        #expect(remembered == newer)
    }

    @Test func aTVBeingRemovedIsNeverRemembered() async throws {
        let flaky = FlakyCredentialStore()
        let repository = DeviceRepository(store: InMemoryDeviceStore(), credentials: flaky, identities: identities)
        let paired = TVDevice.foundSamsung()
        try await flaky.setCredentials(DeviceCredentials(token: "test-token"), for: paired.id)
        try await repository.save(paired)
        await flaky.setFailures(deletes: true, reads: false)
        try await repository.remove(paired.id)
        #expect(repository.saved.pendingRemovals == [paired.id])

        let remembered = try await repository.rememberedID(for: .foundSamsung())
        #expect(remembered == nil)
    }

    @Test func aSecretThatCannotBeReadIsReported() async throws {
        let flaky = FlakyCredentialStore()
        let before = DeviceRepository(store: InMemoryDeviceStore(), credentials: flaky, identities: identities)
        let paired = TVDevice.foundSamsung()
        try await flaky.setCredentials(DeviceCredentials(token: "test-token"), for: paired.id)
        try await before.save(paired)
        await flaky.setFailures(deletes: false, reads: true)

        let after = DeviceRepository(store: InMemoryDeviceStore(), credentials: flaky, identities: identities)
        await #expect(throws: StoreFailure.self) {
            _ = try await after.rememberedID(for: .foundSamsung())
        }
    }

    /// A repository over a new, empty list (the app just installed) and the Keychain that survived.
    private func installApp() -> DeviceRepository {
        DeviceRepository(store: InMemoryDeviceStore(), credentials: credentials, identities: identities)
    }

    /// Pairs `device` as the app does: the adapter stores its credentials, then the TV is saved.
    @discardableResult
    private func pair(_ device: TVDevice, in repository: DeviceRepository) async throws -> TVDevice {
        try await credentials.setCredentials(DeviceCredentials(token: "test-token"), for: device.id)
        return try await repository.save(device)
    }
}

@Suite("Device repository: keeping identities", .timeLimit(.minutes(1)))
struct DeviceRepositoryIdentityTests {
    private let identities = RecordingIdentityIndex()

    @Test func aTVSavedBeforeIdentitiesGetsOneAtLaunch() async throws {
        let tv = TVDevice.foundSamsung()
        let store = InMemoryDeviceStore(SavedDevices(devices: [tv]))
        let repository = makeRepository(over: store)
        try await repository.load()
        let kept = try await identities.identities()
        #expect(kept.map(\.id) == [tv.id])
        #expect(kept.first?.keys == DeviceIdentity.keys(for: tv))

        // Nothing changed: later loads, here or at the next launch, write nothing more.
        try await repository.load()
        try await makeRepository(over: store).load()
        let writes = await identities.writes
        #expect(writes == 1)
    }

    @Test func aFailingIndexNeverFailsAChangeAndIsCaughtUp() async throws {
        await identities.setFails(true)
        let repository = makeRepository(over: InMemoryDeviceStore())
        let saved = try await repository.save(.foundSamsung())
        let refreshed = try await repository.refresh(saved)
        #expect(refreshed?.id == saved.id)
        try await repository.load()

        await identities.setFails(false)
        try await repository.load()
        let kept = try await identities.identities()
        #expect(kept.map(\.id) == [saved.id])
    }

    @Test func aNewIDForTheSameTVTakesItsIdentity() async throws {
        let repository = makeRepository(over: InMemoryDeviceStore())
        try await repository.save(.foundSamsung())
        let again = try await repository.save(.foundSamsung(host: "192.168.1.44"))
        #expect(repository.saved.devices.map(\.id) == [again.id])

        let kept = try await identities.identities()
        #expect(kept.map(\.id) == [again.id])
    }

    @Test func refreshingAddsWhatTheTVReported() async throws {
        let repository = makeRepository(over: InMemoryDeviceStore())
        let lg = TVDevice(tvProtocol: .lgWebOS, name: "LG", host: "192.168.1.21", hardwareIDs: ["uuid:lg-1"])
        var reported = try await repository.save(lg)
        reported.macAddress = DeviceIdentityTests.mac
        try await repository.refresh(reported)

        let kept = try await identities.identities()
        #expect(kept.first?.keys == DeviceIdentity.keys(for: reported))
        #expect(kept.first?.keys.count == 2)
    }

    @Test func removingEveryTVForgetsEveryIdentity() async throws {
        let repository = makeRepository(over: InMemoryDeviceStore())
        try await repository.save(.foundSamsung())
        let earlier = TVDevice.foundSamsung(uuid: "uuid:2222", mac: nil)
        let keys = DeviceIdentity.keys(for: earlier)
        try await identities.save(DeviceIdentity(id: DeviceID(rawValue: "earlier"), keys: keys, updated: Date()))

        try await repository.removeAll()
        let kept = try await identities.identities()
        #expect(kept.isEmpty)
    }

    private func makeRepository(over store: InMemoryDeviceStore) -> DeviceRepository {
        DeviceRepository(store: store, credentials: InMemoryCredentialStore(), identities: identities)
    }
}

/// Identities in memory that counts its writes and fails every call while `fails` is set.
actor RecordingIdentityIndex: DeviceIdentityIndex {
    private var storage: [DeviceID: DeviceIdentity] = [:]
    private(set) var writes = 0
    private var fails = false

    func setFails(_ fails: Bool) {
        self.fails = fails
    }

    func identities() async throws -> [DeviceIdentity] {
        try check()
        return Array(storage.values)
    }

    func save(_ identity: DeviceIdentity) async throws {
        try check()
        writes += 1
        storage[identity.id] = identity
    }

    func remove(_ id: DeviceID) async throws {
        try check()
        writes += 1
        storage[id] = nil
    }

    func removeAll() async throws {
        try check()
        writes += 1
        storage = [:]
    }

    private func check() throws {
        if fails {
            throw StoreFailure()
        }
    }
}

/// Credentials in memory whose deletes or reads can be made to fail.
actor FlakyCredentialStore: CredentialStore {
    private var storage: [DeviceID: DeviceCredentials] = [:]
    private var failsDeletes = false
    private var failsReads = false

    func setFailures(deletes: Bool, reads: Bool) {
        failsDeletes = deletes
        failsReads = reads
    }

    func credentials(for device: DeviceID) async throws -> DeviceCredentials? {
        guard !failsReads else { throw StoreFailure() }
        return storage[device]
    }

    func setCredentials(_ credentials: DeviceCredentials?, for device: DeviceID) async throws {
        guard credentials != nil || !failsDeletes else { throw StoreFailure() }
        storage[device] = credentials
    }
}
