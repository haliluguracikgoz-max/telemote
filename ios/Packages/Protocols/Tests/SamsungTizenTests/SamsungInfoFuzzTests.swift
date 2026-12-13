import Foundation
import ProtocolSupport
import RemoteCore
import Testing

@testable import SamsungTizen

/// Fixed-seed fuzz of the device info body (`GET http://<ip>:8001/api/v2/`): every body cut at every
/// byte, damaged bytes, every value given a wrong type or removed, a broken `isSupport`, oversized
/// and deeply nested bodies (docs/protocols/samsung.md §3 and §8).
@Suite("Samsung device info fuzzing", .timeLimit(.minutes(1)))
struct SamsungInfoFuzzTests {
    static func bodies() throws -> [Data] {
        try SamsungDeviceInfoTests.fixtures.map { try SamsungFixtures.infoBody($0) }
    }

    static func text(_ body: Data) -> String {
        String(bytes: body, encoding: .utf8) ?? "\(body.count) bytes, not UTF-8"
    }

    /// The flag rule written out again: the string "true" in any case is true, any other string false,
    /// anything else unknown.
    static func flag(_ value: JSONValue?) -> Bool? {
        guard case .string(let text)? = value else { return nil }
        return text.lowercased() == "true"
    }

    /// What in a decoded info breaks the limits, or nil: the year, the name, model, id and MAC as the
    /// controller takes them for `TVDevice`.
    static func violation(in info: SamsungDeviceInfo) -> String? {
        if let year = info.modelYear, !(2_000...2_099).contains(year) {
            return "model year"
        }
        if let name = SamsungDeviceInfo.displayText(info.name, maximumLength: 100),
            !SamsungParserRules.isShowable(name, maximumLength: 100)
        {
            return "name"
        }
        if let model = SamsungDeviceInfo.displayText(info.modelName, maximumLength: 40),
            !SamsungParserRules.isShowable(model, maximumLength: 40)
        {
            return "model"
        }
        if let uuid = SamsungDeviceInfo.uuid(info.deviceID), !SamsungTextFuzzTests.isUUID(uuid) {
            return "device id"
        }
        if let mac = info.wakeOnLANAddress, !SamsungTextFuzzTests.isUsable(mac) {
            return "MAC"
        }
        return info.supportsTouchPad != nil && info.isSupport == nil ? "touch pad without isSupport" : nil
    }

    /// What the parser gets wrong about `body` by the rules of the fixtures README, or nil.
    static func problem(with body: JSONValue) -> String? {
        let info = try? SamsungDeviceInfo.parse(body.jsonData())
        let smartTV = JSONValue.string("Samsung SmartTV")
        guard let device = body["device"]?.objectValue, body["type"] == smartTV || device["type"] == smartTV else {
            return info == nil ? nil : "accepted"
        }
        guard let info else { return "refused" }
        if info.supportsTokenAuth != (flag(device["TokenAuthSupport"]) == true) {
            return "token flag"
        }
        if info.isFrameTV != flag(device["FrameTVSupport"]) {
            return "frame flag"
        }
        let power = device["PowerState"]?.stringValue?.lowercased()
        if info.powerState?.rawValue != (power == "on" || power == "standby" ? power : nil) {
            return "power state"
        }
        return violation(in: info)
    }

    /// A body cut at any byte is refused.
    @Test func everyCutBodyIsRefused() throws {
        var findings = FuzzFindings()
        for body in try Self.bodies() {
            let cuts = SamsungEventFuzzTests.cutPoints(body.count).map { body.prefix($0) }
            for cut in cuts where (try? SamsungDeviceInfo.parse(cut)) != nil {
                findings.note("read", input: Self.text(cut))
            }
        }
        #expect(findings.isEmpty, "\(findings.summary)")
    }

    /// Damaged bytes (NUL, quotes, brackets, bytes that break UTF-8, a byte order mark, cuts and
    /// repeats) never break the limits.
    @Test func damagedBytesKeepTheLimits() throws {
        var random = SplitMix64(seed: 0x0000_B17E_5000)
        let bodies = try Self.bodies()
        var findings = FuzzFindings()
        var read = 0
        for _ in 0..<3_000 {
            let seed = random.pick(bodies)
            let body = FuzzBytes.damage(seed, &random)
            guard let info = try? SamsungDeviceInfo.parse(body) else { continue }
            read += 1
            findings.note(Self.violation(in: info), input: Self.text(body))
        }
        #expect(read > 20)
        #expect(findings.isEmpty, "\(findings.summary)")
    }

    /// Any value given another type or removed: the body is refused exactly when `device` is no object
    /// or no `type` says "Samsung SmartTV", flags read true only from the string "true", and nothing
    /// breaks the limits.
    @Test func wrongTypesAnywhereFollowTheRules() throws {
        var findings = FuzzFindings()
        var variants = 0
        for body in try Self.bodies() {
            let tree = try JSONValue.parse(body, limits: .document)
            for path in tree.paths(limit: 64) {
                for edit in FuzzJSON.edits {
                    let mutated = tree.applying(edit, at: path[...])
                    variants += 1
                    findings.note(Self.problem(with: mutated), input: (try? mutated.jsonString()) ?? "")
                }
            }
        }
        #expect(variants > 3_000)
        #expect(findings.isEmpty, "\(findings.summary)")
    }

    /// `isSupport` is JSON inside a string: whole, it is kept; damaged, wrongly typed or too deep, it
    /// is dropped and the rest of the info still decodes the same.
    @Test func aBrokenIsSupportIsDropped() throws {
        let body = try SamsungFixtures.infoBody("rest-device-info-2020")
        let tree = try JSONValue.parse(body, limits: .document)
        let inner = try #require(tree["isSupport"]?.stringValue)
        let reference = try SamsungDeviceInfo.parse(body)
        let limits = JSONLimits(maximumBytes: SamsungDeviceInfo.maximumBodyBytes, maximumDepth: 16)
        var random = SplitMix64(seed: 0x0000_1550_0127)
        let deep = String(repeating: "[", count: 100_000) + String(repeating: "]", count: 100_000)
        var variants = [inner, deep, "", "null", "[]", #""{}""#, String(inner.dropLast())]
        for _ in 0..<500 {
            variants.append(SamsungFuzzTests.mutate(inner, using: &random))
        }
        var findings = FuzzFindings()
        for variant in variants {
            let data = try tree.applying(.put(.string(variant)), at: [JSONStep.key("isSupport")][...]).jsonData()
            let info = try? SamsungDeviceInfo.parse(data)
            var rest = info
            rest?.isSupport = reference.isSupport
            rest?.supportsTouchPad = reference.supportsTouchPad
            let expected = (try? JSONValue.parse(variant, limits: limits))?.objectValue
            if info?.isSupport != expected || rest != reference {
                findings.note("isSupport", input: variant)
            }
        }
        #expect(reference.isSupport != nil)
        #expect(findings.isEmpty, "\(findings.summary)")
    }

    /// Too deep is refused before it is read, over 256 KiB is refused, exactly 256 KiB is read, and a
    /// 200 000-character name is capped; all in bounded time.
    @Test func hugeBodiesEndQuickly() throws {
        let limit = SamsungDeviceInfo.maximumBodyBytes
        let body = try SamsungFixtures.infoBody("rest-device-info-2020")
        let padded = body + Data(repeating: UInt8(ascii: " "), count: limit - body.count)
        let nesting = String(repeating: "[", count: 100_000) + String(repeating: "]", count: 100_000)
        let deep = Data(#"{"device":\#(nesting),"type":"Samsung SmartTV"}"#.utf8)
        let name = [JSONStep.key("device"), .key("name")]
        let tree = try JSONValue.parse(body, limits: .document)
        let named = try tree.applying(.put(.string(String(repeating: "A", count: 200_000))), at: name[...]).jsonData()
        var read: [Bool] = []
        var longName: SamsungDeviceInfo?
        let time = ContinuousClock().measure {
            read = [padded, padded + Data([0x20]), deep].map { (try? SamsungDeviceInfo.parse($0)) != nil }
            longName = try? SamsungDeviceInfo.parse(named)
        }
        #expect(time < SamsungEventFuzzTests.patience)
        #expect(read == [true, false, false])
        #expect(try SamsungDeviceInfo.parse(padded) == SamsungDeviceInfo.parse(body))
        #expect(SamsungDeviceInfo.displayText(longName?.name, maximumLength: 100) == String(repeating: "A", count: 100))
    }
}

/// Fixed-seed fuzz of the text the adapter takes from the TV: names and model codes, device ids,
/// model years and flags, the MAC for Wake-on-LAN, the token written back into the channel URL and
/// the base64 field text.
@Suite("Samsung text fuzzing", .timeLimit(.minutes(1)))
struct SamsungTextFuzzTests {
    /// 8 to 64 lower-case hex digits or dashes.
    static func isUUID(_ text: String) -> Bool {
        guard (8...64).contains(text.utf8.count) else { return false }
        return text.utf8.allSatisfy { (0x30...0x39).contains($0) || (0x61...0x66).contains($0) || $0 == 0x2D }
    }

    /// Six bytes, neither all zero nor broadcast.
    static func isUsable(_ mac: MACAddress) -> Bool {
        mac.bytes.count == 6 && mac.bytes.contains { $0 != 0x00 } && mac.bytes.contains { $0 != 0xFF }
    }

    static func hex(_ byte: UInt8, uppercase: Bool) -> String {
        let digits = Array(uppercase ? "0123456789ABCDEF" : "0123456789abcdef")
        return String([digits[Int(byte >> 4)], digits[Int(byte & 0x0F)]])
    }

    /// Words of letters, digits and symbols from several scripts, one space apart: nothing to clean.
    static func cleanText(_ random: inout SplitMix64) -> String {
        let letters = Array("abcXYZ019çğıİöşüßж中文\u{663}€😀")
        var words: [String] = []
        for _ in 0...random.below(6) {
            words.append(String((0...random.below(8)).map { _ in random.pick(letters) }))
        }
        return words.joined(separator: " ")
    }

    /// What the channel URLs get wrong about `token` and `name`, or nil.
    static func urlProblem(token: String, name: String) -> String? {
        let host = SamsungTestTV.host
        let secure = SamsungMessages.channelURL(host: host, secure: true, clientName: name, token: token)
        let plain = SamsungMessages.channelURL(host: host, secure: false, clientName: name, token: token)
        guard let secure, let plain else { return "no URL" }
        let items = URLComponents(url: secure, resolvingAgainstBaseURL: false)?.queryItems ?? []
        let values = Dictionary(items.map { ($0.name, $0.value ?? "") }, uniquingKeysWith: { first, _ in first })
        if items.count != 2 || values["token"] != token || values["name"] != SamsungMessages.base64(name) {
            return "secure URL"
        }
        return plain.absoluteString.contains("token=") ? "token on port 8001" : nil
    }

    /// One to three characters of base64 replaced or inserted, padding and strangers included.
    static func damageBase64(_ text: String, _ random: inout SplitMix64) -> String {
        let alphabet = Array("ABQRSYZabcwxyz0189+/=%-_ \n")
        var characters = Array(text)
        for _ in 0...random.below(3) {
            let index = random.below(characters.count + 1)
            let character = random.pick(alphabet)
            if index < characters.count, random.below(3) > 0 {
                characters[index] = character
            } else {
                characters.insert(character, at: index)
            }
        }
        return String(characters)
    }

    /// Names and model codes from the TV are always safe to show, whatever they hold, and clean text
    /// within the limit comes out unchanged.
    @Test func textFromTheTVIsSafeToShow() {
        var random = SplitMix64(seed: 0x0000_7E87_5AFE)
        var findings = FuzzFindings()
        for attempt in 0..<3_000 {
            let limit = [1, 40, 100][attempt % 3]
            let text = FuzzText.string(&random, maximumLength: 400)
            let shown = SamsungDeviceInfo.displayText(text, maximumLength: limit)
            if let shown, !SamsungParserRules.isShowable(shown, maximumLength: limit) {
                findings.note("shown", input: text)
            }
            let clean = Self.cleanText(&random)
            let kept = SamsungDeviceInfo.displayText(clean, maximumLength: 100) == clean
            findings.note(kept ? nil : "changed", input: clean)
        }
        #expect(findings.isEmpty, "\(findings.summary)")
    }

    /// Ids, model codes and flags read from random text keep their rules, and real ids in any case, with
    /// or without `uuid:`, come out lower-cased.
    @Test func idsAndModelCodesFollowTheRules() {
        var random = SplitMix64(seed: 0x0000_1D50_0000)
        var findings = FuzzFindings()
        for _ in 0..<3_000 {
            let text = FuzzText.string(&random, maximumLength: 80)
            if let uuid = SamsungDeviceInfo.uuid(text), !Self.isUUID(uuid) {
                findings.note("uuid", input: text)
            }
            if let year = SamsungDeviceInfo.modelYear(fromModel: text), !(2_000...2_099).contains(year) {
                findings.note("model year", input: text)
            }
            let flag = SamsungDeviceInfo.flag(.string(text))
            findings.note(flag == (text.lowercased() == "true") ? nil : "flag", input: text)
            _ = SamsungDeviceInfo.needsEncryptedPairing(text)
        }
        let digits = Array("0123456789abcdefABCDEF-")
        for _ in 0..<1_000 {
            let id = String((0..<(8 + random.below(57))).map { _ in random.pick(digits) })
            let text = random.pick(["", "uuid:", "UUID:", " uuid:"]) + id + random.pick(["", " "])
            findings.note(SamsungDeviceInfo.uuid(text) == id.lowercased() ? nil : "real id", input: text)
        }
        #expect(findings.isEmpty, "\(findings.summary)")
    }

    /// Every usable address comes back from each written form, in any case and with spaces around; any
    /// other text gives nil or a usable address that reads back the same.
    @Test func macAddressesRoundTrip() {
        var random = SplitMix64(seed: 0x0000_3AC0_FFEE)
        var findings = FuzzFindings()
        for _ in 0..<2_000 {
            let bytes = (0..<6).map { _ in random.byte() }
            let uppercase = random.below(2) == 0
            let separator = random.pick([":", "-", ""])
            let written = bytes.map { Self.hex($0, uppercase: uppercase) }.joined(separator: separator)
            let text = random.pick(["", " ", "\n"]) + written + random.pick(["", "\t"])
            let expected = MACAddress(bytes: bytes).flatMap { Self.isUsable($0) ? $0 : nil }
            findings.note(SamsungWakeOnLAN.parseMAC(text) == expected ? nil : "written form", input: text)
            let noise = FuzzText.damage(text, &random)
            let noisy = SamsungWakeOnLAN.parseMAC(noise)
            if let noisy, !Self.isUsable(noisy) || SamsungWakeOnLAN.parseMAC(noisy.description) != noisy {
                findings.note("noise", input: noise)
            }
        }
        #expect(SamsungWakeOnLAN.parseMAC("00:00:00:00:00:00") == nil)
        #expect(SamsungWakeOnLAN.parseMAC("FF-FF-FF-FF-FF-FF") == nil)
        #expect(findings.isEmpty, "\(findings.summary)")
    }

    /// A token from the TV goes back into the channel URL intact, whatever printable characters it
    /// holds, beside the base64 client name; the URL for port 8001 never carries it.
    @Test func tokensGoBackIntoTheURLIntact() {
        var random = SplitMix64(seed: 0x0000_70CE_0000)
        var findings = FuzzFindings()
        for _ in 0..<1_000 {
            var token = ""
            for _ in 0...random.below(SamsungEvent.maximumTokenLength - 1) {
                token.unicodeScalars.append(Unicode.Scalar(UInt8(0x21 + random.below(0x5E))))
            }
            let name = FuzzText.string(&random, maximumLength: 40)
            findings.note(SamsungEvent.normalizedToken(.string(token)) == token ? nil : "normalised", input: token)
            findings.note(Self.urlProblem(token: token, name: name), input: token)
        }
        #expect(findings.isEmpty, "\(findings.summary)")
    }

    /// Field text survives the base64 round trip, and only canonical base64 of UTF-8 is taken: what
    /// decodes encodes back to the same text, on every platform.
    @Test func onlyCanonicalBase64IsTaken() {
        var random = SplitMix64(seed: 0x0000_B640_0000)
        var findings = FuzzFindings()
        for _ in 0..<2_000 {
            let text = FuzzText.string(&random, maximumLength: 60)
            let encoded = Data(text.utf8).base64EncodedString()
            findings.note(SamsungEvent.decodeBase64UTF8(encoded) == text ? nil : "round trip", input: text)
            let damaged = Self.damageBase64(encoded, &random)
            let decoded = SamsungEvent.decodeBase64UTF8(damaged)
            if let decoded, Data(decoded.utf8).base64EncodedString() != damaged {
                findings.note("not canonical", input: damaged)
            }
            let bytes = (0..<random.below(24)).map { _ in random.byte() }
            let taken = SamsungEvent.decodeBase64UTF8(Data(bytes).base64EncodedString()) != nil
            findings.note(taken == (String(validating: bytes, as: UTF8.self) != nil) ? nil : "UTF-8", input: "\(bytes)")
        }
        #expect(findings.isEmpty, "\(findings.summary)")
    }
}
