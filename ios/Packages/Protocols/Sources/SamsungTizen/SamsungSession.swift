import RemoteCore
import Transport

/// One open remote-control channel and what the TV said on it. A new socket gets a new
/// `generation`, so late messages from an old socket are recognised and dropped.
struct SamsungSession: Sendable {
    enum Phase: Sendable {
        case handshaking(SamsungHandshake)
        case connected
    }

    let generation: Int
    let connection: any WebSocketConnection
    let channel: SamsungChannel
    var info: SamsungDeviceInfo
    var phase: Phase = .handshaking(SamsungHandshake())
    /// The TV accepts pointer messages (`ms.remote.touchEnable` until `ms.remote.touchDisable`).
    var isTouchEnabled = false
    /// The TV shows its keyboard (`ms.remote.imeStart` until `ms.remote.imeEnd`).
    var isTextFocused = false
    /// The focused field's text, as the TV reported it or as we last sent it.
    var text = ""
    /// `custom.remote.textReceived` went out in this keyboard session.
    var announcedText = false
    /// The key held down with Press, until its Release.
    var heldKey: RemoteKey?
    /// We switched the TV off, so the coming drop is expected.
    var expectsPowerOff = false

    var isConnected: Bool {
        if case .connected = phase {
            return true
        }
        return false
    }
}
