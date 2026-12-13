import Foundation
import Testing

@testable import RemoteCore

/// Commands come from stored macros, widgets and intents; MAC addresses from TVs and the saved TV
/// list. Random, mutated and truncated input must never crash their parsers, and whatever they
/// accept stays within the limits. Seeds are fixed, so a failure always reproduces.
@Suite("Command and MAC fuzzing", .timeLimit(.minutes(1)))
struct CommandFuzzTests {
    static let commands: [Command] = [
        .key(.volumeUp, .tap),
        .key(.select, .down),
        .text("Hello, TV"),
        .deleteBackward(count: 3),
        .submitText,
        .setVolume(15),
        .setMute(true),
        .launchApp(id: "netflix", deepLink: "m=1"),
        .launchApp(id: "youtube", deepLink: nil),
        .switchInput(id: "HDMI_2"),
        .openChannel(id: "7-1"),
        .powerOn,
        .powerOff,
        .screenOff,
        .pointerMove(dx: 3.5, dy: -2),
        .pointerClick,
        .pointerScroll(dx: 0, dy: 120),
    ]

    static let plan = CommandPlan(steps: [
        .init(.powerOn, delayAfterMilliseconds: 8_000),
        .init(.switchInput(id: "HDMI_2"), delayAfterMilliseconds: 500),
        .init(.setVolume(15)),
        .init(.launchApp(id: "netflix", deepLink: "m=1")),
        .init(.text("movie night")),
    ])

    @Test func mutatedCommandsDecodeOnlyWithinTheLimits() throws {
        let seeds = try Self.commands.map { try Self.encode($0) }
        for (command, seed) in zip(Self.commands, seeds) {
            #expect(try JSONDecoder().decode(Command.self, from: seed) == command)
        }
        var random = SplitMix64(seed: 0x7E1E_0011)
        var decoded = 0
        for _ in 0..<4_000 {
            let seed = seeds[Int.random(in: seeds.indices, using: &random)]
            let mutated = DecoderFuzzTests.mutate(seed, using: &random)
            guard let command = try? JSONDecoder().decode(Command.self, from: mutated) else { continue }
            decoded += 1
            #expect(Self.isWithinLimits(command), "\(command)")
        }
        #expect(decoded > 0)
    }

    @Test func mutatedPlansDecodeOnlyWithinTheLimits() throws {
        let seed = try Self.encode(Self.plan)
        #expect(try JSONDecoder().decode(CommandPlan.self, from: seed) == Self.plan)
        var random = SplitMix64(seed: 0x7E1E_0012)
        var decoded = 0
        for _ in 0..<2_000 {
            let mutated = DecoderFuzzTests.mutate(seed, using: &random)
            guard let plan = try? JSONDecoder().decode(CommandPlan.self, from: mutated) else { continue }
            decoded += 1
            #expect(plan.steps.count <= CommandPlan.maximumSteps)
            for step in plan.steps {
                #expect((0...CommandPlan.maximumDelayMilliseconds).contains(step.delayAfterMilliseconds))
                #expect(Self.isWithinLimits(step.command), "\(step.command)")
            }
        }
        #expect(decoded > 0)
    }

    @Test func truncatedCommandsAndPlansNeverDecode() throws {
        let encoded = try Self.commands.map { try Self.encode($0) } + [Self.encode(Self.plan)]
        for data in encoded {
            for length in 0..<data.count {
                let prefix = data.prefix(length)
                #expect((try? JSONDecoder().decode(Command.self, from: prefix)) == nil)
                #expect((try? JSONDecoder().decode(CommandPlan.self, from: prefix)) == nil)
            }
        }
    }

    @Test func everyLimitHoldsAtItsEdge() {
        func decodes(_ json: String) -> Bool {
            (try? JSONDecoder().decode(Command.self, from: Data(json.utf8))) != nil
        }
        func letters(_ count: Int) -> String {
            String(repeating: "a", count: count)
        }
        let text = Command.Limits.maximumTextLength
        let id = Command.Limits.maximumIdentifierLength
        #expect(decodes(#"{"type":"text","text":"\#(letters(text))"}"#))
        #expect(!decodes(#"{"type":"text","text":"\#(letters(text + 1))"}"#))
        #expect(decodes(#"{"type":"launchApp","id":"\#(letters(id))","deepLink":"\#(letters(id))"}"#))
        #expect(!decodes(#"{"type":"launchApp","id":"\#(letters(id + 1))"}"#))
        #expect(!decodes(#"{"type":"launchApp","id":"a","deepLink":"\#(letters(id + 1))"}"#))
        #expect(!decodes(#"{"type":"openChannel","id":"\#(letters(id + 1))"}"#))
        #expect(decodes(#"{"type":"deleteBackward","count":1000}"#))
        #expect(!decodes(#"{"type":"deleteBackward","count":1001}"#))
        #expect(decodes(#"{"type":"pointerScroll","dx":-10000,"dy":10000}"#))
        #expect(!decodes(#"{"type":"pointerScroll","dx":0,"dy":10000.5}"#))
        #expect(!decodes(#"{"type":"pointerMove","dx":1e400,"dy":0}"#))

        func plan(steps: Int) -> Data {
            let step = #"{"command":{"type":"pointerClick"},"delayAfterMilliseconds":60000}"#
            let list = Array(repeating: step, count: steps).joined(separator: ",")
            return Data(#"{"steps":[\#(list)]}"#.utf8)
        }
        #expect((try? JSONDecoder().decode(CommandPlan.self, from: plan(steps: CommandPlan.maximumSteps))) != nil)
        #expect((try? JSONDecoder().decode(CommandPlan.self, from: plan(steps: CommandPlan.maximumSteps + 1))) == nil)
    }

    @Test func randomTextParsesAsAMACOnlyWithTwelveHexDigits() {
        let unusual: [Character] = ["０", "Ａ", "٠", "e\u{301}", "\r\n", "😀"]
        let alphabet = Array("0123456789abcdefABCDEFgG:-. /,\t") + unusual
        var random = SplitMix64(seed: 0x7E1E_0013)
        for _ in 0..<4_000 {
            let length = Int.random(in: 0...24, using: &random)
            let text = String((0..<length).map { _ in alphabet[Int.random(in: alphabet.indices, using: &random)] })
            guard let mac = MACAddress(text) else { continue }
            #expect(MACAddress(mac.description) == mac, "\(text)")
            #expect(text.filter(Self.isASCIIHexDigit).count == 12, "\(text)")
            #expect(text.allSatisfy { Self.isASCIIHexDigit($0) || ":-. ".contains($0) }, "\(text)")
        }
    }

    @Test func anySeparatorsParseButLookAlikeDigitsDoNot() {
        let digits = Array("0123456789abcdef")
        let separators = Array(":-. ")
        let lookAlikes = Array("０Ａ٠ｆ")
        var random = SplitMix64(seed: 0x7E1E_0014)
        for _ in 0..<1_000 {
            let bytes = (0..<6).map { _ in UInt8.random(in: 0...255, using: &random) }
            var text = ""
            for (position, nibble) in bytes.flatMap({ [$0 >> 4, $0 & 0x0F] }).enumerated() {
                if position > 0, Int.random(in: 0..<3, using: &random) == 0 {
                    text.append(separators[Int.random(in: separators.indices, using: &random)])
                }
                let digit = digits[Int(nibble)]
                text += Bool.random(using: &random) ? digit.uppercased() : String(digit)
            }
            #expect(MACAddress(text)?.bytes == bytes, "\(text)")
            #expect(MACAddress(text + "0") == nil, "\(text)")
            #expect(MACAddress(String(text.dropLast())) == nil, "\(text)")

            var characters = Array(text)
            let positions = characters.indices.filter { Self.isASCIIHexDigit(characters[$0]) }
            let replaced = positions[Int.random(in: positions.indices, using: &random)]
            characters[replaced] = lookAlikes[Int.random(in: lookAlikes.indices, using: &random)]
            #expect(MACAddress(String(characters)) == nil, "\(String(characters))")
        }
    }

    /// Whether `command` keeps every limit its decoder enforces.
    static func isWithinLimits(_ command: Command) -> Bool {
        let limits = Command.Limits.self
        func isIdentifier(_ value: String) -> Bool {
            !value.isEmpty && value.count <= limits.maximumIdentifierLength
        }
        func isDelta(_ value: Double) -> Bool {
            value.isFinite && abs(value) <= limits.maximumPointerDelta
        }
        switch command {
        case .text(let text):
            return text.count <= limits.maximumTextLength
        case .deleteBackward(let count):
            return (1...limits.maximumDeleteCount).contains(count)
        case .setVolume(let level):
            return (0...100).contains(level)
        case .launchApp(let id, let deepLink):
            return isIdentifier(id) && (deepLink?.count ?? 0) <= limits.maximumIdentifierLength
        case .switchInput(let id), .openChannel(let id):
            return isIdentifier(id)
        case .pointerMove(let dx, let dy), .pointerScroll(let dx, let dy):
            return isDelta(dx) && isDelta(dy)
        case .key, .submitText, .setMute, .powerOn, .powerOff, .screenOff, .pointerClick:
            return true
        }
    }

    static func isASCIIHexDigit(_ character: Character) -> Bool {
        character.isASCII && character.isHexDigit
    }

    static func encode(_ value: some Encodable) throws -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return try encoder.encode(value)
    }
}
