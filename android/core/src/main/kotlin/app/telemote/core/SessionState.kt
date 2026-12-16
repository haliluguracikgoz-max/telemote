package app.telemote.core

/**
 * Sends a wake-up signal to a sleeping TV. The app implements it with the transport's Wake-on-LAN
 * magic packets (unicast to the last known address, directed broadcast where allowed).
 */
interface TVWaker {
    /** Sends the signal and returns; the TV may need several seconds before it answers. */
    suspend fun wake(device: TVDevice)
}

/** What the UI shows for the active TV. */
data class SessionState(
    /** The active TV; null when none is selected. */
    val device: TVDevice? = null,
    /**
     * The controller snapshot as the session sees it. [ControllerState.connection] says reconnecting
     * or asleep while the session works on it; meanwhile the capabilities and keys stay those of the
     * last connection, so the remote layout does not jump.
     */
    val controller: ControllerState = ControllerState(),
) {
    val connection: ConnectionState get() = controller.connection

    val isConnected: Boolean get() = controller.connection == ConnectionState.Connected

    /**
     * The session stopped because the TV refused the stored pairing, or there is none
     * ([TVError.needsPairing]): the one state that offers "Pair again" (#21). The session never
     * deletes stored secrets.
     */
    val needsPairing: Boolean
        get() = (controller.connection as? ConnectionState.Failed)?.error?.needsPairing == true

    companion object {
        /** No TV selected. */
        val IDLE: SessionState = SessionState()
    }
}

/**
 * The TV refused the stored pairing ([TVError.Unauthorized], [TVError.PairingRejected]), or there is
 * none ([TVError.PairingRequired]): only pairing again helps, so these are the errors that offer "Pair
 * again" (#21). A command sent while the session is stopped on one fails with it.
 */
val TVError.needsPairing: Boolean
    get() = this == TVError.Unauthorized || this == TVError.PairingRequired || this == TVError.PairingRejected

/** What a power command asks for. */
internal enum class PowerIntent { On, Off, Toggle }

/**
 * Power commands go through the session manager: power on wakes a sleeping TV, and power off tells
 * it not to reconnect when the TV goes away.
 */
internal val Command.powerIntent: PowerIntent?
    get() = when (this) {
        Command.PowerOn -> PowerIntent.On
        Command.PowerOff -> PowerIntent.Off
        is Command.Key -> if (action == KeyAction.Up) {
            null
        } else {
            when (key) {
                RemoteKey.PowerOn -> PowerIntent.On
                RemoteKey.PowerOff -> PowerIntent.Off
                RemoteKey.Power -> PowerIntent.Toggle
                else -> null
            }
        }
        else -> null
    }

/** Same protocol, host and port: an existing controller can keep serving it. */
internal fun TVDevice.hasSameEndpoint(other: TVDevice): Boolean =
    tvProtocol == other.tvProtocol && host == other.host && port == other.port
