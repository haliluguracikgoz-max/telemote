import Foundation

/// SSDP constants and the M-SEARCH requests discovery sends (UPnP Device Architecture 1.1 §1.3).
enum SSDP {
    static let multicastAddress = "239.255.255.250"
    static let port: UInt16 = 1900
    /// Larger datagrams are dropped unparsed.
    static let maximumDatagramBytes = 8192

    /// A search target: printable ASCII without spaces.
    struct SearchTarget: Hashable, Sendable, CustomStringConvertible {
        let rawValue: String

        init?(_ rawValue: String) {
            guard !rawValue.isEmpty, rawValue.utf8.count <= 256,
                rawValue.utf8.allSatisfy({ $0 > ASCIIByte.space && $0 < ASCIIByte.delete })
            else { return nil }
            self.rawValue = rawValue
        }

        private init(constant: String) {
            rawValue = constant
        }

        var description: String { rawValue }

        /// Roku External Control Protocol.
        static let rokuECP = SearchTarget(constant: "roku:ecp")
        /// LG webOS second screen (the SSAP service).
        static let lgSecondScreen = SearchTarget(constant: "urn:lge-com:service:webos-second-screen:1")
        /// Samsung Tizen remote control receiver.
        static let samsungRemoteControl = SearchTarget(constant: "urn:samsung.com:device:RemoteControlReceiver:1")
        /// DIAL: many smart TVs and streaming devices answer it.
        static let dial = SearchTarget(constant: "urn:dial-multiscreen-org:service:dial:1")

        /// What every search asks for, in this order.
        static let all: [SearchTarget] = [.rokuECP, .lgSecondScreen, .samsungRemoteControl, .dial]
    }

    /// Multicast search (needs the multicast entitlement on iOS). `MX` is required for multicast.
    static func multicastSearch(for target: SearchTarget, maximumWaitSeconds: Int = 2) -> Data {
        let wait = min(max(maximumWaitSeconds, 1), 5)
        let text =
            "M-SEARCH * HTTP/1.1\r\nHOST: \(multicastAddress):\(port)\r\nMAN: \"ssdp:discover\"\r\n"
            + "MX: \(wait)\r\nST: \(target.rawValue)\r\n\r\n"
        return Data(text.utf8)
    }

    /// Unicast search to one host (no entitlement needed): `HOST` is the target and there is no `MX`.
    /// Nil unless `host` is an IPv4 literal.
    static func unicastSearch(for target: SearchTarget, host: String) -> Data? {
        guard let address = IPv4Host(host) else { return nil }
        let text =
            "M-SEARCH * HTTP/1.1\r\nHOST: \(address):\(port)\r\nMAN: \"ssdp:discover\"\r\n"
            + "ST: \(target.rawValue)\r\n\r\n"
        return Data(text.utf8)
    }
}
