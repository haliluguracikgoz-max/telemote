import RemoteCore
import Transport

/// Wakes a sleeping TV for the session manager (spec §5.6) with transport's Wake-on-LAN sender:
/// the magic packet goes to the TV's last known address and to the directed broadcast of that
/// subnet (when the phone is on it), on every usual port, a few rounds over (Wi-Fi drops single
/// datagrams). The app's sender may broadcast because the app holds the multicast entitlement, so
/// a TV whose address changed while it slept still wakes on the same subnet.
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
