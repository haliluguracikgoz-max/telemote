import Foundation
import Testing

@testable import RemoteCore

@Suite("Device store", .timeLimit(.minutes(1)))
struct DeviceStoreTests {
    static let fullDevice = TVDevice(
        tvProtocol: .samsungTizen,
        manufacturer: "Samsung",
        model: "QN90",
        name: "Samsung TV",
        customName: "Den",
        host: "192.168.1.50",
        port: 8_002,
        macAddress: MACAddress("AA:BB:CC:DD:EE:03"),
        room: "Basement",
        capabilities: [.dpad, .volume, .keyboard],
        lastSeen: Date(timeIntervalSince1970: 1_800_000_000),
        hardwareIDs: ["uuid:x", "serial:y"]
    )

    @Test func aMissingFileLoadsAsEmpty() async throws {
        let folder = TemporaryFolder()
        defer { folder.remove() }
        let store = JSONFileDeviceStore(directory: folder.url)
        let loaded = try await store.load()
        #expect(loaded == SavedDevices())
    }

    @Test func savesAndLoadsTheList() async throws {
        let folder = TemporaryFolder()
        defer { folder.remove() }
        let store = JSONFileDeviceStore(directory: folder.url.appendingPathComponent("Nested/TVs", isDirectory: true))
        let saved = SavedDevices(
            devices: [Self.fullDevice, .sample()],
            lastUsedID: Self.fullDevice.id,
            pendingRemovals: [DeviceID(rawValue: "gone")]
        )
        try await store.save(saved)
        let loaded = try await store.load()
        #expect(loaded == saved)
    }

    @Test func aDamagedFileIsMovedAsideAndLoadsAsEmpty() async throws {
        let folder = TemporaryFolder()
        defer { folder.remove() }
        let store = JSONFileDeviceStore(directory: folder.url)
        try await store.save(SavedDevices(devices: [.sample()]))
        try Data("{ not json".utf8).write(to: store.fileURL)

        let loaded = try await store.load()
        #expect(loaded == SavedDevices())
        let damaged = folder.file(JSONFileDeviceStore.damagedFileName)
        #expect(FileManager.default.fileExists(atPath: damaged.path))
        #expect(!FileManager.default.fileExists(atPath: store.fileURL.path))

        try await store.save(SavedDevices(devices: [Self.fullDevice]))
        let recovered = try await store.load()
        #expect(recovered.devices == [Self.fullDevice])
    }

    @Test func aTooLargeFileCountsAsDamaged() async throws {
        let folder = TemporaryFolder()
        defer { folder.remove() }
        let store = JSONFileDeviceStore(directory: folder.url)
        try FileManager.default.createDirectory(at: folder.url, withIntermediateDirectories: true)
        try Data(repeating: UInt8(ascii: " "), count: DeviceListCoding.maximumBytes + 10).write(to: store.fileURL)
        let loaded = try await store.load()
        #expect(loaded == SavedDevices())
        #expect(FileManager.default.fileExists(atPath: folder.file(JSONFileDeviceStore.damagedFileName).path))
    }

    @Test func theFileIsAVersionedJSONObject() throws {
        let data = try DeviceListCoding.encode(SavedDevices())
        let text = try #require(String(bytes: data, encoding: .utf8))
        #expect(text == #"{"devices":[],"pendingRemovals":[],"version":1}"#)
    }

    @Test func aTVThatDoesNotDecodeIsSkipped() throws {
        let good = TVDevice.sample(name: "Good")
        let goodData = try JSONEncoder().encode(good)
        let goodJSON = try #require(String(bytes: goodData, encoding: .utf8))
        let bad = #"{"id":"x","tvProtocol":"martian","name":"Bad","host":"h","capabilities":[],"hardwareIDs":[]}"#
        let text = """
            {"version":2,"devices":[\(bad),\(goodJSON),\(goodJSON),7],
            "lastUsedID":"x","pendingRemovals":["x",5,"y","y","\(good.id.rawValue)"]}
            """
        let decoded = try #require(DeviceListCoding.decode(Data(text.utf8)))
        #expect(decoded.devices == [good])
        #expect(decoded.lastUsedID == nil)
        #expect(decoded.pendingRemovals == [DeviceID(rawValue: "x"), DeviceID(rawValue: "y")])
    }

    @Test func otherDocumentsAreNotAList() {
        for text in ["", "null", "[]", "{}", #"{"version":1}"#, #"{"devices":{}}"#] {
            #expect(DeviceListCoding.decode(Data(text.utf8)) == nil, "\(text)")
        }
        #expect(DeviceListCoding.decode(Data(#"{"version":"1","devices":[]}"#.utf8)) == nil)
        #expect(DeviceListCoding.decode(Data(#"{"version":1,"devices":[]}"#.utf8)) == SavedDevices())
    }

    @Test func theInMemoryStoreKeepsWhatItIsGiven() async throws {
        let store = InMemoryDeviceStore(SavedDevices(devices: [.sample()]))
        let saved = SavedDevices(devices: [Self.fullDevice], lastUsedID: Self.fullDevice.id)
        try await store.save(saved)
        let loaded = try await store.load()
        #expect(loaded == saved)
        #expect(loaded.lastUsed == Self.fullDevice)
    }
}

@Suite("Credential coding")
struct CredentialCodingTests {
    @Test func roundTrips() throws {
        let credentials = DeviceCredentials(
            token: "token-value",
            clientKey: "client-key",
            pinnedCertificateSHA256: Data(repeating: 7, count: 32),
            extras: ["pairingID": "42"]
        )
        let data = try CredentialCoding.encode(credentials)
        #expect(CredentialCoding.decode(data) == credentials)
    }

    @Test func refusesOversizedCredentials() {
        let huge = DeviceCredentials(extras: ["blob": String(repeating: "a", count: CredentialCoding.maximumBytes)])
        #expect(throws: CredentialStoreError.tooLarge) {
            try CredentialCoding.encode(huge)
        }
    }

    @Test func unreadableDataIsNoCredentials() {
        for text in ["", "[]", "{}", #"{"token":5,"extras":{}}"#, #"{"extras":[]}"#] {
            #expect(CredentialCoding.decode(Data(text.utf8)) == nil, "\(text)")
        }
        #expect(CredentialCoding.decode(Data(#"{"extras":{}}"#.utf8)) == DeviceCredentials())
    }
}
