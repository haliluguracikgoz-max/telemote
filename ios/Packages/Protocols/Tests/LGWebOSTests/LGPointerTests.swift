import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import LGWebOS

@Suite("LG pointer socket", .timeLimit(.minutes(1)))
struct LGPointerTests {
    static let token = "0123456789abcdef0123456789abcdef01234567"
    static let socketPath = "wss://192.168.1.50:3001/resources/\(token)/netinput.pointer.sock"
    static let tls = LGEndpoint(usesTLS: true, port: 3_001)
    static let plain = LGEndpoint(usesTLS: false, port: 3_000)

    @Test func messagesMatchTheFixtures() throws {
        let keys: [RemoteKey] = [.up, .down, .left, .right, .select, .back, .home, .digit5, .red]
        let buttons = try keys.map { try #require(LGKeyMap.buttonName(for: $0)) }
        let expected = try LGFixtures.texts("pointer.json", "session.buttons", from: "client", on: "pointer")
        #expect(buttons.map { LGPointerMessage.button($0).text } == expected)
        let session = try LGFixtures.texts("pointer.json", "session.pointer", from: "client", on: "pointer")
        let messages: [LGPointerMessage] = [
            .move(dx: 10, dy: -5, drag: false), .move(dx: 3, dy: 4, drag: true), .click,
        ]
        #expect(messages.map(\.text) + [LGPointerMessage.scroll(dx: 0, dy: 3).text] == session)
    }

    @Test func everyButtonNameIsKnown() throws {
        let file = try LGFixtures.file("pointer.json")
        let names = (file["buttonNames"]?.arrayValue ?? []) + (file["buttonNamesExtra"]?.arrayValue ?? [])
        let known = Set(names.compactMap(\.stringValue))
        let used = RemoteKey.allCases.compactMap { LGKeyMap.buttonName(for: $0) }
        #expect(!used.isEmpty)
        #expect(Set(used).isSubset(of: known))
        #expect(!used.contains("POWER"))
    }

    @Test func movesCarryTheirFractions() {
        let moves: [[Double]] = [[1.5, -0.25], [0.25, -0.25], [0.25, -0.5], [-0.25, 0], [-0.75, 0]]
        #expect(Self.steps(moves) == [[1, 0], [0, 0], [1, -1], [0, 0], [-1, 0]])
    }

    @Test func movesAreCapped() {
        #expect(Self.steps([[.nan, .infinity], [1e9, -1e9]]) == [[0, 0], [10_000, -10_000]])
        #expect(LGPointerRemainder.capped(-.infinity) == 0)
        #expect(LGPointerRemainder.capped(42.5) == 42.5)
    }

    /// The whole pixels sent for each move `[dx, dy]`, in order.
    static func steps(_ moves: [[Double]]) -> [[Int]] {
        var remainder = LGPointerRemainder()
        return moves.map { move in
            let step = remainder.add(dx: move.first ?? 0, dy: move.last ?? 0)
            return [step.dx, step.dy]
        }
    }

    @Test func followsTheSocketPathOfTheTV() throws {
        let secure = LGPointerSocket.url(socketPath: Self.socketPath, tvHost: LGFixtures.tvHost, main: Self.tls)
        #expect(secure?.absoluteString == Self.socketPath)
        let payload = try LGFixtures.replyPayload("pointer.json", "getPointerInputSocket.ws")
        let path = try #require(payload["socketPath"]?.stringValue)
        let upgraded = LGPointerSocket.url(socketPath: path, tvHost: LGFixtures.tvHost, main: Self.tls)
        #expect(upgraded?.absoluteString == Self.socketPath)
        let plain = LGPointerSocket.url(socketPath: path, tvHost: LGFixtures.tvHost, main: Self.plain)
        #expect(plain?.absoluteString == path)
    }

    @Test(arguments: [
        "wss://203.0.113.7:3001/resources/0123456789abcdef/netinput.pointer.sock",
        "file:///etc/passwd",
        "https://192.168.1.50:3001/resources/0123456789abcdef/netinput.pointer.sock",
        "wss://user:pw@192.168.1.50:3001/resources/0123456789abcdef/netinput.pointer.sock",
        "wss://192.168.1.50:3001/resources/0123456789abcdef/netinput.pointer.sock?x=1",
        "wss://192.168.1.50:3001/resources/0123456789abcdef/netinput.pointer.sock#top",
        "wss://192.168.1.50:3001/resources/../netinput.pointer.sock",
        "wss://192.168.1.50:3001/resources//netinput.pointer.sock",
        "wss://192.168.1.50:3001/resources/abc-def/netinput.pointer.sock",
        "wss://192.168.1.50:3001/resources/abc/other.sock",
        "wss://192.168.1.50:3001/resources/abc/def/netinput.pointer.sock",
        "",
    ])
    func refusesOtherSocketPaths(_ path: String) {
        #expect(LGPointerSocket.url(socketPath: path, tvHost: LGFixtures.tvHost, main: Self.tls) == nil)
    }

    @Test func refusesOverlongTokens() {
        let token = String(repeating: "a", count: 129)
        let path = "wss://192.168.1.50:3001/resources/\(token)/netinput.pointer.sock"
        #expect(LGPointerSocket.url(socketPath: path, tvHost: LGFixtures.tvHost, main: Self.tls) == nil)
        #expect(LGPointerSocket.isValidPath("/resources/\(String(repeating: "a", count: 128))/netinput.pointer.sock"))
    }
}

@Suite("LG keys and capabilities", .timeLimit(.minutes(1)))
struct LGKeyMapTests {
    static let services: Set<String> = ["tv", "media.controls"]

    @Test func keysUseThePointerSocketWhenThereIsOne() {
        #expect(LGKeyMap.route(for: .up, pointer: true, services: []) == .button("UP"))
        #expect(LGKeyMap.route(for: .select, pointer: true, services: []) == .button("ENTER"))
        #expect(LGKeyMap.route(for: .settings, pointer: true, services: []) == .button("MENU"))
        #expect(LGKeyMap.route(for: .captions, pointer: true, services: []) == .button("CC"))
        #expect(LGKeyMap.route(for: .input, pointer: true, services: [], releaseMajor: 11) == .button("INPUT_HUB"))
        #expect(LGKeyMap.route(for: .digit7, pointer: true, services: []) == .button("7"))
        #expect(LGKeyMap.route(for: .channelUp, pointer: true, services: Self.services) == .button("CHANNELUP"))
    }

    @Test func volumeMuteAndPowerUseSSAP() {
        for pointer in [true, false] {
            #expect(LGKeyMap.route(for: .volumeUp, pointer: pointer, services: []) == .request(LGURI.volumeUp))
            #expect(LGKeyMap.route(for: .volumeDown, pointer: pointer, services: []) == .request(LGURI.volumeDown))
            #expect(LGKeyMap.route(for: .mute, pointer: pointer, services: []) == .toggleMute)
            #expect(LGKeyMap.route(for: .power, pointer: pointer, services: []) == .powerOff)
            #expect(LGKeyMap.route(for: .powerOff, pointer: pointer, services: []) == .powerOff)
            #expect(LGKeyMap.route(for: .powerOn, pointer: pointer, services: []) == .powerOn)
        }
    }

    @Test func withoutThePointerSocketOnlySSAPKeysRemain() {
        #expect(LGKeyMap.route(for: .channelUp, pointer: false, services: Self.services) == .request(LGURI.channelUp))
        #expect(LGKeyMap.route(for: .play, pointer: false, services: Self.services) == .request(LGURI.mediaPlay))
        #expect(LGKeyMap.route(for: .channelUp, pointer: false, services: ["media.controls"]) == nil)
        #expect(LGKeyMap.route(for: .up, pointer: false, services: Self.services) == nil)
    }

    /// `INPUT_HUB` is seen working only from release 10, and the pointer socket reports no error for
    /// an unknown button (lg.md section 9.3).
    @Test func theInputKeyNeedsReleaseTen() {
        let hub = LGKeyRoute.button("INPUT_HUB")
        for release: Int? in [nil, 0, 4, 5, 9] {
            #expect(LGKeyMap.route(for: .input, pointer: true, services: Self.services, releaseMajor: release) == nil)
            #expect(LGKeyMap.route(for: .home, pointer: true, services: [], releaseMajor: release) == .button("HOME"))
        }
        for release in [10, 11, 12] {
            #expect(LGKeyMap.route(for: .input, pointer: true, services: [], releaseMajor: release) == hub)
        }
        #expect(LGKeyMap.route(for: .input, pointer: false, services: Self.services, releaseMajor: 11) == nil)
        #expect(LGKeyMap.inputHubReleaseMajor == 10)
    }

    @Test func someKeysHaveNoRoute() {
        for key: RemoteKey in [.search, .playPause, .skipForward, .skipBackward, .previousChannel, .buttonA] {
            #expect(LGKeyMap.route(for: key, pointer: true, services: Self.services) == nil, "\(key)")
        }
    }

    @Test func aMinimalTVOffersTheBasics() {
        let link = Self.link()
        let capabilities = LGCapabilities.capabilities(of: link, device: FakeLGTV.device())
        #expect(capabilities == [.volume, .mute, .power, .keyboard])
        let keys = LGCapabilities.keys(of: link, capabilities: capabilities)
        #expect(keys == [.volumeUp, .volumeDown, .mute, .power, .powerOff])
    }

    @Test func capabilitiesFollowWhatTheTVAnswered() {
        var link = Self.link()
        link.services = Self.services
        link.hello = LGHelloInfo(payload: ["deviceOSReleaseVersion": "4.4.3"])
        link.volume = LGVolumeStatus(payload: ["volume": 9, "muted": false])
        link.apps = [TVApp(id: "netflix", name: "Netflix")]
        link.inputs = []
        link.foregroundAppID = LGForegroundApp.liveTV
        let device = FakeLGTV.device(macAddress: LGFixtures.wiredMAC)
        let capabilities = LGCapabilities.capabilities(of: link, device: device)
        let expected: Set<Capability> = [
            .volume, .mute, .power, .keyboard, .channel, .mediaTransport, .absoluteVolume, .screenOff,
            .powerOn, .appList, .appLaunch, .deepLink, .inputList, .inputSwitch, .channelList,
        ]
        #expect(capabilities == expected)
        #expect(LGCapabilities.keys(of: link, capabilities: capabilities).contains(.powerOn))
    }

    @Test func thePointerSocketAddsNavigation() {
        var link = Self.link()
        link.pointerAvailable = true
        link.hello = LGHelloInfo(payload: ["deviceOSReleaseVersion": "3.5.0"])
        link.apps = [TVApp(id: "netflix", name: "Netflix", iconURL: URL(string: "http://192.168.1.50:3000/i.png"))]
        link.foregroundAppID = LGForegroundApp.liveTV
        let capabilities = LGCapabilities.capabilities(of: link, device: FakeLGTV.device())
        #expect(capabilities.isSuperset(of: [.dpad, .numberPad, .colorKeys, .pointer, .touchpad, .appIcons]))
        #expect(!capabilities.contains(.screenOff))
        #expect(!capabilities.contains(.channelList))
        #expect(!capabilities.contains(.powerOn))
        let keys = LGCapabilities.keys(of: link, capabilities: capabilities)
        #expect(keys.isSuperset(of: [.up, .select, .back, .home, .digit0, .red, .play, .captions]))
        #expect(!keys.contains(.powerOn))
        #expect(!keys.contains(.input))
    }

    static func link() -> LGLink {
        LGLink(id: 1, connection: FakeWebSocketConnection(), endpoint: LGPointerTests.tls, clock: ContinuousClock())
    }
}
