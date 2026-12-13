import Foundation
import RemoteCore
import Testing

@testable import RokuECP

/// Hostile input never crashes a parser or an encoder: parsers accept it or throw
/// `TVError.protocolViolation`, encoders always build a valid request target. The generator is
/// seeded, so a failure repeats exactly; the failing input is reported in base64.
@Suite struct ECPFuzzTests {
    private static let markup = [
        "<", ">", "</", "/>", "<?", "?>", "<!--", "-->", "<![CDATA[", "]]>", "<!DOCTYPE a>", "&", "&amp;", "&#", "&#x",
        "&#x110000;", "&#55296;", ";", "=", "\"", "'", " ", "\t", "\n", "\r", "\u{0}", "\u{B}", "\u{FEFF}", "\u{FFFF}",
        "é", "😀", "<a>", "</a>", "<app id=\"1\">", "</app>", "<device-info>", "</device-info>", "<a b='c'>",
        "<is-tv>true</is-tv>",
    ]
    /// A lone lead byte, a bad continuation, an encoded surrogate, a code point past U+10FFFF, 0xFF.
    private static let brokenUTF8: [[UInt8]] = [
        [0xC3], [0xC3, 0x28], [0xED, 0xA0, 0x80], [0xF4, 0x90, 0x80, 0x80], [0xFF],
    ]
    /// Pieces of XML and broken UTF-8 that parsers must survive anywhere.
    private static let tokens = markup.map { Array($0.utf8) } + brokenUTF8

    /// Bodies the reference accepts: mutations of real answers reach deep into the parsers.
    private static func seeds() throws -> [[UInt8]] {
        let manifest = try RokuFixtures.manifest()
        var bodies: [[UInt8]] = []
        for fixture in manifest.http where fixture.parser != nil {
            bodies.append(Array(try fixture.responseBody()))
        }
        for fixture in manifest.parsing where fixture.expect.result == "accept" && fixture.generate == nil {
            bodies.append(Array(try fixture.bodyData()))
        }
        return bodies
    }

    /// Runs every parser on `body`; describes the first failure that is not a protocol violation.
    private static func unexpectedFailure(_ body: Data) -> String? {
        for parser in ParsedValue.parserNames {
            do {
                _ = try ParsedValue.parse(parser, body)
            } catch let error as TVError where error.isProtocolViolation {
                continue
            } catch {
                return "\(parser) threw \(error) for \(body.base64EncodedString())"
            }
        }
        return nil
    }

    private static func pick<T>(_ items: [T], using generator: inout SplitMix64) -> T? {
        items.isEmpty ? nil : items[Int.random(in: 0..<items.count, using: &generator)]
    }

    /// One to four random edits: overwrite, insert or delete bytes, insert a token, repeat a slice.
    private static func mutate(_ body: [UInt8], using generator: inout SplitMix64) -> [UInt8] {
        var bytes = body
        for _ in 0..<Int.random(in: 1...4, using: &generator) {
            let position = Int.random(in: 0...bytes.count, using: &generator)
            switch Int.random(in: 0..<5, using: &generator) {
            case 0 where position < bytes.count:
                bytes[position] = UInt8.random(in: 0...255, using: &generator)
            case 1:
                bytes.insert(contentsOf: pick(tokens, using: &generator) ?? [], at: position)
            case 2:
                let end = min(bytes.count, position + Int.random(in: 1...16, using: &generator))
                bytes.removeSubrange(position..<end)
            case 3:
                let end = min(bytes.count, position + Int.random(in: 1...64, using: &generator))
                let slice = Array(bytes[position..<end])
                bytes.insert(contentsOf: slice, at: position)
            default:
                bytes.insert(UInt8.random(in: 0...255, using: &generator), at: position)
            }
        }
        return bytes
    }

    @Test func mutatedAnswersNeverCrashTheParsers() throws {
        let seeds = try Self.seeds()
        try #require(seeds.count >= 20)
        var generator = SplitMix64(seed: 0x5EED_0001)
        for _ in 0..<1_500 {
            let seed = Self.pick(seeds, using: &generator) ?? []
            if let failure = Self.unexpectedFailure(Data(Self.mutate(seed, using: &generator))) {
                Issue.record("\(failure)")
                return
            }
        }
    }

    @Test func randomBytesNeverCrashTheParsers() {
        var generator = SplitMix64(seed: 0x5EED_0002)
        for _ in 0..<1_000 {
            let count = Int.random(in: 0...256, using: &generator)
            let body = Data((0..<count).map { _ in UInt8.random(in: 0...255, using: &generator) })
            if let failure = Self.unexpectedFailure(body) {
                Issue.record("\(failure)")
                return
            }
        }
    }

    @Test func tokenSoupNeverCrashesTheParsers() {
        var generator = SplitMix64(seed: 0x5EED_0003)
        for _ in 0..<1_500 {
            var bytes: [UInt8] = []
            for _ in 0..<Int.random(in: 1...48, using: &generator) {
                bytes += Self.pick(Self.tokens, using: &generator) ?? []
            }
            if let failure = Self.unexpectedFailure(Data(bytes)) {
                Issue.record("\(failure)")
                return
            }
        }
    }

    /// Text from every corner of Unicode: controls, combining marks, right-to-left scripts, emoji,
    /// noncharacters, tags and URL syntax.
    private static func randomText(using generator: inout SplitMix64) -> String {
        let ranges: [ClosedRange<UInt32>] = [
            0x00...0x7F, 0x20...0x7E, 0x80...0xFF, 0x11E...0x131, 0x300...0x36F, 0x600...0x6FF, 0x2000...0x206F,
            0x4E00...0x4E40, 0xFE00...0xFFFF, 0x1_F600...0x1_F64F, 0xE_0000...0xE_007F, 0x10_FFF0...0x10_FFFF,
        ]
        var scalars = String.UnicodeScalarView()
        for _ in 0..<Int.random(in: 0...24, using: &generator) {
            let range = pick(ranges, using: &generator) ?? 0x20...0x7E
            if let scalar = Unicode.Scalar(UInt32.random(in: range, using: &generator)) {
                scalars.append(scalar)
            }
        }
        return String(scalars)
    }

    private static func isControl(_ scalar: Unicode.Scalar) -> Bool {
        scalar.value < 0x20 || (0x7F...0x9F).contains(scalar.value)
    }

    /// Percent-decodes byte by byte and validates the UTF-8. Foundation's `removingPercentEncoding`
    /// drops a leading U+FEFF on Linux, which would hide what the encoder really sent.
    private static func percentDecoded(_ text: String) -> String? {
        var bytes: [UInt8] = []
        var input = text.utf8.makeIterator()
        while let byte = input.next() {
            guard byte == UInt8(ascii: "%") else {
                bytes.append(byte)
                continue
            }
            guard let high = hexValue(input.next()), let low = hexValue(input.next()) else {
                return nil
            }
            bytes.append(high << 4 | low)
        }
        return String(validating: bytes, as: UTF8.self)
    }

    /// The value of a hexadecimal digit (either case); nil for anything else.
    private static func hexValue(_ byte: UInt8?) -> UInt8? {
        guard let byte else {
            return nil
        }
        switch byte {
        case 0x30...0x39:
            return byte - 0x30
        case 0x41...0x46:
            return byte - 0x37
        case 0x61...0x66:
            return byte - 0x57
        default:
            return nil
        }
    }

    /// Checks one text: a valid `Lit_` target per character, in order, controls left out.
    private static func literalFailure(_ text: String) -> String? {
        let targets = ECPTarget.literals(text)
        var decoded = String.UnicodeScalarView()
        for target in targets {
            let prefix = "/keypress/Lit_"
            let character = target.hasPrefix(prefix) ? String(target.dropFirst(prefix.count)) : ""
            let scalars = percentDecoded(character)?.unicodeScalars ?? "".unicodeScalars
            guard URL(string: FixtureTV.origin + target) != nil, scalars.count == 1 else {
                return "bad target \(target)"
            }
            decoded.append(contentsOf: scalars)
        }
        let expected = text.precomposedStringWithCanonicalMapping.unicodeScalars.filter { !isControl($0) }
        guard decoded.elementsEqual(expected) else {
            return "\(targets) does not spell \(Array(text.unicodeScalars.map(\.value)))"
        }
        return nil
    }

    @Test func anyTextBecomesOneValidLiteralPerCharacter() {
        var generator = SplitMix64(seed: 0x5EED_0004)
        for _ in 0..<1_000 {
            if let failure = Self.literalFailure(Self.randomText(using: &generator)) {
                Issue.record("\(failure)")
                return
            }
        }
    }

    private static let deepLinkPieces = [
        "contentId", "mediaType", "ch", "=", "=", "&", "&", "?", "%", "%2", "%41", "%E2%82%AC", "%ZZ", "%00", "a",
        "1", " ", "é", "#", "/", "+", ";", "😀", "\u{0}", "\u{202E}",
    ]

    /// Checks one deep link: launch parameters that round-trip and form a valid URL, or none.
    private static func deepLinkFailure(_ deepLink: String, appID: String) -> String? {
        guard let parameters = ECPTarget.launchParameters(deepLink: deepLink) else {
            return nil
        }
        guard parameters.count <= 16, parameters.allSatisfy({ !$0.name.isEmpty }) else {
            return "bad parameters \(parameters) for \(deepLink.debugDescription)"
        }
        let roundTrips = parameters.allSatisfy { parameter in
            Self.percentDecoded(ECPTarget.percentEncoded(parameter.value)) == parameter.value
                && Self.percentDecoded(ECPTarget.percentEncoded(parameter.name)) == parameter.name
        }
        let target = ECPTarget.launch(appID, parameters: parameters)
        guard roundTrips, URL(string: FixtureTV.origin + target) != nil else {
            return "bad target \(target) for \(deepLink.debugDescription)"
        }
        return nil
    }

    @Test func anyDeepLinkGivesAValidLaunchTargetOrNone() {
        var generator = SplitMix64(seed: 0x5EED_0005)
        for _ in 0..<1_000 {
            var deepLink = ""
            for _ in 0..<Int.random(in: 0...24, using: &generator) {
                deepLink += Self.pick(Self.deepLinkPieces, using: &generator) ?? ""
            }
            let appID = Self.randomText(using: &generator)
            if let failure = Self.deepLinkFailure(deepLink, appID: appID.isEmpty ? "12" : appID) {
                Issue.record("\(failure)")
                return
            }
        }
    }
}
