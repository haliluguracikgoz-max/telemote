import Foundation
import RemoteCore
import Testing

@testable import RokuECP

// Hostile ECP answers beyond the random mutations of `ECPFuzzTests`: every cut of a real answer,
// values of the wrong type in the typed fields, hostile shapes near the 1 MiB limit, and the byte
// checks on answers (the Limited marker, icon signatures). A parser accepts or throws
// `TVError.protocolViolation`, never crashes and finishes in linear time. Seeded, so a failure
// repeats exactly.

/// Every parser reads its answer through `ECPXML.parse`, so what holds here holds for all of them.
@Suite struct ECPTruncationTests {
    /// A cut answer is refused, or read exactly like the whole one when the cut falls in the
    /// whitespace after the root: a partial answer is never taken for a smaller complete one.
    @Test func cutAnswersAreNeverTakenForWholeOnes() throws {
        var generator = SplitMix64(seed: 0x5EED_0006)
        var checked = 0
        for seed in try ECPFuzzTests.seeds() {
            guard let whole = try? ECPXML.parse(Data(seed)) else {
                continue
            }
            checked += 1
            for cut in Self.cuts(of: seed.count, using: &generator) {
                if let failure = Self.cutFailure(Data(seed.prefix(cut)), whole: whole) {
                    Issue.record("\(failure)")
                    return
                }
            }
        }
        #expect(checked >= 40)
    }

    /// Every cut of a short answer; of a longer one, the first and last 32 and 128 more at random.
    private static func cuts(of count: Int, using generator: inout SplitMix64) -> [Int] {
        guard count > 192 else {
            return Array(0..<count)
        }
        let random = (0..<128).map { _ in Int.random(in: 32..<(count - 32), using: &generator) }
        return Array(0..<32) + random + Array((count - 32)..<count)
    }

    private static func cutFailure(_ prefix: Data, whole: ECPXMLElement) -> String? {
        do {
            let element = try ECPXML.parse(prefix)
            return element == whole ? nil : "took a cut answer for a whole one: \(prefix.base64EncodedString())"
        } catch let error as TVError where error.isProtocolViolation {
            return nil
        } catch {
            return "threw \(error) for \(prefix.base64EncodedString())"
        }
    }
}

/// Typed fields holding values of the wrong type read as missing (or their default), never as a
/// guess: booleans, volume levels, durations, MAC addresses, power modes and list entries.
@Suite struct ECPWrongTypeTests {
    @Test func valuesOfTheWrongTypeReadAsMissing() {
        let checks: [([String]) -> String?] = [
            Self.deviceInfoFailure, Self.audioDeviceFailure, Self.mediaPlayerFailure, Self.listFailure,
        ]
        var generator = SplitMix64(seed: 0x5EED_0007)
        for _ in 0..<1_000 {
            var values: [String] = []
            for _ in 0..<4 {
                values.append(Self.randomValue(using: &generator))
            }
            if let failure = checks.lazy.compactMap({ $0(values) }).first {
                Issue.record("\(failure)")
                return
            }
        }
    }

    /// Pieces of values of the wrong type: signs, digits of other scripts, units, hexadecimal,
    /// separators, Unicode spaces, words, markup characters and digit runs past 15 digits.
    private static let valuePieces: [String] = [
        "0", "1", "7", "42", "100", "101", "-", "+", ".", "e", "x", "ms", "MS", "true", "TRUE", "false", "yes",
        "null", " ", "\t", "\n", "\u{A0}", "\u{3000}", "\u{FEFF}", ":", "ff", "0A", "zz", "\u{663}", "\u{FF13}",
        "\u{1D7D9}", "9999999999999999", "02:1a:2b:3c:4d:5e", "02-1A-2B-3C-4D-5E", "é", "😀", "<", ">", "&",
        "\"", "'", "PowerOn", "Ready", "enabled", "limited", "play", "Pause",
    ]

    private static func randomValue(using generator: inout SplitMix64) -> String {
        var value = ""
        for _ in 0..<Int.random(in: 0...4, using: &generator) {
            value += ECPFuzzTests.pick(valuePieces, using: &generator) ?? ""
        }
        return value
    }

    /// `text` as XML character data or attribute value, scalar by scalar.
    private static func escaped(_ text: String) -> String {
        var result = ""
        for scalar in text.unicodeScalars {
            switch scalar {
            case "&":
                result += "&amp;"
            case "<":
                result += "&lt;"
            case ">":
                result += "&gt;"
            case "\"":
                result += "&quot;"
            case "'":
                result += "&apos;"
            default:
                result.unicodeScalars.append(scalar)
            }
        }
        return result
    }

    private static func element(_ name: String, _ value: String) -> String {
        "<\(name)>\(escaped(value))</\(name)>"
    }

    private static func deviceInfoFailure(_ values: [String]) -> String? {
        let fields = [
            element("user-device-name", values[0]),
            element("is-tv", values[1]),
            element("wifi-mac", values[2]),
            element("power-mode", values[3]),
            element("supports-tv-power-control", values[0]),
        ]
        let body = "<device-info>" + fields.joined() + "</device-info>"
        guard let info = try? ECPParser.deviceInfo(Data(body.utf8)) else {
            return "device-info refused \(body.debugDescription)"
        }
        let name = ECPText.trimmed(values[0])
        let checks: [Bool] = [
            info.displayName == (name.isEmpty ? "Roku" : name),
            info.isTV == (expectedBool(values[1]) ?? false),
            info.wifiMAC == expectedMAC(values[2]),
            info.isPoweredOn == (ECPText.trimmed(values[3]) == "PowerOn"),
            info.supportsTVPowerControl == expectedBool(values[0]),
        ]
        return checks.allSatisfy { $0 } ? nil : "device-info read \(info) from \(body.debugDescription)"
    }

    private static func audioDeviceFailure(_ values: [String]) -> String? {
        let global = element("volume", values[0]) + element("muted", values[1])
        let body = "<audio-device><global>\(global)</global></audio-device>"
        guard let audio = try? ECPParser.audioDevice(Data(body.utf8)) else {
            return "audio-device refused \(body.debugDescription)"
        }
        guard audio.volume == expectedLevel(values[0]), audio.muted == expectedBool(values[1]) else {
            return "audio-device read \(audio) from \(body.debugDescription)"
        }
        return nil
    }

    private static func mediaPlayerFailure(_ values: [String]) -> String? {
        let attributes = "state=\"\(escaped(values[0]))\" error=\"\(escaped(values[1]))\""
        let fields = [
            element("position", values[2]),
            element("duration", values[3]),
            element("is_live", values[1]),
            "<plugin id=\"\(escaped(values[2]))\"/>",
        ]
        let body = "<player \(attributes)>" + fields.joined() + "</player>"
        guard let player = try? ECPParser.mediaPlayer(Data(body.utf8)) else {
            return "media-player refused \(body.debugDescription)"
        }
        let state = RokuMediaPlayer.State(rawValue: ECPText.trimmed(values[0]).lowercased()) ?? .unknown
        let checks: [Bool] = [
            player.state == state,
            player.error == (expectedBool(values[1]) ?? false),
            player.positionMs == expectedMilliseconds(values[2]),
            player.durationMs == expectedMilliseconds(values[3]),
            player.isLive == (expectedBool(values[1]) ?? false),
            player.appId == ECPText.nonEmpty(ECPText.trimmed(values[2])),
        ]
        return checks.allSatisfy { $0 } ? nil : "media-player read \(player) from \(body.debugDescription)"
    }

    /// An app and a channel: an entry without an id or number is left out, the rest is read as is.
    private static func listFailure(_ values: [String]) -> String? {
        let app = "<app id=\"\(escaped(values[0]))\" type=\"\(escaped(values[1]))\">\(escaped(values[2]))</app>"
        let channel = element("number", values[0]) + element("name", values[2]) + element("user-hidden", values[3])
        let appsBody = Data("<apps>\(app)</apps>".utf8)
        let channelsBody = Data("<tv-channels><channel>\(channel)</channel></tv-channels>".utf8)
        guard let apps = try? ECPParser.apps(appsBody), let channels = try? ECPParser.tvChannels(channelsBody) else {
            return "a list was refused for \(values)"
        }
        let id = ECPText.nonEmpty(ECPText.trimmed(values[0]))
        let name = ECPText.trimmed(values[2])
        let type = ECPText.nonEmpty(ECPText.trimmed(values[1]))
        let hidden = expectedBool(values[3]) ?? false
        let expectedApps = id.map { [RokuApp(id: $0, name: name, type: type)] } ?? []
        let expectedChannels = id.map { [RokuTVChannel(number: $0, name: ECPText.nonEmpty(name), userHidden: hidden)] }
        guard apps == expectedApps, channels == (expectedChannels ?? []) else {
            return "lists read \(apps) and \(channels) for \(values)"
        }
        return nil
    }

    /// `true` or `false` in any case, around whitespace; nil for anything else.
    private static func expectedBool(_ value: String) -> Bool? {
        switch ECPText.trimmed(value).lowercased() {
        case "true":
            return true
        case "false":
            return false
        default:
            return nil
        }
    }

    private static func isASCIIDigit(_ scalar: Unicode.Scalar) -> Bool {
        (0x30...0x39).contains(scalar.value)
    }

    /// A level from 0 to 100, written as an optional minus sign and 1 to 15 ASCII digits.
    private static func expectedLevel(_ value: String) -> Int? {
        let scalars = Array(ECPText.trimmed(value).unicodeScalars)
        let isNegative = scalars.first == "-"
        let digits = isNegative ? Array(scalars.dropFirst()) : scalars
        guard (1...15).contains(digits.count), digits.allSatisfy(isASCIIDigit) else {
            return nil
        }
        let magnitude = Int(String(String.UnicodeScalarView(digits))) ?? -1
        let level = isNegative ? -magnitude : magnitude
        return (0...100).contains(level) ? level : nil
    }

    /// 1 to 15 ASCII digits, then optionally whitespace and `ms` in any case.
    private static func expectedMilliseconds(_ value: String) -> Int? {
        let scalars = Array(ECPText.trimmed(value).unicodeScalars)
        let digits = Array(scalars.prefix(while: isASCIIDigit))
        let unit = ECPText.trimmed(String(String.UnicodeScalarView(scalars.dropFirst(digits.count))))
        guard (1...15).contains(digits.count), unit.isEmpty || unit.lowercased() == "ms" else {
            return nil
        }
        return Int(String(String.UnicodeScalarView(digits)))
    }

    /// Six two-digit hexadecimal groups with one kind of separator, lowercased with colons.
    private static func expectedMAC(_ value: String) -> String? {
        let scalars = Array(ECPText.trimmed(value).unicodeScalars)
        guard scalars.count == 17, scalars[2] == ":" || scalars[2] == "-" else {
            return nil
        }
        for (offset, scalar) in scalars.enumerated() {
            let isRight = offset % 3 == 2 ? scalar == scalars[2] : scalar.properties.isASCIIHexDigit
            guard isRight else {
                return nil
            }
        }
        return String(String.UnicodeScalarView(scalars.map { $0 == "-" ? ":" : $0 })).lowercased()
    }
}

/// Hostile shapes near the 1 MiB limit, and the byte checks the adapter makes on answers.
@Suite struct ECPLargeAnswerTests {
    /// Each shape is read or refused in linear time. A quadratic step would take hours at this size,
    /// so the generous time budget only catches real hangs.
    @Test func largeHostileAnswersAreReadOrRefusedQuickly() {
        for shape in Self.acceptedShapes() + Self.refusedShapes() {
            let body = Data(shape.body.utf8)
            var isRight = false
            let elapsed = ContinuousClock().measure {
                isRight = shape.isRight(body)
            }
            #expect(isRight, "\(shape.name)")
            #expect(elapsed < .seconds(20), "\(shape.name) took \(elapsed)")
        }
    }

    /// A hostile answer and the check its reading must pass.
    private struct LargeShape {
        var name: String
        var body: String
        var isRight: (Data) -> Bool
    }

    private static func acceptedShapes() -> [LargeShape] {
        let apps = (0..<12_000).map { "<app id=\"\($0)\" type=\"appl\">Channel \($0)</app>" }.joined()
        let siblings = String(repeating: "<x/>", count: 150_000)
        let ampersands = String(repeating: "&amp;", count: 120_000)
        let comments = String(repeating: "<!--c-->", count: 75_000)
        let deep = String(repeating: "<a>", count: 64) + String(repeating: "x", count: 600_000)
        let padding = String(repeating: " ", count: ECPXML.maximumBytes - 7)
        return [
            LargeShape(name: "12,000 apps", body: "<apps>\(apps)</apps>") {
                (try? ECPParser.apps($0))?.count == 12_000
            },
            LargeShape(name: "150,000 siblings", body: "<device-info>\(siblings)\(nameElement)</device-info>") {
                (try? ECPParser.deviceInfo($0))?.displayName == "Den"
            },
            LargeShape(name: "120,000 entities", body: deviceName(ampersands)) {
                (try? ECPParser.deviceInfo($0))?.displayName == String(repeating: "&", count: 120_000)
            },
            LargeShape(name: "30,000 attributes", body: "<device-info \(manyAttributes)/>") {
                (try? ECPXML.parse($0))?.attributes.count == 30_000
            },
            LargeShape(name: "75,000 comments", body: "<device-info>\(comments)\(nameElement)</device-info>") {
                (try? ECPParser.deviceInfo($0))?.displayName == "Den"
            },
            LargeShape(name: "deepest nesting", body: deep + String(repeating: "</a>", count: 64)) {
                (try? ECPXML.parse($0)) != nil
            },
            LargeShape(name: "exactly 1 MiB", body: "<apps/>" + padding) {
                $0.count == ECPXML.maximumBytes && (try? ECPParser.apps($0))?.isEmpty == true
            },
        ]
    }

    private static func refusedShapes() -> [LargeShape] {
        let run = 600_000
        let shapes: [(String, String)] = [
            ("a repeated attribute", "<device-info \(manyAttributes) a0=\"w\"/>"),
            ("an unclosed comment", "<device-info><!--" + String(repeating: "-", count: run)),
            ("an unclosed CDATA section", "<device-info><![CDATA[" + String(repeating: "]", count: run)),
            ("an unclosed declaration", "<?xml" + String(repeating: "?", count: run)),
            ("an unclosed attribute value", "<device-info a=\"" + String(repeating: "x", count: run)),
            ("only tag openers", String(repeating: "<", count: run)),
            ("bare ampersands", deviceName(String(repeating: "&", count: run))),
            ("one level too deep", String(repeating: "<a>", count: 65) + String(repeating: "x", count: run)),
            ("one byte over 1 MiB", "<apps/>" + String(repeating: " ", count: ECPXML.maximumBytes - 6)),
        ]
        return shapes.map { LargeShape(name: $0.0, body: $0.1, isRight: isRefused) }
    }

    private static let nameElement = "<user-device-name>Den</user-device-name>"

    private static let manyAttributes = (0..<30_000).map { "a\($0)=\"v\"" }.joined(separator: " ")

    private static func deviceName(_ raw: String) -> String {
        "<device-info><user-device-name>\(raw)</user-device-name></device-info>"
    }

    private static func isRefused(_ body: Data) -> Bool {
        do {
            _ = try ECPXML.parse(body)
            return false
        } catch let error as TVError {
            return error.isProtocolViolation
        } catch {
            return false
        }
    }

    /// The Limited marker is found in any ASCII case and only there, and icons are recognized by
    /// their signature alone, whatever surrounds them.
    @Test func refusalMarkerAndIconSignaturesFollowTheirRules() {
        var generator = SplitMix64(seed: 0x5EED_0008)
        for _ in 0..<2_000 {
            let body = Self.randomAnswerBytes(using: &generator)
            let status = ECPFuzzTests.pick(Self.statuses, using: &generator) ?? 200
            let outcome = ECPOutcome.classify(status: status, body: Data(body))
            guard outcome == Self.expectedOutcome(status: status, body: body) else {
                Issue.record("\(status) \(Data(body).base64EncodedString()) classified as \(outcome)")
                return
            }
            guard ECPImage.isImage(Data(body)) == Self.hasImageSignature(body) else {
                Issue.record("icon check wrong for \(Data(body).base64EncodedString())")
                return
            }
        }
    }

    private static let statuses = [200, 202, 204, 299, 300, 400, 401, 403, 403, 403, 404, 405, 500, 503, 0, -1]

    /// Pieces of refusal bodies and icon headers: the marker in mixed case, near misses, lookalikes
    /// outside ASCII, and image signatures whole and cut short.
    private static let answerPieces: [[UInt8]] = [
        Array("limited mode".utf8), Array("LIMITED MODE".utf8), Array("LiMiTeD mOdE".utf8),
        Array("limited  mode".utf8), Array("limitedmode".utf8), Array("limited mod".utf8),
        Array("L\u{130}M\u{130}TED MODE".utf8), Array("\u{FF4C}\u{FF49}\u{FF4D}\u{FF49}\u{FF54} mode".utf8),
        Array("ECP command not allowed in ".utf8), [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A],
        [0x89, 0x50, 0x4E, 0x47], [0xFF, 0xD8, 0xFF], [0xFF, 0xD8], Array("GIF89a".utf8), Array("GIF".utf8),
        Array("RIFF".utf8), Array("WEBP".utf8), [0x00], [0xFF],
    ]

    private static func randomAnswerBytes(using generator: inout SplitMix64) -> [UInt8] {
        var bytes: [UInt8] = []
        for _ in 0..<Int.random(in: 0...12, using: &generator) {
            if Bool.random(using: &generator) {
                bytes += ECPFuzzTests.pick(answerPieces, using: &generator) ?? []
            } else {
                for _ in 0..<Int.random(in: 1...8, using: &generator) {
                    bytes.append(UInt8.random(in: 0...255, using: &generator))
                }
            }
        }
        return bytes
    }

    private static func expectedOutcome(status: Int, body: [UInt8]) -> ECPOutcome {
        switch status {
        case 200...299:
            return .ok
        case 401:
            return .controlDisabled
        case 403:
            let lowered: [UInt8] = body.map { byte in (0x41...0x5A).contains(byte) ? byte + 0x20 : byte }
            return lowered.firstRange(of: Array("limited mode".utf8)) == nil ? .forbidden : .limitedMode
        case 404:
            return .notFound
        case 400:
            return .badRequest
        default:
            return .otherError
        }
    }

    private static func hasImageSignature(_ bytes: [UInt8]) -> Bool {
        let signatures: [[UInt8]] = [
            [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A], [0xFF, 0xD8, 0xFF], Array("GIF8".utf8),
        ]
        if signatures.contains(where: { bytes.starts(with: $0) }) {
            return true
        }
        let isRIFF = bytes.starts(with: Array("RIFF".utf8))
        return isRIFF && bytes.count >= 12 && bytes[8..<12].elementsEqual(Array("WEBP".utf8))
    }
}
