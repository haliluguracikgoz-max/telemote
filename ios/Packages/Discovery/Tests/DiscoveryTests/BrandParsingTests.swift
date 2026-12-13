import Foundation
import RemoteCore
import Testing
import TransportTesting

@testable import Discovery

@Suite("Brand answers")
struct BrandParsingTests {
    /// shared/protocol-fixtures/samsung/rest-device-info-*.json: every exchange and its `expect`.
    @Test(arguments: ["2015-unsupported", "2016", "2017", "2020", "2020-standby", "frame-2022"])
    func samsungDeviceInfo(_ name: String) throws {
        let fixture = try Fixtures.json(FixtureFiles.samsungDeviceInfo(name))
        let expect = try #require(fixture["expect"])
        for exchange in try #require(fixture["exchanges"]?.arrayValue) {
            let json = try #require(exchange["response"]?["json"])
            let info = try #require(SamsungDeviceInfo(json: Data(json.jsonText.utf8)), "\(name)")
            #expect(info.modelYear == expect["modelYear"]?.intValue)
            #expect(info.supportsTokenAuth == expect["tokenAuth"]?.boolValue)
            #expect(info.powerState == expect["powerState"]?.stringValue)
            #expect(info.isFrameTV == expect["frameTV"]?.boolValue)
            #expect(info.hasTouchPad == expect["touchPad"]?.boolValue)
            #expect(info.wifiMAC?.description.lowercased() == expect["wolMac"]?.stringValue)
            #expect(info.name == expect["displayName"]?.stringValue)
            #expect(info.deviceUUID.map(HardwareID.uuid) == expect["deviceId"]?.stringValue)
            #expect(info.needsEncryptedPairing == (expect["supported"]?.boolValue == false))

            let candidate = CandidateFactory.samsung(info, host: "192.168.1.20")
            let expectedSupport: TVSupport =
                expect["supported"]?.boolValue == false ? .unsupported(.encryptedPairing) : .supported
            #expect(candidate.support == expectedSupport)
            #expect(candidate.tvProtocol == .samsungTizen)
            #expect(candidate.name?.rank == .deviceAPI)
            #expect(candidate.capabilities.contains(.powerOn))
            #expect(candidate.capabilities.contains(.touchpad) == (info.hasTouchPad == true))
        }
    }

    @Test func samsungRefusesOtherJSON() {
        #expect(SamsungDeviceInfo(json: Data(#"{"type":"Samsung SmartTV"}"#.utf8)) != nil)
        #expect(SamsungDeviceInfo(json: Data(#"{"device":{"type":"Other"}}"#.utf8)) == nil)
        #expect(SamsungDeviceInfo(json: Data("[]".utf8)) == nil)
        #expect(SamsungDeviceInfo(json: Data("not json".utf8)) == nil)
        let deep = String(repeating: "[", count: 40) + String(repeating: "]", count: 40)
        #expect(SamsungDeviceInfo(json: Data(deep.utf8)) == nil)
    }

    @Test func samsungModelYearAndSeries() {
        #expect(SamsungDeviceInfo.year(fromModelCode: "15_HAWKM_UHD_2D") == 2015)
        #expect(SamsungDeviceInfo.year(fromModelCode: "20_NIKEM_UHD") == 2020)
        #expect(SamsungDeviceInfo.year(fromModelCode: "NIKEM") == nil)
        #expect(SamsungDeviceInfo.year(fromModelCode: "05_OLD") == nil)
        let jSeries = #"{"device":{"type":"Samsung SmartTV","modelName":"UE48J6200","model":"16_X"}}"#
        #expect(SamsungDeviceInfo(json: Data(jSeries.utf8))?.needsEncryptedPairing == true)
        let mSeries = #"{"device":{"type":"Samsung SmartTV","modelName":"UE55MU6400"}}"#
        #expect(SamsungDeviceInfo(json: Data(mSeries.utf8))?.needsEncryptedPairing == false)
    }

    /// shared/protocol-fixtures/lg/handshake.json: hello answers of three webOS generations.
    @Test(arguments: ["hello.webos26", "hello.webos6", "hello.legacy"])
    func lgHello(_ name: String) throws {
        let cases = try #require(try Fixtures.json(FixtureFiles.lgHandshake)["cases"])
        let steps = try #require(cases.element(where: "name", is: name)?["steps"]?.arrayValue)
        let request = try #require(steps.first { $0["from"]?.stringValue == "client" }?["json"])
        #expect(FixtureJSON(parsing: LGHandshake.hello) == request)
        let answer = try #require(steps.first { $0["from"]?.stringValue == "tv" }?["json"])
        let hello = try #require(LGHandshake.parseHello(answer.jsonText))
        #expect(hello.deviceUUID == "c0ffee00-0000-4000-8000-000000000001")
        #expect(hello.osVersion != nil)
    }

    @Test func lgSystemInfo() throws {
        let cases = try #require(try Fixtures.json(FixtureFiles.lgHandshake)["cases"])
        let steps = try #require(cases.element(where: "name", is: "getSystemInfo.before-register")?["steps"])
        let request = try #require(FixtureJSON(parsing: LGHandshake.systemInfoRequest))
        #expect(request["uri"] == steps[0]?["json"]?["uri"])
        #expect(request["payload"] == .object([:]))
        let fixtureReply = try #require(steps[1]?["json"]?.jsonText)
        let reply = fixtureReply.replacingOccurrences(of: "get_sys_info", with: LGHandshake.systemInfoID)
        #expect(LGHandshake.isSystemInfoReply(reply))
        #expect(LGHandshake.modelName(fromSystemInfoReply: reply) == "OLED65C25LB")
        #expect(!LGHandshake.isSystemInfoReply(fixtureReply))

        let error = #"{"type":"error","id":"telemote-system-info","error":"401 insufficient permissions","payload":{}}"#
        #expect(LGHandshake.isSystemInfoReply(error))
        #expect(LGHandshake.modelName(fromSystemInfoReply: error) == nil)
    }

    @Test func lgHelloRefusesOtherMessages() {
        #expect(LGHandshake.parseHello(#"{"type":"hello"}"#) == nil)
        #expect(LGHandshake.parseHello(#"{"type":"response","payload":{"deviceType":"tv"}}"#) == nil)
        #expect(LGHandshake.parseHello(#"{"type":"hello","payload":{"deviceType":"speaker"}}"#) == nil)
        #expect(LGHandshake.parseHello("hello") == nil)
        let noUUID = LGHandshake.parseHello(#"{"type":"hello","payload":{"deviceOS":"webOS"}}"#)
        #expect(noUUID != nil)
        #expect(noUUID?.deviceUUID == nil)
    }

    @Test func capabilityGuesses() {
        #expect(CapabilityGuess.roku(isTV: false).isDisjoint(with: [.volume, .power, .powerOn]))
        #expect(CapabilityGuess.roku(isTV: true).isSuperset(of: [.volume, .mute, .power, .powerOn, .inputSwitch]))
        #expect(CapabilityGuess.lg(hasMAC: true).contains(.powerOn))
        #expect(!CapabilityGuess.lg(hasMAC: false).contains(.powerOn))
        #expect(CapabilityGuess.samsung(hasTouchPad: nil, hasMAC: false).isDisjoint(with: [.touchpad, .powerOn]))
        #expect(CapabilityGuess.androidTV.contains(.dpad))
    }
}
