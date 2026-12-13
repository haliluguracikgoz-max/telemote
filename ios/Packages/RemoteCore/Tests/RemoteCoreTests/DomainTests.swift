import Foundation
import Testing

@testable import RemoteCore

@Suite("MAC addresses")
struct MACAddressTests {
    @Test(arguments: ["aa:bb:cc:dd:ee:0f", "AA-BB-CC-DD-EE-0F", "aabb.ccdd.ee0f", "aabbccddee0f"])
    func parsesCommonFormats(_ text: String) throws {
        let mac = try #require(MACAddress(text))
        #expect(mac.bytes == [0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0x0F])
        #expect(mac.description == "AA:BB:CC:DD:EE:0F")
    }

    @Test(arguments: ["", "aa:bb:cc:dd:ee", "aa:bb:cc:dd:ee:ff:00", "aa:bb:cc:dd:ee:gg", "aa/bb/cc/dd/ee/ff"])
    func rejectsMalformedInput(_ text: String) {
        #expect(MACAddress(text) == nil)
    }

    @Test func roundTripsThroughJSON() throws {
        let mac = try #require(MACAddress("01:23:45:67:89:ab"))
        let data = try JSONEncoder().encode(mac)
        #expect(String(decoding: data, as: UTF8.self) == "\"01:23:45:67:89:AB\"")
        #expect(try JSONDecoder().decode(MACAddress.self, from: data) == mac)
    }
}

@Suite("Commands")
struct CommandTests {
    static let samples: [Command] = [
        .key(.volumeUp, .tap),
        .key(.select, .down),
        .text("Hello, dünya ٣"),
        .deleteBackward(count: 3),
        .submitText,
        .setVolume(15),
        .setMute(true),
        .launchApp(id: "12", deepLink: nil),
        .launchApp(id: "netflix", deepLink: "content-id-1"),
        .switchInput(id: "HDMI_2"),
        .openChannel(id: "7-1"),
        .powerOn,
        .powerOff,
        .screenOff,
        .pointerMove(dx: 1.5, dy: -2),
        .pointerClick,
        .pointerScroll(dx: 0, dy: 12),
    ]

    @Test(arguments: samples)
    func roundTripsThroughJSON(_ command: Command) throws {
        let data = try JSONEncoder().encode(command)
        #expect(try JSONDecoder().decode(Command.self, from: data) == command)
    }

    @Test func usesAStableWireFormat() throws {
        let json = #"{"type":"key","key":"volumeUp"}"#
        #expect(try JSONDecoder().decode(Command.self, from: Data(json.utf8)) == .key(.volumeUp, .tap))
    }

    @Test(arguments: [
        #"{"type":"setVolume","level":101}"#,
        #"{"type":"setVolume","level":-1}"#,
        #"{"type":"deleteBackward","count":0}"#,
        #"{"type":"launchApp","id":""}"#,
        #"{"type":"pointerMove","dx":1e9,"dy":0}"#,
        #"{"type":"teleport"}"#,
        #"{"type":"key","key":"selfDestruct"}"#,
        #"{}"#,
        #"[]"#,
    ])
    func rejectsInvalidCommands(_ json: String) {
        #expect(throws: (any Error).self) {
            try JSONDecoder().decode(Command.self, from: Data(json.utf8))
        }
    }

    @Test func rejectsOversizedText() {
        let json = #"{"type":"text","text":""# + String(repeating: "a", count: 1_001) + #""}"#
        #expect(throws: (any Error).self) {
            try JSONDecoder().decode(Command.self, from: Data(json.utf8))
        }
    }

    @Test func plansRoundTripAndEnforceLimits() throws {
        let plan = CommandPlan(steps: [
            .init(.powerOn, delayAfterMilliseconds: 8_000),
            .init(.switchInput(id: "HDMI_2")),
            .init(.setVolume(15)),
        ])
        let data = try JSONEncoder().encode(plan)
        #expect(try JSONDecoder().decode(CommandPlan.self, from: data) == plan)

        let tooSlow = #"{"steps":[{"command":{"type":"powerOn"},"delayAfterMilliseconds":60001}]}"#
        #expect(throws: (any Error).self) {
            try JSONDecoder().decode(CommandPlan.self, from: Data(tooSlow.utf8))
        }
    }

    @Test func digitsMapToNumberPadKeys() {
        #expect(RemoteKey.digit(0) == .digit0)
        #expect(RemoteKey.digit(9) == .digit9)
        #expect(RemoteKey.digit(10) == nil)
        #expect(RemoteKey.volumeUp.repeatsWhileHeld)
        #expect(!RemoteKey.power.repeatsWhileHeld)
    }
}

@Suite("Pairing codes")
struct PairingCodeTests {
    @Test func normalizesHexCodes() {
        #expect(CodeFormat.sixHex.normalized("a1 b2-c3") == "A1B2C3")
        #expect(CodeFormat.sixHex.normalized("A1B2C") == nil)
        #expect(CodeFormat.sixHex.normalized("A1B2CG") == nil)
    }

    @Test func acceptsDigitsFromAnyScript() {
        #expect(CodeFormat.fourDigits.normalized("٤٥٦٧") == "4567")
        #expect(CodeFormat.fourDigits.normalized("12 34") == "1234")
        #expect(CodeFormat.fourDigits.normalized("12a4") == nil)
    }

    @Test func ignoresTheTurkishDottedI() {
        // "i" is never a hex digit, in any locale.
        #expect(CodeFormat.sixHex.normalized("ABCDEi") == nil)
    }
}

@Suite("Credentials")
struct CredentialTests {
    @Test func descriptionsNeverContainSecrets() {
        let credentials = DeviceCredentials(token: "secret-token", clientKey: "secret-key")
        let rendered = [
            String(describing: credentials),
            String(reflecting: credentials),
            "\(credentials)",
        ]
        for text in rendered {
            #expect(!text.contains("secret"))
        }
        var dumped = ""
        dump(credentials, to: &dumped)
        #expect(!dumped.contains("secret"))
    }

    @Test func inMemoryStoreSavesAndDeletes() async throws {
        let store = InMemoryCredentialStore()
        let id = DeviceID.random()
        try await store.setCredentials(DeviceCredentials(token: "t"), for: id)
        #expect(try await store.credentials(for: id)?.token == "t")
        try await store.setCredentials(nil, for: id)
        #expect(try await store.credentials(for: id) == nil)
    }
}
