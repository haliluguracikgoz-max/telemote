import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import LGWebOS

/// The bounds every parser of TV data keeps (`brokenBounds(of:)`, used by the structural fuzzing),
/// and inputs at and past each cap: long lists and texts, frames at the 8 MiB limit, mutated icon
/// URLs, and frames the controller ignores.
extension LGFuzzTests {
    typealias Bound = (name: String, holds: Bool)

    /// Lists longer than any TV sends: each parser keeps its cap and the first entries.
    @Test func longListsAreCapped() throws {
        let name = JSONValue.string(String(repeating: "N", count: 300))
        let points = Self.list(LGLaunchPoints.maximumCount * 2) { ["id": .string("app.\($0)"), "title": name] }
        let apps = try #require(LGLaunchPoints.apps(from: ["launchPoints": points], tvHost: LGFixtures.tvHost))
        #expect(apps.count == LGLaunchPoints.maximumCount)
        #expect(apps.first?.id == "app.0")
        #expect(apps.allSatisfy { $0.name.count == LGText.maximumNameLength })

        let devices = Self.list(LGInputs.maximumCount * 2) { ["id": .string("HDMI_\($0)"), "label": name] }
        let inputs = try #require(LGInputs.inputs(from: ["devices": devices]))
        #expect(inputs.count == LGInputs.maximumCount)
        #expect(inputs.allSatisfy { $0.name.count == LGText.maximumNameLength })

        let rows = Self.list(LGChannels.maximumCount + 1_000) { index in
            ["channelId": .string("ch.\(index)"), "channelName": .string("C\(index)")]
        }
        let channels = try #require(LGChannels.channels(from: ["channelList": rows]))
        #expect(channels.count == LGChannels.maximumCount)
        #expect(channels.last?.name == "C\(LGChannels.maximumCount - 1)")

        let services = Self.list(1_000) { ["name": .string("service.\($0)")] }
        #expect(LGServices.names(from: ["services": services]).count == 256)
    }

    /// Texts longer than any TV sends: cut to their caps or refused.
    @Test func longTextsAreCappedOrRefused() {
        let long = String(repeating: "7", count: 5_000)
        let host = LGFixtures.tvHost
        #expect(SSAPError(errorString: "500 \(long)").message.count == SSAPError.maximumMessageLength)
        #expect(SSAPError(errorString: long).message.count == SSAPError.maximumMessageLength)
        #expect(LGPowerState(payload: ["state": .string(long)]) == nil)
        #expect(LGPowerState(payload: ["state": "Active", "processing": .string(long)])?.processing?.count == 64)
        #expect(LGText.identifier(String(repeating: "a", count: LGText.maximumIdentifierBytes)) != nil)
        #expect(LGText.identifier(String(repeating: "a", count: LGText.maximumIdentifierBytes + 1)) == nil)
        #expect(throws: TVError.self) { try LGClientKey.parse(["client-key": .string(long)]) }
        #expect(LGHelloInfo.majorVersion("\(long).0") == nil)
        let path = "wss://\(host):3001/resources/\(long)/netinput.pointer.sock"
        #expect(LGPointerSocket.url(socketPath: path, tvHost: host, main: Self.main) == nil)
        #expect(LGIcons.url("http://\(host):3000/\(long).png", tvHost: host) == nil)
        let network: [String: JSONValue] = ["wiredInfo": ["macAddress": .string("a8:23:fe:01:02:03 \(long)")]]
        #expect(LGNetworkInfo.macAddresses(from: network).isEmpty)
    }

    /// An app or input without a usable title or label is named by its id, cleaned like any name.
    /// With neither a displayable title nor a displayable id it is left out.
    @Test func namesFromIDsAreCleaned() throws {
        let spoofed = "\u{202E}gnp.exe\u{2028}app"
        let long = String(repeating: "i", count: 300)
        let points: JSONValue = [
            ["id": .string(spoofed)],
            ["id": .string(long), "title": 7],
            ["id": "\u{202E}\u{2066}"],
        ]
        let apps = try #require(LGLaunchPoints.apps(from: ["launchPoints": points], tvHost: LGFixtures.tvHost))
        #expect(apps.map(\.id) == [spoofed, long])
        #expect(apps.map(\.name) == ["gnp.exeapp", String(long.prefix(LGText.maximumNameLength))])
        let devices: JSONValue = [["id": .string(spoofed), "label": ""], ["id": "\u{2066}"]]
        #expect(LGInputs.inputs(from: ["devices": devices]) == [TVInput(id: spoofed, name: "gnp.exeapp")])
    }

    /// A frame of exactly 8 MiB, the most the app's WebSocket transport takes, is read; a byte more
    /// is refused before parsing.
    @Test func framesUpToTheSizeLimitAreRead() throws {
        let head = #"{"type":"response","id":"1","payload":{"blob":""#
        let tail = #""}}"#
        let filler = SSAPCodec.limits.maximumBytes - head.utf8.count - tail.utf8.count
        let largest = try SSAPCodec.decode(head + String(repeating: "A", count: filler) + tail)
        #expect(largest.testPayload?["blob"]?.stringValue?.utf8.count == filler)
        #expect(throws: TVError.protocolViolation("JSON too large")) {
            try SSAPCodec.decode(head + String(repeating: "A", count: filler + 1) + tail)
        }
    }

    /// Mutated icon URLs from the fixtures: whatever `LGIcons` accepts is on the TV, over http or
    /// https, without a user or a password.
    @Test func iconURLsStayOnTheTV() async throws {
        let points = try LGFixtures.replyPayload("ssap-apps.json", "listLaunchPoints")["launchPoints"]?.arrayValue
        let seeds = (points ?? []).flatMap { point in
            ["icon", "largeIcon"].compactMap { point[$0]?.stringValue }
        }
        try #require(seeds.count >= 4)
        var generator = SplitMix64(seed: 0x4943_4F4E_5552_4C53)
        var escapes: [String] = []
        for round in 0..<Self.rounds {
            if round.isMultiple(of: Self.yieldInterval) {
                await Task.yield()
            }
            let raw = Self.mutate(seeds[round % seeds.count], using: &generator)
            if let url = LGIcons.url(raw, tvHost: LGFixtures.tvHost), !Self.iconStaysOnTheTV(url) {
                escapes.append(raw)
            }
        }
        #expect(escapes.isEmpty, "\(escapes.prefix(5))")
    }

    /// Binary frames on the main socket, and anything on the pointer socket, where the TV sends
    /// nothing: ignored, and both sockets keep working.
    @Test func binaryFramesAndPointerChatterAreIgnored() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        let main = try #require(tv.core.latestMain)
        let pointer = try #require(tv.core.latestPointer)
        let junk: [WebSocketMessage] = [
            .binary(Data()),
            .binary(Data([0xC3, 0x28, 0x7B])),
            .binary(Data(repeating: 0x7B, count: 1 << 20)),
            .text(""),
            .text("type:button\nname:HOME\n\n"),
            .text(String(repeating: "{", count: 100_000)),
        ]
        for message in junk {
            pointer.receive(message)
            if case .binary = message {
                main.receive(message)
            }
        }
        try await controller.perform(.setMute(false))
        try await controller.perform(.key(.home, .tap))
        #expect(await controller.state.connection == .connected)
        #expect(main.closed == false)
        #expect(tv.core.pointerCount == 1)
        #expect(pointer.sentText == [LGPointerMessage.button("HOME").text])
    }

    // MARK: - Bounds

    /// The bounds `payload` breaks, by name: what every parser of TV data promises for any input.
    static func brokenBounds(of payload: [String: JSONValue]) -> [String] {
        let bounds = stateBounds(payload) + listBounds(payload) + handshakeBounds(payload)
        return bounds.filter { !$0.holds }.map { $0.name }
    }

    /// Volume, power, foreground app, keyboard focus and the outcome of a reply.
    static func stateBounds(_ payload: [String: JSONValue]) -> [Bound] {
        let volume = LGVolumeStatus(payload: payload)
        let level = volume?.level
        let levelInRange = level.map { (0...100).contains($0) } ?? true
        let settable = volume?.acceptsLevel != true || level != nil
        let power = LGPowerState(payload: payload)
        let state = (power?.state.utf8.count ?? 0) <= 64
        let processing = (power?.processing?.count ?? 0) <= 64
        let appID = LGForegroundApp.appID(from: payload).map(isIdentifier) ?? true
        let focus = LGKeyboard.isFocused(payload) == payload["currentWidget"]?["focus"]?.boolValue
        let failed = isFailure(.response(id: "1", payload: payload))
        let outcome = failed == (payload["returnValue"]?.boolValue == false)
        return [
            ("volume level in 0...100", levelInRange),
            ("volume settable only with a level", settable),
            ("power state of 64 bytes at most", state),
            ("power processing of 64 characters at most", processing),
            ("foreground app id", appID),
            ("keyboard focus only from a boolean", focus),
            ("a reply fails only with returnValue false", outcome),
        ]
    }

    /// Apps, an app change, inputs, channels, services and MAC addresses.
    static func listBounds(_ payload: [String: JSONValue]) -> [Bound] {
        let host = LGFixtures.tvHost
        let apps = LGLaunchPoints.apps(from: payload, tvHost: host).map(appsAreBounded) ?? true
        let change = LGLaunchPoints.change(from: payload, tvHost: host).map(changeIsBounded) ?? true
        let inputs = LGInputs.devices(from: payload).map(inputsAreBounded) ?? true
        let channels = LGChannels.channels(from: payload).map(channelsAreBounded) ?? true
        let services = LGServices.names(from: payload).count <= 256
        let addresses = LGNetworkInfo.macAddresses(from: payload)
        let wakeable = addresses.count <= 2 && addresses.allSatisfy(isWakeable)
        return [
            ("apps", apps),
            ("app change", change),
            ("inputs", inputs),
            ("channels", channels),
            ("services", services),
            ("MAC addresses", wakeable),
        ]
    }

    /// Hello, the client key, the model name and the pointer socket.
    static func handshakeBounds(_ payload: [String: JSONValue]) -> [Bound] {
        let hello = LGHelloInfo(payload: payload)
        let deviceID = hello.deviceUUID.map(isIdentifier) ?? true
        let release = hello.releaseMajor.map { (0...999).contains($0) } ?? true
        let key = (try? LGClientKey.parse(payload)).map(LGClientKey.isUsable) ?? true
        let model = LGText.displayName(payload["modelName"]?.stringValue).map(isName) ?? true
        let path = payload["socketPath"]?.stringValue
        let url = path.flatMap { LGPointerSocket.url(socketPath: $0, tvHost: LGFixtures.tvHost, main: Self.main) }
        let pointer = url.map(staysOnTheTV) ?? true
        return [
            ("hello device id", deviceID),
            ("hello release number", release),
            ("client key", key),
            ("model name", model),
            ("pointer socket on the TV", pointer),
        ]
    }

    /// Within the cap; ids that can go back to the TV, clean names, icons on the TV.
    static func appsAreBounded(_ apps: [TVApp]) -> Bool {
        let clean = apps.allSatisfy { isIdentifier($0.id) && isName($0.name) }
        let iconsOnTheTV = apps.allSatisfy { $0.iconURL.map(iconStaysOnTheTV) ?? true }
        return apps.count <= LGLaunchPoints.maximumCount && clean && iconsOnTheTV
    }

    static func changeIsBounded(_ change: LGLaunchPoints.Change) -> Bool {
        switch change {
        case .upsert(let app): appsAreBounded([app])
        case .remove(let id): isIdentifier(id)
        }
    }

    static func inputsAreBounded(_ inputs: [LGInput]) -> Bool {
        let named = inputs.allSatisfy { isIdentifier($0.input.id) && isName($0.input.name) }
        let apps = inputs.allSatisfy { $0.appID.map(isIdentifier) ?? true }
        return named && apps && inputs.count <= LGInputs.maximumCount
    }

    static func channelsAreBounded(_ channels: [TVChannel]) -> Bool {
        let clean = channels.allSatisfy { channel in
            isIdentifier(channel.id) && (channel.name.map(isName) ?? true) && (channel.number.map(isName) ?? true)
        }
        return channels.count <= LGChannels.maximumCount && clean
    }

    /// Unicast and not all zeros: an address Wake-on-LAN can use.
    static func isWakeable(_ address: MACAddress) -> Bool {
        address.bytes.contains { $0 != 0 } && address.bytes.first.map { $0 & 0x01 == 0 } == true
    }

    /// What `LGText.identifier` promises: not empty, 512 bytes at most, no control characters.
    static func isIdentifier(_ text: String) -> Bool {
        let control = text.unicodeScalars.contains { $0.properties.generalCategory == .control }
        return !text.isEmpty && text.utf8.count <= LGText.maximumIdentifierBytes && !control
    }

    /// What `LGText.displayName` promises: not empty, 128 characters at most, clean.
    static func isName(_ text: String) -> Bool {
        !text.isEmpty && text.count <= LGText.maximumNameLength && isClean(text)
    }

    /// The TV itself, over http or https, without a user or a password.
    static func iconStaysOnTheTV(_ url: URL) -> Bool {
        guard let components = URLComponents(url: url, resolvingAgainstBaseURL: false),
            let scheme = components.scheme?.lowercased(),
            scheme == "http" || scheme == "https",
            components.host == LGFixtures.tvHost,
            components.user == nil, components.password == nil
        else { return false }
        return true
    }

    /// A JSON array of `count` elements made by `element`.
    static func list(_ count: Int, _ element: (Int) -> JSONValue) -> JSONValue {
        .array((0..<count).map(element))
    }
}
