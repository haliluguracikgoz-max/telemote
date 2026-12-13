import Foundation
import RemoteCore

/// Wake-on-LAN for Samsung TVs (docs/protocols/samsung.md §6, `wol-magic-packet.json`): the magic
/// packet (`WakeOnLAN.magicPacket`) to UDP port 9, three times 100 ms apart. `WakeOnLANSender`
/// also tries port 7 and the directed broadcast.
enum SamsungWakeOnLAN {
    static let repeatCount = 3
    static let interval: Duration = .milliseconds(100)

    /// Parses `aa:bb:cc:dd:ee:ff`, `aa-bb-cc-dd-ee-ff` or `aabbccddeeff` (one kind of separator, any
    /// case, surrounding whitespace ignored). All-zero and broadcast addresses are rejected.
    static func parseMAC(_ text: String) -> MACAddress? {
        let bytes = Array(text.trimmingCharacters(in: .whitespacesAndNewlines).utf8)
        let separator: UInt8?
        switch bytes.count {
        case 12:
            separator = nil
        case 17:
            guard bytes[2] == UInt8(ascii: ":") || bytes[2] == UInt8(ascii: "-") else { return nil }
            separator = bytes[2]
        default:
            return nil
        }
        let step = separator == nil ? 2 : 3
        var octets: [UInt8] = []
        for index in 0..<6 {
            let start = index * step
            if let separator, index > 0, bytes[start - 1] != separator {
                return nil
            }
            guard let high = hexValue(bytes[start]), let low = hexValue(bytes[start + 1]) else { return nil }
            octets.append(high << 4 | low)
        }
        if octets.allSatisfy({ $0 == 0x00 }) || octets.allSatisfy({ $0 == 0xFF }) {
            return nil
        }
        return MACAddress(bytes: octets)
    }

    private static func hexValue(_ byte: UInt8) -> UInt8? {
        switch byte {
        case UInt8(ascii: "0")...UInt8(ascii: "9"):
            byte - UInt8(ascii: "0")
        case UInt8(ascii: "a")...UInt8(ascii: "f"):
            byte - UInt8(ascii: "a") + 10
        case UInt8(ascii: "A")...UInt8(ascii: "F"):
            byte - UInt8(ascii: "A") + 10
        default:
            nil
        }
    }
}
