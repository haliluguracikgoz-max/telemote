import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import TransportTesting

@testable import LGWebOS

/// Structural fuzzing, in the serialized "LG fuzzing" suite: every fixture frame from the TV cut
/// short, and its fields replaced by values of the wrong type. The codec drops what it cannot use,
/// and every parser of TV data keeps the bounds it promises (`brokenBounds(of:)`).
extension LGFuzzTests {
    /// One step into a JSON value: an object member or an array element.
    enum Step: Hashable, Sendable, CustomStringConvertible {
        case key(String)
        case index(Int)

        var description: String {
            switch self {
            case .key(let key): ".\(key)"
            case .index(let index): "[\(index)]"
            }
        }
    }

    /// Values a TV could send where another type belongs, and strings that must be cleaned or
    /// refused.
    static let wrongValues: [JSONValue] = [
        nil,
        true,
        false,
        0,
        -1,
        0.5,
        -0.0,
        1e308,
        -1e308,
        9_007_199_254_740_993,
        "",
        " ",
        "x",
        "-1",
        "true",
        "\u{0}\u{1B}[2J\u{202E}\u{2028}",
        "\u{202E}gnp.exe\u{2066}",
        .string(String(repeating: "A", count: 4_096)),
        "http://203.0.113.7/icon.png",
        "wss://203.0.113.7:3001/resources/abc/netinput.pointer.sock",
        [],
        [nil],
        ["x", 1],
        [:],
        ["": nil],
        ["id": 1, "title": [:]],
        nested(depth: 40),
    ]

    /// Every fixture frame from the TV cut short: an incomplete frame is never taken for a message.
    @Test func cutFramesAreNeverMessages() async throws {
        let frames = try SSAPCodecTests.mainFrames(from: "tv").map { $0.frame.jsonText }
        try #require(frames.count >= 120)
        var accepted: [String] = []
        for (index, frame) in frames.enumerated() {
            if index.isMultiple(of: 8) {
                await Task.yield()
            }
            let scalars = Array(frame.unicodeScalars)
            let cuts = Self.cutLengths(of: scalars.count).map { Self.text(scalars[..<$0]) }
            accepted += cuts.filter { (try? SSAPCodec.decode($0)) != nil }
        }
        #expect(accepted.isEmpty, "\(accepted.prefix(3))")
    }

    /// `type`, `id`, `payload` and `error` of every fixture frame replaced by each wrong value: the
    /// codec drops the frame or fails the request it answers, and never passes such a payload on.
    @Test func wrongTypesInFrameFieldsNeverPass() async throws {
        let frames = try Self.fixtureFrames()
        var broken: [String] = []
        for (index, frame) in frames.enumerated() {
            if index.isMultiple(of: 8) {
                await Task.yield()
            }
            let type = frame["type"]?.stringValue ?? "?"
            for key in ["type", "id", "payload", "error"] {
                broken += Self.wrongValues.compactMap { value in
                    guard let text = try? Self.replacing([.key(key)], in: frame, with: value).jsonString() else {
                        return nil
                    }
                    let problem = Self.problem(reading: text, frame: frame, key: key, value: value)
                    return problem.map { "\(type): \(key) = \(Self.short(value)): \($0)" }
                }
            }
        }
        #expect(broken.isEmpty, "\(broken.prefix(5))")
    }

    /// Every member of every fixture payload, five levels deep, replaced by each wrong value: every
    /// parser of TV data keeps its bounds.
    @Test func wrongTypesInPayloadsKeepEveryParserInBounds() async throws {
        let payloads = try Self.fixtureFrames().compactMap { $0["payload"] }
        var broken: [String] = []
        var checked = 0
        for payload in payloads {
            for path in Self.paths(in: payload) {
                checked += 1
                if checked.isMultiple(of: 32) {
                    await Task.yield()
                }
                let label = Self.describe(path)
                broken += Self.wrongValues.flatMap { value in
                    let mutated = Self.replacing(path[...], in: payload, with: value).objectValue ?? [:]
                    return Self.brokenBounds(of: mutated).map { "\(label) = \(Self.short(value)): \($0)" }
                }
            }
        }
        #expect(checked >= 400)
        #expect(broken.isEmpty, "\(broken.prefix(5))")
    }

    // MARK: - Helpers

    /// The fixture frames from the TV on the main socket, as the codec reads them.
    static func fixtureFrames() throws -> [JSONValue] {
        let frames = try SSAPCodecTests.mainFrames(from: "tv")
        return try frames.map { try JSONValue.parse($0.frame.jsonText, limits: SSAPCodec.limits) }
    }

    /// Every length below `count` up to 1,024 characters; for longer frames about 1,024 lengths
    /// spread evenly, and the last 64, where the closing brackets are.
    static func cutLengths(of count: Int) -> [Int] {
        guard count > 1_024 else { return Array(0..<count) }
        let spread = stride(from: 0, to: count, by: count / 1_024 + 1)
        return Set(spread).union((count - 64)..<count).sorted()
    }

    static func text(_ scalars: ArraySlice<Unicode.Scalar>) -> String {
        var view = String.UnicodeScalarView()
        view.append(contentsOf: scalars)
        return String(view)
    }

    /// Arrays nested `depth` deep, deeper than `SSAPCodec` reads.
    static func nested(depth: Int) -> JSONValue {
        var value: JSONValue = []
        for _ in 0..<depth {
            value = [value]
        }
        return value
    }

    /// Paths to the members of `value`, five levels deep; in arrays, the first and the last element.
    static func paths(in value: JSONValue, depth: Int = 0) -> [[Step]] {
        guard depth < 5 else { return [] }
        let children: [(step: Step, value: JSONValue)]
        switch value {
        case .object(let members):
            children = members.sorted { $0.key < $1.key }.map { (step: Step.key($0.key), value: $0.value) }
        case .array(let elements) where !elements.isEmpty:
            children = Set([0, elements.count - 1]).sorted().map { (step: Step.index($0), value: elements[$0]) }
        default:
            children = []
        }
        var result: [[Step]] = []
        for child in children {
            result.append([child.step])
            result += paths(in: child.value, depth: depth + 1).map { [child.step] + $0 }
        }
        return result
    }

    /// `value` with the member at `path` replaced by `replacement`.
    static func replacing(_ path: ArraySlice<Step>, in value: JSONValue, with replacement: JSONValue) -> JSONValue {
        guard let step = path.first else { return replacement }
        switch (step, value) {
        case (.key(let key), .object(var members)):
            members[key] = replacing(path.dropFirst(), in: members[key] ?? .null, with: replacement)
            return .object(members)
        case (.index(let index), .array(var elements)) where elements.indices.contains(index):
            elements[index] = replacing(path.dropFirst(), in: elements[index], with: replacement)
            return .array(elements)
        default:
            return value
        }
    }

    static func describe(_ path: [Step]) -> String {
        path.map(\.description).joined()
    }

    /// A value for a failure message: its JSON, cut to 40 characters.
    static func short(_ value: JSONValue) -> String {
        String(((try? value.jsonString()) ?? "?").prefix(40))
    }

    /// What is wrong with how the codec read `text`, which is `frame` with `key` set to `value`;
    /// nil when nothing is.
    static func problem(reading text: String, frame: JSONValue, key: String, value: JSONValue) -> String? {
        let decoded = try? SSAPCodec.decode(text)
        if let id = decoded?.testID, id.utf8.count > SSAPCodec.maximumIDLength {
            return "an id of \(id.utf8.count) bytes"
        }
        if case .error(_, let error)? = decoded, error.message.count > SSAPError.maximumMessageLength {
            return "an error message of \(error.message.count) characters"
        }
        let dropped = decoded == nil || isInvalid(decoded)
        let passes: Bool
        switch key {
        case "type":
            passes = decoded == nil || (value.stringValue != nil && decoded == .ignored)
        case "id":
            passes = isUsableID(value) || decoded == nil
        case "payload":
            passes = value.objectValue != nil || value.isNull || dropped
        default:
            passes = frame["type"]?.stringValue != "error" || value.stringValue != nil || dropped
        }
        return passes ? nil : "read as \(decoded.map(SSAPCodecTests.kind) ?? "nothing")"
    }

    /// An id `SSAPCodec` takes: none, a string of 64 bytes at most, or a whole number.
    static func isUsableID(_ value: JSONValue) -> Bool {
        switch value {
        case .null: true
        case .string(let text): text.utf8.count <= SSAPCodec.maximumIDLength
        case .number(let number): Int(exactly: number) != nil
        default: false
        }
    }

    static func isInvalid(_ inbound: SSAPInbound?) -> Bool {
        guard case .invalid? = inbound else { return false }
        return true
    }
}
