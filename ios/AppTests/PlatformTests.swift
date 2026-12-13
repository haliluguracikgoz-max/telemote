import Foundation
import RemoteCore
import Testing
import Transport

@testable import Telemote

@Suite("Client name")
struct ClientNameTests {
    @Test func combinesAppAndModel() {
        #expect(ClientName.make(appName: "Telemote", deviceModel: "iPhone") == "Telemote (iPhone)")
    }

    @Test func dropsCharactersTVsCannotShow() {
        #expect(ClientName.make(appName: "Télé\u{2011}mote 📺", deviceModel: "iPad") == "Tlmote (iPad)")
    }

    @Test func handlesMissingParts() {
        #expect(ClientName.make(appName: "Telemote", deviceModel: "") == "Telemote")
        #expect(ClientName.make(appName: "", deviceModel: "iPhone") == "iPhone")
    }

    @Test func staysShort() {
        let name = ClientName.make(appName: String(repeating: "A", count: 100), deviceModel: "iPhone")
        #expect(name.count == ClientName.maximumLength)
    }
}

@Suite("Wake-on-LAN")
struct WakeOnLANWakerTests {
    private let tv = TVDevice(
        tvProtocol: .samsungTizen,
        name: "Living room",
        host: "192.168.1.20",
        macAddress: MACAddress("AA:BB:CC:DD:EE:FF")
    )

    @Test func sendsTheMagicPacketToEveryPortSeveralTimes() async throws {
        let sender = RecordingDatagramSender()
        try await WakeOnLANWaker(datagrams: sender).wake(tv)
        let sent = sender.sent
        #expect(sent.count == 3 * WakeOnLAN.ports.count)
        #expect(Set(sent.map(\.port)) == Set(WakeOnLAN.ports))
        #expect(sent.allSatisfy { $0.host == "192.168.1.20" && $0.payload.count == 102 })
        let mac = try #require(tv.macAddress)
        #expect(sent.allSatisfy { $0.payload == WakeOnLAN.magicPacket(for: mac) })
    }

    @Test func aTVWithoutAMACAddressCannotBeWoken() async {
        var withoutMAC = tv
        withoutMAC.macAddress = nil
        let sender = RecordingDatagramSender()
        await #expect(throws: TVError.unsupported) {
            try await WakeOnLANWaker(datagrams: sender).wake(withoutMAC)
        }
        #expect(sender.sent.isEmpty)
    }

    @Test func succeedsWhenSomePacketsGoOut() async throws {
        let sender = RecordingDatagramSender(failingPorts: [9])
        try await WakeOnLANWaker(datagrams: sender, rounds: 1).wake(tv)
        #expect(sender.sent.map(\.port) == [7])
    }

    @Test func throwsWhenNothingGoesOut() async {
        let sender = RecordingDatagramSender(failingPorts: Set(WakeOnLAN.ports))
        await #expect(throws: TransportError.connectionFailed) {
            try await WakeOnLANWaker(datagrams: sender).wake(tv)
        }
    }
}

@Suite("Storage location")
struct StorageLocationTests {
    @Test func uiTestsUseTheirOwnDirectory() {
        let real = StorageLocation.resolve(appGroupID: nil, isUITesting: false)
        let test = StorageLocation.resolve(appGroupID: nil, isUITesting: true)
        #expect(real.directory != test.directory)
        #expect(real.directory.deletingLastPathComponent() == test.directory.deletingLastPathComponent())
        #expect(!real.isShared)
    }

    @Test func preparesAndRemovesItsDirectory() throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        let location = StorageLocation(directory: root.appending(path: "AppData"), isShared: false)
        try location.prepare()
        try Data("x".utf8).write(to: location.directory.appending(path: "file.json"))
        try location.removeAll()
        #expect(!FileManager.default.fileExists(atPath: location.directory.path(percentEncoded: false)))
        try location.removeAll()
        try? FileManager.default.removeItem(at: root)
    }

    @Test func theRatingRecordOutlivesTheDirectory() throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        defer { try? FileManager.default.removeItem(at: root) }
        let location = StorageLocation(directory: root.appending(path: "AppData"), isShared: false)
        let record = location.reviewRecordFile
        #expect(record.lastPathComponent == "review-prompt.json")
        #expect(!record.path(percentEncoded: false).hasPrefix(location.directory.path(percentEncoded: false)))
        try location.prepare()
        try Data("{}".utf8).write(to: record)
        // Deleting the account removes the directory; the rating record stays.
        try location.removeAll()
        #expect(FileManager.default.fileExists(atPath: record.path(percentEncoded: false)))
    }
}

@Suite("Install marker")
struct InstallMarkerTests {
    @Test func onlyTheFirstLaunchCounts() throws {
        let root = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let marker = InstallMarker(directory: root)
        #expect(!marker.hasLaunchedBefore)
        #expect(marker.recordLaunch())
        #expect(marker.hasLaunchedBefore)
        #expect(!marker.recordLaunch())
        #expect(!InstallMarker(directory: root).recordLaunch())
    }

    @Test func aMarkerThatCannotBeWrittenNeverReportsAFirstLaunch() {
        let missing = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        let marker = InstallMarker(directory: missing.appending(path: "absent", directoryHint: .isDirectory))
        #expect(!marker.recordLaunch())
        #expect(!marker.hasLaunchedBefore)
    }
}
