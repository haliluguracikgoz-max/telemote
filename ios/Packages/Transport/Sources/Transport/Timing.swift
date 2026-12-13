import Foundation
import RemoteCore

/// Wake-on-LAN magic packets.
public enum WakeOnLAN {
    /// The usual discard port; some TVs listen on 7 instead.
    public static let ports: [UInt16] = [9, 7]

    /// Six 0xFF bytes followed by the MAC address sixteen times (102 bytes).
    public static func magicPacket(for mac: MACAddress) -> Data {
        var packet = Data(repeating: 0xFF, count: 6)
        for _ in 0..<16 {
            packet.append(contentsOf: mac.bytes)
        }
        return packet
    }
}
