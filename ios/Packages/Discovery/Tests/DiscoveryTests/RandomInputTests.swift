import Foundation
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// Random input built from the pieces each parser looks for, so it reaches the deeper paths:
/// whatever a parser accepts keeps its guarantees. Every iteration yields: tests share a few
/// cooperative threads, and timing tests running beside these must not wait seconds for one.
@Suite("Random input")
struct RandomInputTests {
    private static let sender = "192.168.1.134"

    @Test func ssdpAnswersFromHeaderPiecesKeepTheirGuarantees() async {
        var generator = SeededGenerator(seed: 0x5EED_0101)
        var accepted = 0
        for _ in 0..<5_000 {
            await Task.yield()
            let datagram = RandomAnswers.ssdpDatagram(using: &generator)
            guard let answer = SSDPParser.advertisement(datagram, from: Self.sender) else { continue }
            accepted += 1
            #expect(answer.host == Self.sender && answer.location.host == Self.sender)
            #expect(answer.location.scheme?.lowercased() == "http" && answer.location.user == nil)
            #expect((1...65_535).contains(answer.port) && !answer.target.isEmpty)
            #expect(answer.server.map { Guarantees.isDisplaySafe($0, maximumLength: 200) } ?? true)
            #expect(answer.lgDeviceName.map { Guarantees.isDisplaySafe($0) } ?? true)
            #expect(answer.maxAgeSeconds.map { (0...9_999_999).contains($0) } ?? true)
            #expect(answer.wakeup?.timeoutSeconds.map { (1...3_600).contains($0) } ?? true)
            #expect(answer.rokuSerial.map { (1...32).contains($0.count) } ?? true)
            #expect(answer.deviceUUID.map(Guarantees.isCanonicalUUID) ?? true)
        }
        #expect(accepted > 50)
        for _ in 0..<2_000 {
            await Task.yield()
            let noise = Mutator.randomBytes(maximumCount: 1_500, using: &generator)
            #expect(SSDPParser.advertisement(noise, from: Self.sender) == nil)
        }
    }

    @Test func jsonAnswersFromAnswerPiecesKeepTheirGuarantees() async {
        var generator = SeededGenerator(seed: 0x5EED_0102)
        var samsungIdentified = 0
        var lgIdentified = 0
        for iteration in 0..<3_000 {
            await Task.yield()
            var samsung = RandomAnswers.samsungAnswer(using: &generator)
            var hello = Data(RandomAnswers.lgHello(using: &generator).utf8)
            if iteration.isMultiple(of: 3) {
                samsung = Mutator.mutate(samsung, using: &generator)
                hello = Mutator.mutate(hello, using: &generator)
            }
            if let info = SamsungDeviceInfo(json: samsung) {
                samsungIdentified += 1
                #expect(Guarantees.keepsGuarantees(info))
            }
            if let parsed = LGHandshake.parseHello(String(bytes: hello, encoding: .utf8) ?? "") {
                lgIdentified += 1
                #expect(parsed.deviceUUID.map(Guarantees.isCanonicalUUID) ?? true)
                #expect(parsed.osVersion.map { Guarantees.isDisplaySafe($0, maximumLength: 32) } ?? true)
            }
            let model = LGHandshake.modelName(fromSystemInfoReply: RandomAnswers.lgSystemInfo(using: &generator))
            #expect(model.map { Guarantees.isDisplaySafe($0, maximumLength: 40) } ?? true)
        }
        #expect(samsungIdentified > 500)
        #expect(lgIdentified > 500)
    }

    @Test func bonjourServicesOfAnyShapeGiveSafeClues() async {
        var generator = SeededGenerator(seed: 0x5EED_0103)
        var clues = 0
        for _ in 0..<4_000 {
            await Task.yield()
            switch BonjourClassifier.clue(for: RandomAnswers.bonjourService(using: &generator)) {
            case .androidTV(let name, _):
                clues += 1
                #expect(Guarantees.isSafeName(name))
            case .samsung(let uuid, let infoHost):
                clues += 1
                #expect(uuid.map(Guarantees.isCanonicalUUID) ?? true)
                #expect(infoHost.map { IPv4Host($0)?.isLocalNetwork == true } ?? true)
            case .receiver(let brands, let hint):
                clues += 1
                #expect(!brands.isEmpty && Guarantees.isSafeName(hint.name))
                #expect(hint.model.map { Guarantees.isDisplaySafe($0) } ?? true)
                #expect(hint.manufacturer?.lowercased().hasPrefix("apple") != true)
                #expect(hint.hardwareIDs.allSatisfy(Guarantees.isHardwareID))
            case nil:
                break
            }
        }
        #expect(clues > 1_000)
    }

    @Test func identifiersAndHeaderValuesStayCanonical() async {
        var generator = SeededGenerator(seed: 0x5EED_0104)
        let prefixes = [
            "", "uuid:", "UUID: ", "max-age=", "Max-Age : ", "MAC=", "Timeout=", "http://192.168.1.", "_tcp.",
        ]
        let alphabet = Array("0123456789abcdefABCDEF-:;=., %xX\u{0}\u{202E}")
        for _ in 0..<5_000 {
            await Task.yield()
            var text = prefixes.pick(using: &generator)
            for _ in 0..<Int.random(in: 0...40, using: &generator) {
                text.append(alphabet.pick(using: &generator))
            }
            #expect(HardwareID.uuidValue(text).map(Guarantees.isCanonicalUUID) ?? true, "\(text)")
            #expect(SSDPParser.maxAge(fromCacheControl: text).map { (0...9_999_999).contains($0) } ?? true)
            #expect(SSDPParser.wakeup(from: text)?.timeoutSeconds.map { (1...3_600).contains($0) } ?? true)
            #expect(BonjourClassifier.infoHost(text).map { IPv4Host($0)?.isLocalNetwork == true } ?? true)
            #expect(!BonjourClassifier.normalizedType(text).hasSuffix("."))
            #expect(RokuDeviceInfo.flag(text) == nil || ["true", "false"].contains(text.lowercased()))
        }
    }

    /// Addresses typed in other scripts, with stray spaces, separators and symbols: whatever is
    /// accepted is a plain ASCII literal that reads back as itself.
    @Test func typedAddressesInAnyScriptKeepTheirGuarantees() async {
        var generator = SeededGenerator(seed: 0x5EED_0105)
        let seeds = ["192.168.1.20", "10.0.0.5", "169.254.3.4", "fe80::1%en0", "[fd12:3456::1]", "::ffff:10.0.0.1"]
        let zeros: [UInt32] = [0x30, 0x0660, 0x06F0, 0x0966, 0xFF10, 0x1D7CE]
        let pieces = [
            " ", "\u{00A0}", "\u{3000}", "\t", ",", "\u{066B}", ".", ":", "%", "[", "]", "\u{0301}", "\u{200D}",
            "\u{202E}", "\u{1F4FA}", "\u{00B2}", "\u{2460}", "\u{FF0E}", "a", "-", "+", "\u{0}", "0",
        ]
        var accepted = 0
        for iteration in 0..<6_000 {
            await Task.yield()
            let seed = Guarantees.written(seeds[iteration % seeds.count], withZero: zeros.pick(using: &generator))
            var characters = Array(seed)
            for _ in 0..<Int.random(in: 0...2, using: &generator) {
                let position = Int.random(in: 0...characters.count, using: &generator)
                let piece = Array(pieces.pick(using: &generator))
                if position < characters.count, Bool.random(using: &generator) {
                    characters.replaceSubrange(position...position, with: piece)
                } else {
                    characters.insert(contentsOf: piece, at: position)
                }
            }
            let text = String(characters)
            guard let address = try? ManualAddress(text) else { continue }
            accepted += 1
            #expect(address.host.allSatisfy { $0.isASCII && !$0.isWhitespace && $0 != "[" && $0 != "]" }, "\(text)")
            #expect((try? ManualAddress(address.host)) == address, "\(text)")
            #expect(address.isIPv6 == address.host.contains(":"), "\(text)")
        }
        #expect(accepted > 1_500)
    }

    /// Most random masks are wider than a /22, so most plans hold 1,021 hosts, each checked: 80
    /// rounds keep the suite light for the timing tests beside it, with a yield per plan so it
    /// never holds a thread of the test pool for long.
    @Test func subnetPlansStayInsideTheirSubnet() async {
        var generator = SeededGenerator(seed: 0x5EED_0106)
        for _ in 0..<80 {
            await Task.yield()
            var interfaces: [NetworkInterface] = []
            for _ in 0..<Int.random(in: 1...4, using: &generator) {
                interfaces.append(RandomAnswers.networkInterface(using: &generator))
            }
            if let chosen = SubnetPlanner.preferredInterface(among: interfaces) {
                #expect(chosen.isUp && !chosen.isLoopback && IPv4Host(chosen.address)?.isLocalNetwork == true)
                #expect(["en", "eth", "wl"].contains { chosen.name.lowercased().hasPrefix($0) })
            }
            for interface in interfaces {
                await Task.yield()
                let hosts = SubnetPlanner.sweepHosts(around: interface)
                #expect(hosts.count <= 1_022 && Set(hosts).count == hosts.count)
                #expect(!hosts.contains(interface.address))
                guard let address = IPv4Host(interface.address) else {
                    #expect(hosts.isEmpty)
                    continue
                }
                let mask = IPv4Host(interface.netmask)
                #expect(hosts.allSatisfy { Guarantees.isSweepable($0, near: address, netmask: mask) })
            }
        }
    }

    @Test func rokuAnswersOfAnyShapeGiveSafeCandidates() async throws {
        var generator = SeededGenerator(seed: 0x5EED_0107)
        let body = try Fixtures.data(FixtureFiles.rokuBody("bodies/device-info-tv.xml"))
        let statuses = [200, 200, 401, 403, 404, 500, 302]
        let servers: [String?] = ["Roku/16.1.0 UPnP/1.0 Roku/16.1.0", "roku", "nginx", "", nil]
        for _ in 0..<1_500 {
            await Task.yield()
            var headers: [String: String] = [:]
            headers["server"] = servers.pick(using: &generator)
            let isMutated = Bool.random(using: &generator)
            let noise = Mutator.randomBytes(maximumCount: 300, using: &generator)
            let answer = isMutated ? Mutator.mutate(body, using: &generator) : noise
            let response = HTTPResponse(status: statuses.pick(using: &generator), headers: headers, body: answer)
            guard let candidate = BrandProber.rokuCandidate(response, host: Self.sender) else { continue }
            #expect(candidate.tvProtocol == .rokuECP && candidate.host == Self.sender)
            #expect([200, 401, 403].contains(response.status))
            #expect(Guarantees.isSafeName(candidate.name))
            #expect(candidate.room.map { Guarantees.isDisplaySafe($0) } ?? true)
            #expect(candidate.hardwareIDs.allSatisfy(Guarantees.isHardwareID))
        }
    }
}

/// Brand probes against devices that flood, ramble or send oversized answers: no identification
/// from junk, at most eight messages read per handshake step, and no waiting for the deadline.
@Suite("Hostile devices")
struct HostileDeviceTests {
    private static let host = "192.168.1.20"

    private static func probe(_ network: TestNetwork, brands: Set<ProbeBrand>) async -> BrandProber.Report {
        await BrandProber(dependencies: network.dependencies)
            .probe(host: host, brands: brands, timeout: .seconds(10))
    }

    /// The ninth message is a valid hello: it is never read, and the probe ends long before its deadline.
    @Test func aFloodingTVIsReadAtMostEightMessagesPerStep() async throws {
        let hello = try BrandAnswers.lgMessage("hello.webos26")
        let noise = Array(repeating: WebSocketMessage.text(#"{"type":"noise"}"#), count: 8)
        let blobs = Array(repeating: WebSocketMessage.binary(Data(count: 65_536)), count: 100)
        let connection = FakeWebSocketConnection { _ in noise + [.text(hello)] + blobs }
        var network = TestNetwork()
        network.webSockets = FakeWebSocketConnector(connection: connection)
        let clock = ContinuousClock()
        let start = clock.now
        let report = await Self.probe(network, brands: [.lg])
        #expect(clock.now - start < .seconds(5))
        #expect(report.candidates.isEmpty)
        #expect(report.hostResponded)
        #expect(connection.closed)
    }

    /// Every answer is read with a size limit: one past it gives nothing, however well it starts.
    @Test func oversizedHTTPAnswersGiveNoCandidate() async throws {
        let padding = Data(repeating: 0x20, count: 131_072)
        let roku = try Fixtures.data(FixtureFiles.rokuBody("bodies/device-info-tv.xml")) + padding
        let samsung = try BrandAnswers.samsungJSON() + padding
        var network = TestNetwork()
        network.http = FakeHTTPClient { request in
            let isRoku = request.url.port == 8060
            let headers = isRoku ? ["server": "Roku/16.1.0 UPnP/1.0 Roku/16.1.0"] : [:]
            return HTTPResponse(status: 200, headers: headers, body: isRoku ? roku : samsung)
        }
        let report = await Self.probe(network, brands: [.samsung, .roku])
        #expect(report.candidates.isEmpty)
        #expect(network.http.requests.count >= 2)
        #expect(network.http.requests.allSatisfy { $0.maximumResponseBytes <= 131_072 })
    }

    /// Batches of eight messages: binary junk, recorded answers and mutated ones, so the probe never
    /// waits for more and every handshake path is taken.
    @Test func junkConversationsGiveSafeLGCandidates() async throws {
        var generator = SeededGenerator(seed: 0x5EED_0108)
        let hello = Data(try BrandAnswers.lgMessage("hello.webos26").utf8)
        let reply = try BrandAnswers.lgMessage("getSystemInfo.before-register")
        let systemInfo = Data(reply.replacingOccurrences(of: "get_sys_info", with: LGHandshake.systemInfoID).utf8)
        let clock = ContinuousClock()
        var identified = 0
        for _ in 0..<40 {
            let first = RandomAnswers.lgBatch(seeds: [hello, systemInfo], using: &generator)
            let second = RandomAnswers.lgBatch(seeds: [hello, systemInfo], using: &generator)
            let connection = FakeWebSocketConnection { message in
                switch message {
                case .text(LGHandshake.hello):
                    return first
                case .text(LGHandshake.systemInfoRequest):
                    return second
                default:
                    return []
                }
            }
            var network = TestNetwork()
            network.webSockets = FakeWebSocketConnector(connection: connection)
            let started = clock.now
            let report = await Self.probe(network, brands: [.lg])
            #expect(clock.now - started < .seconds(5))
            guard let candidate = report.candidates.first else { continue }
            identified += 1
            #expect(candidate.tvProtocol == .lgWebOS && candidate.host == Self.host)
            #expect(candidate.hardwareIDs.allSatisfy(Guarantees.isHardwareID))
            #expect(Guarantees.isSafeName(candidate.name))
            #expect(candidate.model.map { Guarantees.isDisplaySafe($0, maximumLength: 40) } ?? true)
        }
        #expect(identified > 0)
    }
}

/// What the parsers promise about the values they return.
enum Guarantees {
    /// A UUID as `HardwareID.uuidValue` returns it: 8 to 64 lower-case hex digits and dashes.
    static func isCanonicalUUID(_ text: String) -> Bool {
        (8...64).contains(text.count) && text.allSatisfy { "0123456789abcdef-".contains($0) }
    }

    /// Text as `DisplayText.clean` returns it: not empty, capped, no control or bidi characters.
    static func isDisplaySafe(_ text: String, maximumLength: Int = 100) -> Bool {
        guard !text.isEmpty, text.count <= maximumLength else { return false }
        return text.unicodeScalars.allSatisfy { $0.properties.generalCategory != .control && !isBidiControl($0) }
    }

    static func isSafeName(_ name: RankedName?) -> Bool {
        name.map { isDisplaySafe($0.text) } ?? true
    }

    /// A hardware id of a known kind with a lower-cased value.
    static func isHardwareID(_ id: String) -> Bool {
        guard let kind = ["uuid:", "serial:", "mac:", "bt:"].first(where: { id.hasPrefix($0) }) else { return false }
        let value = id.dropFirst(kind.count)
        return !value.isEmpty && value == value.lowercased()
    }

    static func keepsGuarantees(_ info: SamsungDeviceInfo) -> Bool {
        let texts: [(text: String?, limit: Int)] = [
            (info.name, 100), (info.modelName, 40), (info.modelCode, 40), (info.powerState, 20),
        ]
        for (text, limit) in texts {
            guard let text else { continue }
            guard isDisplaySafe(text, maximumLength: limit) else { return false }
        }
        let isYearValid = info.modelYear.map { (2010...2099).contains($0) } ?? true
        return isYearValid && (info.deviceUUID.map(isCanonicalUUID) ?? true)
    }

    /// A host of the subnet of `address` (`netmask` when it is a prefix of /22 or longer, else the
    /// /22 that holds `address`), and never the network or broadcast address of that subnet.
    static func isSweepable(_ host: String, near address: IPv4Host, netmask: IPv4Host?) -> Bool {
        guard let host = IPv4Host(host), let netmask else { return false }
        let inverted = ~netmask.value
        let isPrefix = inverted & (inverted &+ 1) == 0 && netmask.value.nonzeroBitCount >= 22
        let mask: UInt32 = isPrefix ? netmask.value : 0xFFFF_FC00
        let network = address.value & mask
        return host.value & mask == network && host.value != network && host.value != network | ~mask
    }

    /// `text` with its ASCII digits written in the script whose zero is `zero`.
    static func written(_ text: String, withZero zero: UInt32) -> String {
        var scalars = String.UnicodeScalarView()
        for scalar in text.unicodeScalars {
            let digit = scalar.value &- 0x30
            scalars.append(digit < 10 ? Unicode.Scalar(zero + digit) ?? scalar : scalar)
        }
        return String(scalars)
    }

    private static func isBidiControl(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x061C, 0x200E, 0x200F, 0x202A...0x202E, 0x2066...0x2069:
            return true
        default:
            return false
        }
    }
}

extension Array {
    /// A random element of a non-empty array.
    func pick(using generator: inout SeededGenerator) -> Element {
        self[Int.random(in: 0..<count, using: &generator)]
    }
}
