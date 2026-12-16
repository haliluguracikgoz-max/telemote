package app.telemote.platform

import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVWaker
import app.telemote.transport.DatagramSending
import app.telemote.transport.WakeOnLanSender

/**
 * Wakes a sleeping TV for the session manager (spec §5.6) with transport's Wake-on-LAN sender: the
 * magic packet goes to the TV's last known address on every usual port, and to its subnet's
 * broadcast address when [datagrams] allows it, a few rounds over (Wi-Fi drops single datagrams). A
 * port of the iOS `WakeOnLANWaker`.
 */
class WakeOnLanWaker(datagrams: DatagramSending, rounds: Int = 3) : TVWaker {
    private val sender = WakeOnLanSender(datagrams, rounds = rounds)

    /**
     * Throws [TVError.Unsupported] when the TV has no known MAC address or host, and the first send
     * error when not a single packet went out.
     */
    override suspend fun wake(device: TVDevice) {
        val mac = device.macAddress ?: throw TVError.Unsupported
        if (device.host.isEmpty()) throw TVError.Unsupported
        sender.wake(mac, lastKnownIp = device.host)
    }
}
