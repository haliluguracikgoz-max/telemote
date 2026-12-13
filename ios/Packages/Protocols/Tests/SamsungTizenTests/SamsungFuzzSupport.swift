import Foundation
import ProtocolSupport

@testable import SamsungTizen

/// The limits every Samsung parser promises for any input, checked on fuzzed output
/// (docs/protocols/samsung.md §8).
enum SamsungParserRules {
    /// 1 to 256 printable ASCII characters (`SamsungEvent.normalizedToken`).
    static func isToken(_ text: String) -> Bool {
        let bytes = Array(text.utf8)
        guard (1...SamsungEvent.maximumTokenLength).contains(bytes.count) else { return false }
        return bytes.allSatisfy { (0x21...0x7E).contains($0) }
    }

    /// The bidi controls `SamsungDeviceInfo.displayText` drops.
    static func isBidiControl(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x061C, 0x200E, 0x200F, 0x202A...0x202E, 0x2066...0x2069:
            true
        default:
            false
        }
    }

    static func isSpace(_ scalar: Unicode.Scalar?) -> Bool {
        guard let scalar else { return false }
        return CharacterSet.whitespacesAndNewlines.contains(scalar)
    }

    /// Safe to show: not empty, at most `maximumLength` characters, no control or bidi character and
    /// no space first (a capped text may end in one).
    static func isShowable(_ text: String, maximumLength: Int) -> Bool {
        guard !text.isEmpty, text.count <= maximumLength, !isSpace(text.unicodeScalars.first) else { return false }
        return text.unicodeScalars.allSatisfy { $0.properties.generalCategory != .control && !isBidiControl($0) }
    }

    /// An id of 1 to 128 UTF-16 code units and a clean name of at most 256 characters.
    static func isApp(_ app: SamsungApp) -> Bool {
        (1...SamsungEvent.maximumAppIDLength).contains(app.id.utf16.count)
            && isShowable(app.name, maximumLength: SamsungEvent.maximumAppNameLength)
            && !isSpace(app.name.unicodeScalars.last)
    }

    /// What in a decoded event breaks the limits, or nil.
    static func eventViolation(_ event: SamsungEvent) -> String? {
        switch event {
        case .connected(let token?) where !isToken(token):
            return "token"
        case .installedApps(let apps):
            return apps.allSatisfy(isApp) ? nil : "app"
        default:
            return nil
        }
    }

    /// What in the handshake's answer to its first message breaks the limits, or nil.
    static func outcomeViolation(_ outcome: SamsungHandshake.Outcome?) -> String? {
        switch outcome {
        case .connected(let token?)? where !isToken(token):
            return "handshake token"
        case .gaveUp?:
            return "gave up after one message"
        default:
            return nil
        }
    }
}

/// Counts rule breaks and keeps the first three, so a broken rule fails once, with examples.
struct FuzzFindings {
    private(set) var count = 0
    private var examples: [String] = []

    var isEmpty: Bool { examples.isEmpty }

    var summary: String { "\(count) rule breaks, for example \(examples.joined(separator: "; "))" }

    /// Records `finding` for `input`; nil records nothing.
    mutating func note(_ finding: String?, input: String) {
        guard let finding else { return }
        count += 1
        if examples.count < 3 {
            examples.append("\(finding): \(String(input.prefix(160)).debugDescription)")
        }
    }
}

/// A step into a JSON value.
enum JSONStep: Hashable {
    case key(String)
    case index(Int)
}

/// What a structural mutation does at a path.
enum JSONEdit {
    case remove
    case put(JSONValue)
}

/// Wrong types for any position: every JSON type, the edges the decoders check (200, 4, "true", 2^53,
/// 257 characters) and text that needs cleaning.
enum FuzzJSON {
    static let strangers: [JSONValue] = [
        .null, .bool(true), .bool(false), .number(0), .number(-1), .number(4), .number(200), .number(0.5),
        .number(1e300), .number(9_007_199_254_740_992), .string(""), .string(" "), .string("200"), .string("4"),
        .string("true"), .string("\u{0}"), .string(String(repeating: "7", count: 257)), .string("\u{202E}x\u{7}\n"),
        .array([]), .array([.null, .string("x")]), .object([:]), .object(["token": .string("1"), "id": .string("x")]),
    ]

    /// Removal, then every stranger.
    static let edits: [JSONEdit] = [.remove] + strangers.map(JSONEdit.put)
}

extension JSONValue {
    /// Paths to the values inside, the shallow ones first, at most `limit` and at most eight elements
    /// of each array.
    func paths(limit: Int) -> [[JSONStep]] {
        var result: [[JSONStep]] = []
        var queue: [(value: JSONValue, path: [JSONStep])] = [(value: self, path: [])]
        var next = 0
        while next < queue.count, result.count < limit {
            let (value, path) = queue[next]
            next += 1
            var children: [(step: JSONStep, value: JSONValue)] = []
            if case .object(let members) = value {
                children = members.keys.sorted().compactMap { key in
                    members[key].map { (step: JSONStep.key(key), value: $0) }
                }
            } else if case .array(let elements) = value {
                children = elements.prefix(8).enumerated().map { (step: JSONStep.index($0.offset), value: $0.element) }
            }
            for child in children {
                result.append(path + [child.step])
                queue.append((value: child.value, path: path + [child.step]))
            }
        }
        return Array(result.prefix(limit))
    }

    /// A copy with `edit` applied at `path`; unchanged when the path leads nowhere.
    func applying(_ edit: JSONEdit, at path: ArraySlice<JSONStep>) -> JSONValue {
        guard let step = path.first else {
            if case .put(let value) = edit {
                return value
            }
            return self
        }
        let rest = path.dropFirst()
        switch (self, step) {
        case (.object(var members), .key(let key)):
            guard let member = members[key] else { return self }
            if rest.isEmpty, case .remove = edit {
                members.removeValue(forKey: key)
            } else {
                members[key] = member.applying(edit, at: rest)
            }
            return .object(members)
        case (.array(var elements), .index(let index)) where elements.indices.contains(index):
            if rest.isEmpty, case .remove = edit {
                elements.remove(at: index)
            } else {
                elements[index] = elements[index].applying(edit, at: rest)
            }
            return .array(elements)
        default:
            return self
        }
    }
}

extension SplitMix64 {
    /// A number in `0..<bound`; `bound` must be positive.
    mutating func below(_ bound: Int) -> Int {
        let value: UInt64 = next()
        return Int(value % UInt64(bound))
    }

    /// A random element of a non-empty array.
    mutating func pick<Element>(_ items: [Element]) -> Element {
        items[below(items.count)]
    }

    mutating func byte() -> UInt8 {
        let value: UInt64 = next()
        return UInt8(truncatingIfNeeded: value)
    }
}

/// Random text for the decoders.
enum FuzzText {
    /// Scalars parsers trip over: controls, separators, bidi and format characters, a combining mark,
    /// noncharacters, private use, emoji, the last scalar and the characters JSON and URLs treat
    /// specially.
    static let exotic: [Unicode.Scalar] = [
        "\u{0}", "\u{1}", "\u{8}", "\u{9}", "\u{A}", "\u{D}", "\u{1F}", "\u{7F}", "\u{85}", "\u{A0}", "\u{AD}",
        "\u{61C}", "\u{200B}", "\u{200D}", "\u{200E}", "\u{200F}", "\u{2028}", "\u{2029}", "\u{202A}", "\u{202E}",
        "\u{2066}", "\u{2069}", "\u{3000}", "\u{FEFF}", "\u{FFFD}", "\u{FFFE}", "\u{FFFF}", "\u{E000}", "\u{301}",
        "\u{1F600}", "\u{10FFFF}", "\"", "\\", "{", "}", "[", "]", ":", ",", "/", "=", "+", "%", "&", "#", "?",
    ]

    /// Half exotic, the rest printable ASCII or any scalar at all.
    static func scalar(_ random: inout SplitMix64) -> Unicode.Scalar {
        switch random.below(4) {
        case 0, 1:
            return random.pick(exotic)
        case 2:
            return Unicode.Scalar(UInt8(0x20 + random.below(0x5F)))
        default:
            return Unicode.Scalar(UInt32(random.below(0x11_0000))) ?? "\u{FFFD}"
        }
    }

    /// Up to `maximumLength` random scalars.
    static func string(_ random: inout SplitMix64, maximumLength: Int) -> String {
        var scalars = String.UnicodeScalarView()
        for _ in 0..<random.below(maximumLength + 1) {
            scalars.append(scalar(&random))
        }
        return String(scalars)
    }

    /// One to four exotic scalars put into `seed`, replacing or between its scalars.
    static func damage(_ seed: String, _ random: inout SplitMix64) -> String {
        var scalars = Array(seed.unicodeScalars)
        for _ in 0...random.below(4) {
            let index = random.below(scalars.count + 1)
            let scalar = random.pick(exotic)
            if index < scalars.count, random.below(2) == 0 {
                scalars[index] = scalar
            } else {
                scalars.insert(scalar, at: index)
            }
        }
        var result = String.UnicodeScalarView()
        result.append(contentsOf: scalars)
        return String(result)
    }
}

/// Random damage to raw bytes (an HTTP body).
enum FuzzBytes {
    /// NUL, quotes, brackets, lone continuation bytes, lead bytes without their continuation,
    /// overlong and surrogate leads, and bytes never valid in UTF-8.
    static let nasty: [UInt8] = [
        0x00, 0x22, 0x5C, 0x7B, 0x7D, 0x5B, 0x5D, 0x80, 0xBF, 0xC0,
        0xC1, 0xC3, 0xE2, 0xED, 0xF0, 0xF4, 0xF5, 0xFE, 0xFF,
    ]

    /// One to four edits: replace, insert, delete or repeat a run, cut the rest, or put a byte order
    /// mark first.
    static func damage(_ seed: Data, _ random: inout SplitMix64) -> Data {
        var bytes = Array(seed)
        for _ in 0...random.below(4) {
            let index = random.below(bytes.count + 1)
            let byte = random.below(2) == 0 ? random.pick(nasty) : random.byte()
            switch random.below(6) {
            case 0 where index < bytes.count:
                bytes[index] = byte
            case 1:
                bytes.insert(byte, at: index)
            case 2 where index < bytes.count:
                bytes.removeSubrange(index..<min(bytes.count, index + 1 + random.below(8)))
            case 3:
                bytes.removeSubrange(index...)
            case 4:
                bytes.insert(contentsOf: [0xEF, 0xBB, 0xBF], at: 0)
            default:
                let end = min(bytes.count, index + random.below(32))
                bytes.insert(contentsOf: Array(bytes[index..<end]), at: index)
            }
        }
        return Data(bytes)
    }
}
