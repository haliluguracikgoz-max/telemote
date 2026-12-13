import Foundation
import RemoteCore

/// The start line and headers of an SSDP datagram (HTTP over UDP), checked defensively: at most
/// `SSDP.maximumDatagramBytes`, valid UTF-8, no control characters other than tab, CR and LF.
struct SSDPMessage: Hashable, Sendable {
    enum Kind: Hashable, Sendable {
        case response(status: Int)
        case notify
        case search
    }

    static let maximumHeaderLines = 64

    let kind: Kind
    /// Values by lower-cased header name; for a repeated header the first value wins.
    let headers: [String: String]

    init?(_ datagram: Data) {
        guard !datagram.isEmpty, datagram.count <= SSDP.maximumDatagramBytes,
            datagram.allSatisfy(ASCIIByte.isTextByte), String(validating: datagram, as: UTF8.self) != nil
        else { return nil }
        let lines = Self.lines(of: datagram)
        guard let startLine = lines.first, let kind = Self.parseKind(of: startLine),
            lines.count - 1 <= Self.maximumHeaderLines
        else { return nil }
        self.kind = kind
        self.headers = Self.parseHeaders(from: lines.dropFirst())
    }

    /// The lines before the first empty one; CR LF and bare LF both end a line.
    private static func lines(of datagram: Data) -> [String] {
        var lines: [String] = []
        for rawLine in datagram.split(separator: ASCIIByte.lineFeed, omittingEmptySubsequences: false) {
            let line = rawLine.last == ASCIIByte.carriageReturn ? rawLine.dropLast() : rawLine
            guard !line.isEmpty, let text = String(validating: line, as: UTF8.self) else { break }
            lines.append(text)
        }
        return lines
    }

    private static func parseKind(of startLine: String) -> Kind? {
        let parts = startLine.split(separator: " ", maxSplits: 2)
        guard parts.count >= 2 else { return nil }
        if parts[0].uppercased().hasPrefix("HTTP/1.") {
            guard parts[1].count == 3, let status = Int(parts[1]), (100...599).contains(status) else { return nil }
            return .response(status: status)
        }
        guard parts.count == 3, parts[1] == "*", parts[2].uppercased().hasPrefix("HTTP/1.") else { return nil }
        switch parts[0].uppercased() {
        case "NOTIFY":
            return .notify
        case "M-SEARCH":
            return .search
        default:
            return nil
        }
    }

    private static func parseHeaders(from lines: ArraySlice<String>) -> [String: String] {
        var headers: [String: String] = [:]
        for line in lines {
            guard let colon = line.firstIndex(of: ":") else { continue }
            let name = line[..<colon].trimmingCharacters(in: .whitespaces).lowercased()
            guard !name.isEmpty, headers[name] == nil else { continue }
            headers[name] = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
        }
        return headers
    }
}

/// A search answer or `ssdp:alive` announcement from a device on the local network. Its LOCATION is
/// always an `http` URL on the sender's own private IPv4 address.
struct SSDPAdvertisement: Hashable, Sendable {
    enum Kind: Hashable, Sendable {
        case searchResponse
        case aliveNotification
    }

    /// Roku's `WAKEUP` header: Wake-on-LAN details.
    struct Wakeup: Hashable, Sendable {
        var macAddress: MACAddress?
        var timeoutSeconds: Int?
    }

    var kind: Kind
    /// ST of a search response, NT of an announcement.
    var target: String
    var uniqueServiceName: String?
    var location: URL
    var host: String
    var port: Int
    var server: String?
    var maxAgeSeconds: Int?
    var wakeup: Wakeup?
    /// The TV name in LG's `DLNADeviceName.lge.com` header, URL-decoded.
    var lgDeviceName: String?

    /// The device UUID from the USN (`uuid:<uuid>::<type>`), lower-cased.
    var deviceUUID: String? {
        HardwareID.uuidValue(uniqueServiceName)
    }

    /// The serial number from a Roku USN (`uuid:roku:ecp:<serial>`).
    var rokuSerial: String? {
        guard let usn = uniqueServiceName, usn.lowercased().hasPrefix(Self.rokuUSNPrefix) else { return nil }
        let serial = usn.dropFirst(Self.rokuUSNPrefix.count)
        guard (1...32).contains(serial.count), serial.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber) })
        else { return nil }
        return String(serial)
    }

    private static let rokuUSNPrefix = "uuid:roku:ecp:"
}

enum SSDPParser {
    /// A `200 OK` search response from `sender`; nil for anything else or an invalid answer.
    static func searchResponse(_ datagram: Data, from sender: String) -> SSDPAdvertisement? {
        guard let message = SSDPMessage(datagram), message.kind == .response(status: 200),
            let target = message.headers["st"], !target.isEmpty
        else { return nil }
        return advertisement(message, kind: .searchResponse, target: target, sender: sender)
    }

    /// A `NOTIFY` with `NTS: ssdp:alive` from `sender`; nil for anything else.
    static func aliveNotification(_ datagram: Data, from sender: String) -> SSDPAdvertisement? {
        guard let message = SSDPMessage(datagram), message.kind == .notify,
            message.headers["nts"]?.lowercased() == "ssdp:alive",
            let target = message.headers["nt"], !target.isEmpty
        else { return nil }
        return advertisement(message, kind: .aliveNotification, target: target, sender: sender)
    }

    /// Either kind of advertisement.
    static func advertisement(_ datagram: Data, from sender: String) -> SSDPAdvertisement? {
        searchResponse(datagram, from: sender) ?? aliveNotification(datagram, from: sender)
    }

    private static func advertisement(
        _ message: SSDPMessage,
        kind: SSDPAdvertisement.Kind,
        target: String,
        sender: String
    ) -> SSDPAdvertisement? {
        guard let locationText = message.headers["location"],
            let location = LocalHTTPLocation(locationText, sender: sender)
        else { return nil }
        let headers = message.headers
        return SSDPAdvertisement(
            kind: kind,
            target: target,
            uniqueServiceName: headers["usn"],
            location: location.url,
            host: location.host,
            port: location.port,
            server: DisplayText.clean(headers["server"], maximumLength: 200),
            maxAgeSeconds: headers["cache-control"].flatMap { maxAge(fromCacheControl: $0) },
            wakeup: headers["wakeup"].flatMap { wakeup(from: $0) },
            lgDeviceName: headers["dlnadevicename.lge.com"].flatMap { DisplayText.clean($0.removingPercentEncoding) }
        )
    }

    /// `max-age=1800`, or Samsung's `max-age:1800`, among other directives.
    static func maxAge(fromCacheControl value: String) -> Int? {
        let lowered = value.lowercased()
        guard let range = lowered.range(of: "max-age") else { return nil }
        var rest = lowered[range.upperBound...].drop(while: { $0 == " " })
        guard let separator = rest.first, separator == "=" || separator == ":" else { return nil }
        rest = rest.dropFirst().drop(while: { $0 == " " })
        let digits = rest.prefix(while: { $0.isASCII && $0.isNumber })
        guard (1...7).contains(digits.count) else { return nil }
        return Int(digits)
    }

    /// `MAC=02-1a-2b-3c-4d-5e;Timeout=10`. An invalid MAC address or timeout is left out.
    static func wakeup(from value: String) -> SSDPAdvertisement.Wakeup? {
        var mac: MACAddress?
        var timeout: Int?
        for field in value.split(separator: ";") {
            let parts = field.split(separator: "=", maxSplits: 1)
            guard parts.count == 2 else { continue }
            let key = parts[0].trimmingCharacters(in: .whitespaces).lowercased()
            let text = parts[1].trimmingCharacters(in: .whitespaces)
            if key == "mac", mac == nil {
                mac = MACAddress(text)
            } else if key == "timeout", timeout == nil, let seconds = Int(text), (1...3600).contains(seconds) {
                timeout = seconds
            }
        }
        guard mac != nil || timeout != nil else { return nil }
        return SSDPAdvertisement.Wakeup(macAddress: mac, timeoutSeconds: timeout)
    }
}

/// An `http` URL whose host is a private IPv4 address equal to the sender's (an SSDP answer may
/// only point at the device that sent it), without user information.
struct LocalHTTPLocation: Hashable, Sendable {
    let url: URL
    let host: String
    let port: Int

    init?(_ text: String, sender: String) {
        guard text.utf8.count <= 512, let components = URLComponents(string: text),
            components.scheme?.lowercased() == "http", components.user == nil, components.password == nil,
            let hostText = components.host,
            let address = IPv4Host(hostText), address.isLocalNetwork, IPv4Host(sender) == address,
            let url = components.url
        else { return nil }
        let port = components.port ?? 80
        guard (1...65_535).contains(port) else { return nil }
        self.url = url
        self.host = address.description
        self.port = port
    }
}
