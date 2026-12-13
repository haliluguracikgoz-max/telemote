import Foundation
import Transport

@testable import Discovery

/// Seeded builders of random answers from the pieces each parser looks for: valid and invalid
/// values for every field, repeated and missing fields, and odd spellings.
enum RandomAnswers {
    // MARK: - SSDP

    private static let startLines = [
        "HTTP/1.1 200 OK", "HTTP/1.1 200 OK", "http/1.0 200 ok", "HTTP/1.1 200", "NOTIFY * HTTP/1.1",
        "HTTP/1.1 404 Not Found", "M-SEARCH * HTTP/1.1", "NOTIFY *", "",
    ]
    private static let locations = [
        "http://192.168.1.134:8060/", "http://192.168.1.134/", "HTTP://192.168.1.134:1/dial.xml",
        "http://192.168.1.134:65535/a?b#c", "http://192.168.1.135:8060/", "http://10.0.0.1:8060/",
        "https://192.168.1.134:8060/", "http://user:pw@192.168.1.134/", "http://192.168.1.134:0/",
        "http://192.168.1.134:65536/", "http://[fe80::1]:8060/", "http://192.168.001.134/", "//192.168.1.134/",
        "", "%",
    ]
    private static let targets = ["roku:ecp", "upnp:rootdevice", "urn:dial-multiscreen-org:service:dial:1", "", " "]
    private static let texts = [
        "Roku/16.1.0 UPnP/1.0", "", "   ", "\u{202E}evil", "\u{65E5}\u{672C}", "\u{7F}",
        String(repeating: "s", count: 300),
    ]
    private static let headers: [(name: String, values: [String])] = [
        ("NTS", ["ssdp:alive", "SSDP:ALIVE", "ssdp:byebye", ""]),
        ("USN", ["uuid:roku:ecp:X01900ABC123", "uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee::urn:x", "uuid:", "x"]),
        ("CACHE-CONTROL", ["max-age=1800", "max-age:60", "MAX-AGE = 5", "max-age=", "max-age=12345678", "no-cache"]),
        ("WAKEUP", ["MAC=02-1a-2b-3c-4d-5e;Timeout=10", "MAC=02:1A:2B:3C:4D:5E", "MAC=zz;Timeout=0", "Timeout=3601"]),
        ("DLNADeviceName.lge.com", ["%5BLG%5D%20webOS%20TV", "%", "%E2%80%AE%41", "%00", "Plain"]),
        ("SERVER", texts),
        ("ST", targets),
        ("NT", targets),
        ("LOCATION", locations),
        ("X-Other", texts),
    ]

    static func ssdpDatagram(using generator: inout SeededGenerator) -> Data {
        var lines: [String] = []
        if Int.random(in: 0..<5, using: &generator) > 0 {
            lines.append("LOCATION: " + locations.pick(using: &generator))
        }
        if Int.random(in: 0..<5, using: &generator) > 0 {
            lines.append(["ST: ", "ST: ", "ST: ", "NT: "].pick(using: &generator) + targets.pick(using: &generator))
        }
        for _ in 0..<Int.random(in: 0...8, using: &generator) {
            let header = headers.pick(using: &generator)
            let name = Bool.random(using: &generator) ? header.name : header.name.lowercased()
            lines.append(name + [": ", ":", " : "].pick(using: &generator) + header.values.pick(using: &generator))
        }
        lines.shuffle(using: &generator)
        let ending = ["\r\n", "\r\n", "\n"].pick(using: &generator)
        return Data(([startLines.pick(using: &generator)] + lines + ["", ""]).joined(separator: ending).utf8)
    }

    // MARK: - JSON

    static let jsonValues = jsonLiterals + ["\"" + String(repeating: "x", count: 300) + "\""]
    private static let jsonLiterals = [
        "null", "true", "false", "0", "-1", "2016", "1e999", #""""#, #"" ""#, #""tv""#, #""webOS""#, #""WEBOS""#,
        #""true""#, #""FALSE""#, #""Samsung SmartTV""#, #""[TV] Example""#, #""\u0000\u001b‮ x""#,
        #""uuid:c0ffee00-0000-4000-8000-000000000001""#, #""C0FFEE00-0000-4000-8000-000000000001::urn:x""#,
        #""02:00:00:12:34:56""#, #""02-00-00-12-34-56""#, #""zz:zz""#, #""15_HAWKM_UHD_2D""#, #""20_NIKEM_UHD""#,
        #""QE55J6200""#, #""9_""#, #""{\"remote_touchPad\":\"true\"}""#, #""{\"remote_touchPad\":1}""#,
        #""[[[[""#, "[]", "{}", "[1,2]", #"{"a":{}}"#, #""\ud800""#, #""日本""#,
        #""telemote-system-info""#, #""response""#, #""hello""#,
    ]
    private static let samsungFields = [
        "name", "modelName", "model", "id", "duid", "udn", "wifiMac", "TokenAuthSupport", "PowerState",
        "FrameTVSupport",
    ]
    private static let lgHelloFields = ["deviceOS", "deviceUUID", "deviceOSVersion", "deviceOSVersion"]

    /// A JSON object with the `fixed` members and a random value for most of `fields`, in any order.
    static func jsonObject(fixed: [String], fields: [String], using generator: inout SeededGenerator) -> String {
        var members = fixed
        for field in fields {
            guard Int.random(in: 0..<4, using: &generator) > 0 else { continue }
            members.append("\"\(field)\":" + jsonValues.pick(using: &generator))
        }
        members.shuffle(using: &generator)
        return "{" + members.joined(separator: ",") + "}"
    }

    static func samsungAnswer(using generator: inout SeededGenerator) -> Data {
        let device = jsonObject(fixed: [#""type":"Samsung SmartTV""#], fields: samsungFields, using: &generator)
        let isSupport = jsonValues.pick(using: &generator)
        return Data((#"{"device":"# + device + #","isSupport":"# + isSupport + "}").utf8)
    }

    static func lgHello(using generator: inout SeededGenerator) -> String {
        let payload = jsonObject(fixed: [#""deviceType":"tv""#], fields: lgHelloFields, using: &generator)
        return #"{"type":"hello","payload":"# + payload + "}"
    }

    static func lgSystemInfo(using generator: inout SeededGenerator) -> String {
        let payload = jsonObject(fixed: [], fields: ["modelName", "modelName"], using: &generator)
        return #"{"id":"telemote-system-info","type":"response","payload":"# + payload + "}"
    }

    /// Eight TV messages: binary junk, the seeds as they are, or mutated seeds.
    static func lgBatch(seeds: [Data], using generator: inout SeededGenerator) -> [WebSocketMessage] {
        var batch: [WebSocketMessage] = []
        for _ in 0..<8 {
            let seed = seeds.pick(using: &generator)
            switch Int.random(in: 0..<4, using: &generator) {
            case 0:
                batch.append(.binary(Mutator.randomBytes(maximumCount: 64, using: &generator)))
            case 1:
                batch.append(.text(String(bytes: seed, encoding: .utf8) ?? ""))
            default:
                let mutated = Mutator.mutate(seed, using: &generator)
                batch.append(.text(String(bytes: mutated, encoding: .utf8) ?? "{}"))
            }
        }
        return batch
    }

    // MARK: - Bonjour

    private static let serviceTypes =
        BonjourServiceType.all + [
            "_androidtvremote2._tcp.", "_SAMSUNGMSF._TCP", "_googlecast._tcp..", "_airplay._udp", "_http._tcp", "",
        ]
    private static let serviceNames = [
        "Living Room TV", "uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee", "687C3C28-B68E-4A1D-9E6B-53F30B319FEE", "",
        " ", "\u{0}\u{1B}[31m", "\u{202E}VT", "\u{30C6}\u{30EC}\u{30D3}", String(repeating: "n", count: 300),
    ]
    private static let txtKeys = ["bt", "se", "fn", "md", "id", "manufacturer", "model", "BT", "Fn", "x"]
    private static let txtValues = [
        "02:1A:2B:3C:4D:5E", "02-1a-2b-3c-4d-5e", "zz", "http://192.168.1.20:8001/api/v2/", "https://10.0.0.5/",
        "HTTP://169.254.3.4:8001/", "http://8.8.8.8/", "ftp://192.168.1.20/", "http://[fe80::1]/",
        "http://user@192.168.1.20/", "http://192.168.1.20:99999/", "Samsung", "LG Electronics", "Apple Inc.",
        "apple", "Roku", "", " ", "\u{0}\u{1B}", "\u{202E}TV", "c0ffee00-0000-4000-8000-000000000001",
        "uuid:C0FFEE00-0000-4000-8000-000000000001", String(repeating: "y", count: 400),
    ]

    static func bonjourService(using generator: inout SeededGenerator) -> BonjourService {
        var entries: [String: String] = [:]
        for _ in 0..<Int.random(in: 0...6, using: &generator) {
            entries[txtKeys.pick(using: &generator)] = txtValues.pick(using: &generator)
        }
        let name = serviceNames.pick(using: &generator)
        return BonjourService(name: name, type: serviceTypes.pick(using: &generator), txt: TXTRecord(entries))
    }

    // MARK: - Interfaces

    private static let interfaceNames = ["en0", "en1", "eth0", "wlan0", "enp3s0", "pdp_ip0", "utun2", "lo0", "EN0", ""]
    private static let privateNetworks: [UInt32] = [0xC0A8_0000, 0x0A00_0000, 0xAC10_0000, 0xA9FE_0000]

    static func networkInterface(using generator: inout SeededGenerator) -> NetworkInterface {
        let name = interfaceNames.pick(using: &generator)
        let address = ipv4Text(using: &generator)
        let netmask = netmaskText(using: &generator)
        let isUp = Int.random(in: 0..<4, using: &generator) > 0
        let isLoopback = Int.random(in: 0..<4, using: &generator) == 0
        return NetworkInterface(name: name, address: address, netmask: netmask, isUp: isUp, isLoopback: isLoopback)
    }

    /// Mostly private and link-local addresses, sometimes any address or no address at all.
    private static func ipv4Text(using generator: inout SeededGenerator) -> String {
        switch Int.random(in: 0..<4, using: &generator) {
        case 0:
            return IPv4Host(value: UInt32.random(in: 0...UInt32.max, using: &generator)).description
        case 1:
            return ["", "junk", "1.2.3", "256.1.1.1", "::1"].pick(using: &generator)
        default:
            let network = privateNetworks.pick(using: &generator)
            return IPv4Host(value: network | UInt32.random(in: 0...0xFFFF, using: &generator)).description
        }
    }

    /// Mostly prefix masks of any length, sometimes non-contiguous masks or no mask at all.
    private static func netmaskText(using generator: inout SeededGenerator) -> String {
        switch Int.random(in: 0..<4, using: &generator) {
        case 0:
            return IPv4Host(value: UInt32.random(in: 0...UInt32.max, using: &generator)).description
        case 1:
            return ["", "255.255.255", "junk"].pick(using: &generator)
        default:
            let prefixLength = Int.random(in: 0...32, using: &generator)
            let mask: UInt32 = prefixLength == 0 ? 0 : UInt32.max << (32 - prefixLength)
            return IPv4Host(value: mask).description
        }
    }
}
