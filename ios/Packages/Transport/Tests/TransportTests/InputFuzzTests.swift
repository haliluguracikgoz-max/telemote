import Foundation
import Testing

@testable import Transport

// Fuzz tests for the rest of what Transport checks: response bodies against their limit, header
// names and values, the URLs it dials, and the host literals Wake-on-LAN turns into broadcast
// addresses. Seeded: a failing case repeats exactly, and each message names the case.

@Suite("Fuzzing HTTP, URL and address input")
struct InputFuzzTests {
    static let letters = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    /// The RFC 9110 token characters, spelled out apart from `HTTPHeaderRules`.
    static let tokenCharacters = Set(("!#$%&'*+-.^_`|~0123456789" + letters).utf8)

    /// Random limits, declared lengths, bytes and chunks: a body never passes its limit, a refused
    /// append keeps nothing, and a declared length is refused exactly when it is over the limit.
    @Test func responseBodiesStopAtTheirLimit() {
        var fuzzer = Fuzzer(seed: 0x424F_4459)
        for index in 0..<1_000 {
            let limit = fuzzer.int(-8...2_048)
            var body = ResponseBodyAccumulator(limit: limit)
            #expect(body.limit == max(0, limit), "case \(index)")
            let declared = Int64(fuzzer.int(-1...4_096))
            let declaredFits = (try? body.checkDeclaredLength(declared)) != nil
            #expect(declaredFits == (declared <= Int64(body.limit)), "case \(index)")
            var expected = Data()
            for _ in 0..<fuzzer.int(0...12) {
                let single = fuzzer.int(0...3) == 0
                let count = single ? 1 : fuzzer.int(0...700)
                let chunk = fuzzer.data(count: count)
                let fits = expected.count + chunk.count <= body.limit
                let appended: Bool
                if single, let byte = chunk.first {
                    appended = (try? body.append(byte: byte)) != nil
                } else {
                    appended = (try? body.append(chunk)) != nil
                }
                #expect(appended == fits, "case \(index)")
                if fits {
                    expected.append(chunk)
                }
                #expect(body.body == expected, "case \(index)")
            }
        }
    }

    /// Header names and values from a mixed alphabet (controls, CR LF, DEL, non-ASCII): accepted
    /// exactly as RFC 9110 tokens and framing-safe values; `validate` and `normalized` agree.
    @Test func headerRulesMatchRFC9110() {
        let alphabet = Array("aZ09-_.!#$%&'*+^`|~ :;,\"()/<=>?@[\\]{}\t\r\n\u{0}\u{1F}\u{7F}é€😀")
        var fuzzer = Fuzzer(seed: 0x4844_5253)
        for index in 0..<3_000 {
            var headers: [String: String] = [:]
            for _ in 0..<fuzzer.int(0...3) {
                let name = fuzzer.string(from: alphabet, maxCount: 8)
                let value = fuzzer.string(from: alphabet, maxCount: 12)
                let nameIsValid = !name.isEmpty && name.utf8.allSatisfy(Self.tokenCharacters.contains)
                let valueIsValid = value.utf8.allSatisfy { $0 == 0x09 || ($0 >= 0x20 && $0 != 0x7F) }
                #expect(HTTPHeaderRules.isValidName(name) == nameIsValid, "case \(index): \(name.debugDescription)")
                #expect(HTTPHeaderRules.isValidValue(value) == valueIsValid, "case \(index): \(value.debugDescription)")
                headers[name] = value
            }
            let allValid = headers.allSatisfy {
                HTTPHeaderRules.isValidName($0.key) && HTTPHeaderRules.isValidValue($0.value)
            }
            #expect(((try? HTTPHeaderRules.validate(headers)) != nil) == allValid, "case \(index)")
            let normalized = HTTPHeaderRules.normalized(headers)
            #expect(normalized.count <= headers.count, "case \(index)")
            for (name, value) in headers where !value.isEmpty {
                #expect(normalized[name.lowercased()]?.contains(value) == true, "case \(index)")
            }
        }
    }

    /// URLs built from good and bad pieces: an endpoint comes back only for its own two schemes,
    /// with a host and a port from 1 to 65535; anything else is `invalidURL`, never a trap.
    @Test func urlEndpointsAcceptOnlyWhatTheyCanDial() {
        let schemes = ["ws", "wss", "WS", "Wss", "http", "https", "HTTP", "ftp", "", "ws2", "wss+unix"]
        let hosts = [
            "192.168.1.20", "[fe80::1%25en0]", "[::1]", "tv.local", "%31%39%32.168.1.1", "", "[]", "a b", "[fe80::1",
        ]
        let ports = ["", ":0", ":1", ":8001", ":65535", ":65536", ":99999999999999999999", ":-1", ":", ":8a"]
        let paths = ["", "/", "/api/v2/channels/samsung.remote.control?name=VGVsZW1vdGU", "/%00", "#frag", "?q=%F0"]
        var fuzzer = Fuzzer(seed: 0x5552_4C31)
        var dialable = 0
        for index in 0..<2_000 {
            let pieces = [fuzzer.pick(schemes), "://", fuzzer.pick(hosts), fuzzer.pick(ports), fuzzer.pick(paths)]
            let text = pieces.joined()
            guard let url = URL(string: text) else { continue }
            let scheme = url.scheme?.lowercased()
            for (plain, secure) in [("ws", "wss"), ("http", "https")] {
                do {
                    let endpoint = try plain == "ws" ? URLEndpoint.webSocket(url) : URLEndpoint.http(url)
                    #expect(scheme == plain || scheme == secure, "case \(index): \(text)")
                    #expect(endpoint.usesTLS == (scheme == secure), "case \(index): \(text)")
                    #expect(!endpoint.host.isEmpty && endpoint.port != 0, "case \(index): \(text)")
                    dialable += 1
                } catch {
                    #expect((error as? TransportError) == .invalidURL, "case \(index): \(text): \(error)")
                }
            }
        }
        #expect(dialable > 100, "only \(dialable) dialable URLs: the pieces miss the parser")
    }

    /// Edited host literals and random interfaces: a broadcast address only for a private,
    /// non-loopback IPv4 TV on an interface's subnet, and then that subnet's broadcast address.
    @Test func broadcastOnlyForPrivateTVsOnALocalSubnet() {
        let hosts = [
            "192.168.1.20", "10.0.0.5", "172.16.4.9", "172.31.0.2", "169.254.3.3", "127.0.0.1", "8.8.8.8",
            "100.64.0.1", "172.32.0.1", "fe80::1", "::ffff:192.168.1.20", "tv.local",
        ]
        let alphabet = Array("0123456789.:abcdef%x -")
        var fuzzer = Fuzzer(seed: 0x574F_4C31)
        var found = 0
        for index in 0..<3_000 {
            let seed = fuzzer.pick(hosts)
            let host = fuzzer.edit(seed, alphabet: alphabet)
            var interfaces: [IPv4InterfaceAddress] = []
            for _ in 0..<fuzzer.int(0...3) {
                interfaces.append(Self.interface(near: host, &fuzzer))
            }
            let broadcast = DirectedBroadcast.address(for: host, interfaces: interfaces)
            #expect(broadcast == Self.expectedBroadcast(for: host, interfaces: interfaces), "case \(index): \(host)")
            found += broadcast == nil ? 0 : 1
        }
        #expect(found > 50, "only \(found) broadcast addresses: the cases miss the subnet rule")
    }

    /// Random addresses and netmasks: a broadcast address exactly for contiguous /8 to /30 masks,
    /// on the subnet; dotted text round-trips.
    @Test func netmasksGiveABroadcastOnlyWhenContiguous() {
        var fuzzer = Fuzzer(seed: 0x4D41_534B)
        for index in 0..<3_000 {
            let address = fuzzer.uint32()
            let netmask = fuzzer.int(0...1) == 0 ? IPv4Math.mask(prefix: fuzzer.int(0...32)) : fuzzer.uint32()
            let interface = IPv4InterfaceAddress(address: address, netmask: netmask)
            #expect((interface.broadcastAddress != nil) == Self.isUsable(netmask), "case \(index)")
            if let broadcast = interface.broadcastAddress {
                #expect(IPv4Math.value(broadcast) == address | ~netmask, "case \(index)")
                #expect(interface.contains(broadcast), "case \(index)")
            }
            let text = IPv4Math.text(address)
            #expect(IPv4Math.value(text) == address, "case \(index): \(text)")
            #expect(IPv4InterfaceAddress(address: text, netmask: IPv4Math.text(netmask)) == interface, "case \(index)")
        }
    }

    /// An interface on or near `host`'s subnet (its address with low bits changed), or at a random
    /// address, with a prefix netmask or a random one.
    static func interface(near host: String, _ fuzzer: inout Fuzzer) -> IPv4InterfaceAddress {
        let noise = UInt32(fuzzer.int(0...255))
        let random = fuzzer.uint32()
        let address = IPv4Math.value(host).map { $0 ^ noise } ?? random
        let netmask = fuzzer.int(0...4) == 0 ? fuzzer.uint32() : IPv4Math.mask(prefix: fuzzer.int(0...32))
        return IPv4InterfaceAddress(address: address, netmask: netmask)
    }

    /// The broadcast address `DirectedBroadcast` must pick, worked out apart from it: only for a
    /// private IPv4 literal (10/8, 172.16/12, 192.168/16, 169.254/16), from the first interface
    /// whose netmask is usable and whose subnet holds the TV.
    static func expectedBroadcast(for host: String, interfaces: [IPv4InterfaceAddress]) -> String? {
        guard let octets = HostAddress.ipv4Octets(host), isPrivate(octets) else { return nil }
        let value = octets.reduce(UInt32(0)) { $0 << 8 | UInt32($1) }
        let subnet = interfaces.first { isUsable($0.netmask) && value & $0.netmask == $0.address & $0.netmask }
        guard let subnet else { return nil }
        let broadcast = subnet.address | ~subnet.netmask
        return [24, 16, 8, 0].map { String(broadcast >> $0 & 0xFF) }.joined(separator: ".")
    }

    static func isPrivate(_ octets: [UInt8]) -> Bool {
        switch (octets[0], octets[1]) {
        case (10, _), (192, 168), (169, 254), (172, 16...31):
            true
        default:
            false
        }
    }

    /// True for a contiguous netmask with a /8 to /30 prefix: the ones a broadcast address exists for.
    static func isUsable(_ netmask: UInt32) -> Bool {
        let inverse = ~netmask
        return inverse & (inverse &+ 1) == 0 && (8...30).contains(netmask.nonzeroBitCount)
    }
}
