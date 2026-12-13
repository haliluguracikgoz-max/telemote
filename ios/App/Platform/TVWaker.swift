import Foundation
import RemoteCore
import Transport

/// Wakes a sleeping TV with Wake-on-LAN (spec §5.6). Broadcasting needs the iOS multicast
/// entitlement, so the magic packet goes unicast to the TV's last known address, on every usual
/// Wake-on-LAN port, a few times over (Wi-Fi drops single datagrams). A sleeping TV's network
/// card keeps answering for its MAC address while the access point still knows where it is.
struct TVWaker: Sendable {
    let datagrams: any DatagramSending
    /// How many times each packet is sent.
    var rounds = 3

    /// Sends the magic packets. Returns false when the TV has no known MAC address or host (the
    /// UI then offers no "Wake TV"); throws only when not a single packet could be sent.
    @discardableResult
    func wake(_ device: TVDevice) async throws -> Bool {
        guard let mac = device.macAddress, !device.host.isEmpty else { return false }
        let packet = WakeOnLAN.magicPacket(for: mac)
        var sent = 0
        var lastError: (any Error)?
        for _ in 0..<max(rounds, 1) {
            for port in WakeOnLAN.ports {
                do {
                    try await datagrams.send(packet, to: device.host, port: port)
                    sent += 1
                } catch {
                    lastError = error
                }
            }
        }
        if sent == 0, let lastError {
            throw lastError
        }
        return true
    }
}
