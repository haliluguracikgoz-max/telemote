import Foundation
import Testing

@testable import RemoteCore

@Suite("TV device coding")
struct TVDeviceCodingTests {
    /// A TV as saved before `supportedKeys` existed.
    private static let savedBeforeKeys = #"""
        {"id":"tv-1","tvProtocol":"roku","name":"Living Room","customName":"Den","host":"192.168.1.30",
        "port":8060,"capabilities":["dpad","volume"],"hardwareIDs":["uuid:roku:ecp:X1"]}
        """#
    private static let requiredFields = #""id":"tv-1","tvProtocol":"lg","name":"TV","host":"h","capabilities":[]"#

    private func decode(_ text: String) throws -> TVDevice {
        try JSONDecoder().decode(TVDevice.self, from: Data(text.utf8))
    }

    @Test func aTVSavedBeforeKeysExistedDecodesWithNone() throws {
        let device = try decode(Self.savedBeforeKeys)
        #expect(device.supportedKeys.isEmpty)
        #expect(device.id == DeviceID(rawValue: "tv-1"))
        #expect(device.tvProtocol == .rokuECP)
        #expect(device.displayName == "Den")
        #expect(device.port == 8_060)
        #expect(device.capabilities == [.dpad, .volume])
        #expect(device.hardwareIDs == ["uuid:roku:ecp:X1"])
    }

    @Test func aSavedListFromBeforeKeysExistedKeepsItsTVs() throws {
        let text = #"{"version":1,"devices":[\#(Self.savedBeforeKeys)],"lastUsedID":"tv-1","pendingRemovals":[]}"#
        let saved = try #require(DeviceListCoding.decode(Data(text.utf8)))
        #expect(saved.devices.map(\.id) == [DeviceID(rawValue: "tv-1")])
        #expect(saved.lastUsedID == DeviceID(rawValue: "tv-1"))
    }

    @Test func everyKeyRoundTrips() throws {
        for key in RemoteKey.allCases {
            let data = try JSONEncoder().encode(key)
            #expect(String(bytes: data, encoding: .utf8) == "\"\(key.rawValue)\"")
            #expect(try JSONDecoder().decode(RemoteKey.self, from: data) == key)
        }
        let device = TVDevice(
            tvProtocol: .lgWebOS,
            name: "Living Room",
            host: "192.168.1.20",
            supportedKeys: Set(RemoteKey.allCases)
        )
        let decoded = try JSONDecoder().decode(TVDevice.self, from: JSONEncoder().encode(device))
        #expect(decoded == device)
    }

    @Test func unknownOrDamagedKeysAreDropped() throws {
        let fields = Self.requiredFields + #","hardwareIDs":[]"#
        let mixed = try decode(#"{\#(fields),"supportedKeys":["up","teleport",7,"select"]}"#)
        #expect(mixed.supportedKeys == [.up, .select])
        for damaged in [#""up""#, "7", "null", "{}"] {
            let device = try decode(#"{\#(fields),"supportedKeys":\#(damaged)}"#)
            #expect(device.supportedKeys.isEmpty, "\(damaged)")
        }
    }

    @Test func theOtherRequiredFieldsAreStillRequired() {
        #expect(throws: DecodingError.self) {
            try decode("{\(Self.requiredFields)}")
        }
    }
}
