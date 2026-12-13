import Foundation
import RemoteCore

/// Time limits of the transport layer.
public enum TransportTiming {
    /// The longest a WebSocket or stream send waits for the network stack to take its data, far
    /// above a send on a LAN (milliseconds). A send still waiting means the peer stopped reading:
    /// the connection ends with `TransportError.timedOut`, and so does the send.
    public static let sendTimeout: Duration = .seconds(5)
}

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
