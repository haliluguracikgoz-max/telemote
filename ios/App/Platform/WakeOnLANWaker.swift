import RemoteCore
import Transport

/// Wakes a sleeping TV for the session manager (spec §5.6) with transport's Wake-on-LAN sender:
/// the magic packet goes to the TV's last known address on every usual port, a few rounds over
/// (Wi-Fi drops single datagrams). Directed broadcast needs the multicast entitlement, which the
/// app does not have, so a TV whose address changed while it slept stays asleep.
struct WakeOnLANWaker: TVWaker {
    let sender: WakeOnLANSender

    init(datagrams: any DatagramSending, rounds: Int = 3) {
        sender = WakeOnLANSender(datagrams: datagrams, rounds: rounds)
    }

    /// Throws `TVError.unsupported` when the TV has no known MAC address or host, and the first
    /// send error when not a single packet went out.
    func wake(_ device: TVDevice) async throws {
        guard let mac = device.macAddress, !device.host.isEmpty else { throw TVError.unsupported }
        try await sender.wake(mac, lastKnownIP: device.host)
    }
}
