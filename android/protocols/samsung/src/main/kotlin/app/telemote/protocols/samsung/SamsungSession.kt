package app.telemote.protocols.samsung

import app.telemote.core.RemoteKey
import app.telemote.transport.WebSocketConnection

/**
 * One open remote-control channel and what the TV said on it. A new socket gets a new [generation],
 * so late messages from an old socket are recognised and dropped. Read and changed only on the
 * controller's serial dispatcher.
 */
internal class SamsungSession(
    val generation: Int,
    val connection: WebSocketConnection,
    val channel: SamsungChannel,
    var info: SamsungDeviceInfo,
) {
    /** The handshake until `ms.channel.connect`; null once connected. */
    var handshake: SamsungHandshake? = SamsungHandshake()

    /** The TV accepts pointer messages (`ms.remote.touchEnable` until `ms.remote.touchDisable`). */
    var isTouchEnabled: Boolean = false

    /** The TV shows its keyboard (`ms.remote.imeStart` until `ms.remote.imeEnd`). */
    var isTextFocused: Boolean = false

    /** The focused field's text, as the TV reported it or as we last sent it. */
    var text: String = ""

    /** `custom.remote.textReceived` went out in this keyboard session. */
    var announcedText: Boolean = false

    /** The key held down with Press, until its Release. */
    var heldKey: RemoteKey? = null

    /** We switched the TV off, so the coming drop is expected. */
    var expectsPowerOff: Boolean = false

    val isConnected: Boolean get() = handshake == null
}
