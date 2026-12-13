import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import TransportTesting

@testable import LGWebOS

/// The fields of `LGVolumeStatus`, comparable in one expectation.
private struct Volume: Equatable {
    var level: Int?
    var isMuted: Bool?
    var acceptsLevel: Bool
}

extension Volume {
    init?(_ status: LGVolumeStatus?) {
        guard let status else { return nil }
        self.init(level: status.level, isMuted: status.isMuted, acceptsLevel: status.acceptsLevel)
    }
}

@Suite("LG payloads", .timeLimit(.minutes(1)))
struct LGPayloadTests {
    @Test func readsBothVolumeShapes() throws {
        let webOS5 = try LGFixtures.replyPayload("ssap-audio.json", "getVolume.webos5")
        #expect(Volume(LGVolumeStatus(payload: webOS5)) == Volume(level: 9, isMuted: false, acceptsLevel: true))
        let flat = try LGFixtures.replyPayload("ssap-audio.json", "getVolume.webos3-flat")
        #expect(Volume(LGVolumeStatus(payload: flat)) == Volume(level: 9, isMuted: false, acceptsLevel: true))
        let legacy = try LGFixtures.replyPayload("ssap-audio.json", "getStatus.legacy-capture")
        #expect(Volume(LGVolumeStatus(payload: legacy)) == Volume(level: 0, isMuted: false, acceptsLevel: true))
        let short = try LGFixtures.replyPayload("ssap-audio.json", "getStatus.short-capture")
        #expect(LGVolumeStatus(payload: short)?.level == 98)
        let push = try LGFixtures.replyPayload("ssap-audio.json", "getVolume.setVolume-push-capture")
        #expect(LGVolumeStatus(payload: push)?.level == 25)
    }

    @Test func externalSpeakersReportNoLevel() {
        let status: JSONValue = ["volume": -1, "muteStatus": false, "adjustVolume": false, "maxVolume": 100]
        let soundbar = Volume(LGVolumeStatus(payload: ["volumeStatus": status]))
        #expect(soundbar == Volume(level: nil, isMuted: false, acceptsLevel: false))
        let aboveMaximum: JSONValue = ["volume": 60, "maxVolume": 50]
        #expect(LGVolumeStatus(payload: ["volumeStatus": aboveMaximum]) == nil)
        let fraction = Volume(LGVolumeStatus(payload: ["volume": 12.5, "muted": true]))
        #expect(fraction == Volume(level: nil, isMuted: true, acceptsLevel: false))
        #expect(LGVolumeStatus(payload: ["volume": -0.0]) == nil)
        #expect(LGVolumeStatus(payload: ["returnValue": true]) == nil)
    }

    @Test func readsPowerStates() throws {
        let payload = try LGFixtures.replyPayload("ssap-power.json", "getPowerState")
        let active = try #require(LGPowerState(payload: payload))
        #expect(!active.isTurningOff)
        #expect(!active.isScreenOff)
        let turnOff = try LGFixtures.frames("subscriptions.json", "power-state.turn-off", from: "tv")
        let processing = try #require(turnOff.last).payloadObject()
        #expect(LGPowerState(payload: processing)?.isTurningOff == true)
        let quickStart = try LGFixtures.frames("subscriptions.json", "power-state.quick-start", from: "tv")
        let standby = try #require(quickStart.last).payloadObject()
        #expect(LGPowerState(payload: standby)?.isTurningOff == true)
        let screen = try LGFixtures.frames("subscriptions.json", "power-state.screen-off-on", from: "tv")
        let states = try screen.map { try $0.payloadObject() }.compactMap { LGPowerState(payload: $0) }
        #expect(states.map(\.isScreenOff) == [false, true, false])
        #expect(LGPowerState(payload: ["state": 3]) == nil)
        #expect(LGPowerState(payload: ["state": .string(String(repeating: "x", count: 65))]) == nil)
    }

    @Test func processingTextsThatMeanOff() throws {
        let frames = try LGFixtures.frames("subscriptions.json", "power-state.processing-capture", from: "tv")
        let states = try frames.map { try #require(LGPowerState(payload: try $0.payloadObject())) }
        #expect(states.map(\.isTurningOff) == [true, true, true, true, false, false, false, true, false])
    }

    @Test func readsTheForegroundApp() throws {
        let payload = try LGFixtures.replyPayload("ssap-apps.json", "getForegroundAppInfo")
        #expect(LGForegroundApp.appID(from: payload) == LGForegroundApp.liveTV)
        #expect(LGForegroundApp.appID(from: ["appId": ""]) == nil)
        #expect(LGForegroundApp.appID(from: ["appId": 7]) == nil)
    }

    @Test func readsServiceNames() throws {
        let names = LGServices.names(from: try LGFixtures.replyPayload("ssap-system.json", "getServiceList"))
        #expect(names.isSuperset(of: ["api", "audio", "media.controls", "system.launcher", "tv"]))
        #expect(names.count == 12)
        #expect(LGServices.names(from: ["services": "tv"]).isEmpty)
    }

    @Test func wakeAddressesAreWiredThenWiFi() throws {
        let payload = try LGFixtures.replyPayload("ssap-system.json", "getinfo")
        let macs = LGNetworkInfo.macAddresses(from: payload).map(\.description)
        #expect(macs == [LGFixtures.wiredMAC, LGFixtures.wifiMAC])
        let unusable: [String: JSONValue] = [
            "wiredInfo": ["macAddress": "00:00:00:00:00:00"],
            "wifiInfo": ["macAddress": "01:00:5E:00:00:01"],
            "p2pInfo": ["macAddress": "00:00:5E:00:53:03"],
        ]
        #expect(LGNetworkInfo.macAddresses(from: unusable).isEmpty)
        #expect(LGNetworkInfo.macAddresses(from: ["wiredInfo": ["macAddress": "not a mac"]]).isEmpty)
    }

    @Test func storedAddressesRoundTrip() throws {
        let macs = try [LGFixtures.wiredMAC, LGFixtures.wifiMAC].map { try #require(MACAddress($0)) }
        var credentials = DeviceCredentials()
        credentials.extras[LGCredentialKey.macAddresses] = LGCredentialKey.text(macs)
        #expect(LGCredentialKey.storedMACAddresses(credentials) == macs)
        credentials.extras[LGCredentialKey.macAddresses] = "garbage,\(LGFixtures.wifiMAC)"
        #expect(LGCredentialKey.storedMACAddresses(credentials).map(\.description) == [LGFixtures.wifiMAC])
        #expect(LGCredentialKey.storedMACAddresses(DeviceCredentials()).isEmpty)
    }

    @Test func readsTextFieldFocus() throws {
        let frames = try LGFixtures.frames("ssap-ime.json", "registerRemoteKeyboard", from: "tv")
        let payloads = try frames.map { try $0.payloadObject() }
        #expect(payloads.map { LGKeyboard.isFocused($0) } == [nil, true])
    }

    @Test func readsLaunchPoints() throws {
        let payload = try LGFixtures.replyPayload("ssap-apps.json", "listLaunchPoints")
        let apps = try #require(LGLaunchPoints.apps(from: payload, tvHost: LGFixtures.tvHost))
        #expect(apps.map(\.id) == ["com.webos.app.livetv", "netflix", "youtube.leanback.v4", "com.webos.app.browser"])
        #expect(apps.map(\.name) == ["Live TV", "Netflix", "YouTube", "Web Browser"])
        #expect(apps.allSatisfy { $0.iconURL?.absoluteString.hasPrefix("http://192.168.1.50:3000/resources/") == true })
        #expect(LGLaunchPoints.apps(from: ["returnValue": true], tvHost: LGFixtures.tvHost) == nil)
    }

    @Test func readsLaunchPointChanges() throws {
        let frames = try LGFixtures.frames("subscriptions.json", "launch-points.delta", from: "tv")
        let removal = try #require(frames.last).payloadObject()
        #expect(LGLaunchPoints.change(from: removal, tvHost: LGFixtures.tvHost) == .remove(id: "youtube.leanback.v4"))
        let added: [String: JSONValue] = ["id": "com.example.app", "title": "Example", "change": "added"]
        let change = LGLaunchPoints.change(from: added, tvHost: LGFixtures.tvHost)
        #expect(change == .upsert(TVApp(id: "com.example.app", name: "Example")))
        #expect(LGLaunchPoints.change(from: ["id": "x"], tvHost: LGFixtures.tvHost) == nil)
    }

    @Test func readsInputs() throws {
        let payload = try LGFixtures.replyPayload("ssap-tv.json", "getExternalInputList")
        let inputs = try #require(LGInputs.inputs(from: payload))
        #expect(inputs.map(\.id) == ["HDMI_1", "HDMI_2", "HDMI_3", "HDMI_4"])
        #expect(inputs.map(\.name) == ["PC", "HDMI 2", "HDMI 3", "HDMI 4"])
        #expect(LGInputs.inputs(from: ["returnValue": true]) == nil)
    }

    @Test func readsChannels() throws {
        let payload = try LGFixtures.replyPayload("ssap-tv.json", "getChannelList")
        let channels = try #require(LGChannels.channels(from: payload))
        #expect(channels.map(\.id) == ["1_25_14_14_2_514_8441", "1_25_15_15_2_515_8442", "1_31_16_16_3_516_8443"])
        #expect(channels.map(\.number) == ["14", "15", "16"])
        #expect(channels.map(\.name) == ["Channel Fourteen", "BFM TV", "Channel Sixteen"])
        let list: JSONValue = [
            ["channelId": "a", "channelNumber": "1", "isInvisible": true],
            ["channelId": "b", "channelNumber": "2", "isSkipped": true],
            ["channelId": "c", "channelNumber": "3"],
            ["channelId": "c", "channelNumber": "3"],
            ["channelNumber": "4"],
        ]
        #expect(LGChannels.channels(from: ["channelList": list])?.map(\.id) == ["c"])
    }

    @Test func iconsOnlyFromTheTV() {
        let host = LGFixtures.tvHost
        #expect(LGIcons.url("http://192.168.1.50:3000/resources/a/icon.png", tvHost: host) != nil)
        #expect(LGIcons.url("https://192.168.1.50/icon.png", tvHost: host) != nil)
        #expect(LGIcons.url("http://203.0.113.7/icon.png", tvHost: host) == nil)
        #expect(LGIcons.url("file:///etc/passwd", tvHost: host) == nil)
        #expect(LGIcons.url("http://user:secret@192.168.1.50/icon.png", tvHost: host) == nil)
        #expect(LGIcons.url("javascript:alert(1)", tvHost: host) == nil)
        #expect(LGIcons.url(nil, tvHost: host) == nil)
    }

    @Test func cleansDisplayNames() {
        #expect(LGText.displayName("  Netflix \n") == "Netflix")
        #expect(LGText.displayName("Live\u{0}TV\u{202E}\u{2028}") == "LiveTV")
        #expect(LGText.displayName("\u{2066}\u{200F}") == nil)
        #expect(LGText.displayName(String(repeating: "é", count: 300))?.count == LGText.maximumNameLength)
        #expect(LGText.displayName("Canal+ «HD» 📺") == "Canal+ «HD» 📺")
        #expect(LGText.displayName(nil) == nil)
    }

    @Test func checksIdentifiers() {
        #expect(LGText.identifier("1_25_14_14_2_514_8441") == "1_25_14_14_2_514_8441")
        #expect(LGText.identifier("") == nil)
        #expect(LGText.identifier("a\u{7}b") == nil)
        #expect(LGText.identifier(String(repeating: "a", count: 513)) == nil)
        #expect(LGText.identifier(String(repeating: "a", count: 512)) != nil)
    }

    @Test func checksClientKeys() throws {
        let payload = try LGFixtures.replyPayload("handshake.json", "register.client-key-reuse")
        #expect(try LGClientKey.parse(payload) == LGFixtures.clientKey)
        #expect(try LGClientKey.parse([:]) == nil)
        #expect(try LGClientKey.parse(["client-key": .null]) == nil)
        #expect(throws: TVError.self) { try LGClientKey.parse(["client-key": 12_345]) }
        #expect(throws: TVError.self) { try LGClientKey.parse(["client-key": "has space"]) }
        #expect(throws: TVError.self) { try LGClientKey.parse(["client-key": ""]) }
        #expect(throws: TVError.self) {
            try LGClientKey.parse(["client-key": .string(String(repeating: "a", count: 257))])
        }
    }

    @Test func comparesHosts() {
        #expect(LGHost.isSame("192.168.1.50", as: "192.168.1.50"))
        #expect(!LGHost.isSame("192.168.1.51", as: "192.168.1.50"))
        #expect(LGHost.isSame("[fe80::1%en0]", as: "fe80::1"))
        #expect(LGHost.isSame("TV.local", as: "tv.local"))
        #expect(!LGHost.isSame("", as: ""))
    }

    @Test func readsMajorVersions() {
        #expect(LGHelloInfo.majorVersion("11.2.0") == 11)
        #expect(LGHelloInfo.majorVersion("4") == 4)
        #expect(LGHelloInfo.majorVersion("1234.0") == nil)
        #expect(LGHelloInfo.majorVersion("-1.0") == nil)
        #expect(LGHelloInfo.majorVersion("") == nil)
    }
}
