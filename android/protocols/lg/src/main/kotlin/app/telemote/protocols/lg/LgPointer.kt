// Ported from ios/Packages/Protocols/Sources/LGWebOS/LGPointer.swift.
package app.telemote.protocols.lg

import app.telemote.core.Command
import app.telemote.core.RemoteKey
import app.telemote.protocols.support.EndpointUrl
import java.net.URI
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.truncate

/** One message on the pointer input socket (docs/protocols/lg.md section 9.2). */
internal sealed interface LgPointerMessage {
    data class Button(val name: String) : LgPointerMessage

    data class Move(val dx: Int, val dy: Int, val drag: Boolean) : LgPointerMessage

    data object Click : LgPointerMessage

    data class Scroll(val dx: Int, val dy: Int) : LgPointerMessage

    /** `key:value` lines ended by an empty line. */
    val text: String
        get() = when (this) {
            is Button -> "type:button\nname:$name\n\n"
            is Move -> "type:move\ndx:$dx\ndy:$dy\ndown:${if (drag) 1 else 0}\n\n"
            Click -> "type:click\n\n"
            is Scroll -> "type:scroll\ndx:$dx\ndy:$dy\n\n"
        }
}

/**
 * Carries the fractions of pointer moves: the TV gets whole pixels, the rest waits for the next move
 * (docs/protocols/lg.md section 9.2). Not thread-safe: the controller owns it.
 */
internal class LgPointerRemainder {
    private var pendingX = 0.0
    private var pendingY = 0.0

    /**
     * Adds a move (non-finite values count as 0, others are capped at
     * [Command.Limits.MAXIMUM_POINTER_DELTA]) and returns the whole pixels to send now.
     */
    fun add(dx: Double, dy: Double): Pair<Int, Int> {
        pendingX += capped(dx)
        pendingY += capped(dy)
        val wholeX = truncate(pendingX)
        val wholeY = truncate(pendingY)
        pendingX -= wholeX
        pendingY -= wholeY
        return Pair(wholeX.toInt(), wholeY.toInt())
    }

    companion object {
        /** A finite value within [Command.Limits.MAXIMUM_POINTER_DELTA]; 0 for NaN and infinities. */
        fun capped(value: Double): Double {
            if (!value.isFinite()) return 0.0
            val limit = Command.Limits.MAXIMUM_POINTER_DELTA
            return min(max(value, -limit), limit)
        }
    }
}

/** Where the main socket is: the scheme and port the TV answered on. */
internal data class LgEndpoint(val usesTls: Boolean, val port: Int)

/** The pointer input socket's address (docs/protocols/lg.md section 9.1). */
internal object LgPointerSocket {
    /**
     * The URL to open for the `socketPath` the TV reported, or null when it must not be followed:
     * only `ws` or `wss`, only the TV's own address, only a `/resources/<token>/netinput.pointer.sock`
     * path and nothing else in the URL. A `ws` path while the main socket uses TLS is opened as
     * `wss` on the main socket's port.
     */
    fun url(socketPath: String, tvHost: String, main: LgEndpoint): URI? {
        if (LgText.utf8Length(socketPath) > 512) return null
        val uri = LgHost.parseUri(socketPath) ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "ws" && scheme != "wss") return null
        val host = uri.host ?: return null
        if (!LgHost.isSame(host, tvHost)) return null
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
        val path = uri.path ?: return null
        if (!isValidPath(path)) return null
        if (scheme == "ws" && main.usesTls) {
            return EndpointUrl.make(scheme = "wss", host = tvHost, port = main.port, path = path)
        }
        val port = if (uri.port >= 0) uri.port else main.port
        return EndpointUrl.make(scheme = scheme, host = tvHost, port = port, path = path)
    }

    /** `/resources/<letters and digits>/netinput.pointer.sock`. */
    fun isValidPath(path: String): Boolean {
        val parts = path.split('/')
        if (parts.size != 4 || parts[0].isNotEmpty() || parts[1] != "resources" || parts[3] != "netinput.pointer.sock") {
            return false
        }
        val token = parts[2]
        return token.length in 1..128 && token.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }
    }
}

/** How the controller sends a remote key (docs/protocols/lg.md sections 7 and 9.3). */
internal sealed interface LgKeyRoute {
    /** A button on the pointer socket. */
    data class Button(val name: String) : LgKeyRoute

    /** An SSAP request without arguments. */
    data class Request(val uri: String) : LgKeyRoute

    /** `audio/setMute` with the opposite of the reported state. */
    data object ToggleMute : LgKeyRoute

    data object PowerOff : LgKeyRoute

    data object PowerOn : LgKeyRoute
}

/** An SSAP request for a key when the pointer socket is not available, and the service it needs. */
internal data class LgRequestFallback(val uri: String, val service: String)

/** Remote keys on LG TVs. */
internal object LgKeyMap {
    /**
     * The first `deviceOSReleaseVersion` major with `INPUT_HUB`, the TV's own input picker (Home
     * Dashboard, later Home Hub): seen working on releases 10.3 and 11.2. No source shows it on an
     * older release, and the pointer socket reports no error for an unknown button, so older TVs get
     * no Input key until a report shows it there (docs/protocols/lg.md section 9.3).
     */
    const val INPUT_HUB_RELEASE_MAJOR: Int = 10

    /**
     * The route for [key]: volume through SSAP (the reply feeds the volume subscription), most keys
     * as pointer-socket buttons, a few SSAP requests when there is no pointer socket. Null when the
     * TV offers no way to send the key. [releaseMajor] is the TV's [LgHelloInfo.releaseMajor].
     */
    fun route(key: RemoteKey, pointer: Boolean, services: Set<String>, releaseMajor: Int? = null): LgKeyRoute? {
        when (key) {
            RemoteKey.VolumeUp -> return LgKeyRoute.Request(LgUri.VOLUME_UP)
            RemoteKey.VolumeDown -> return LgKeyRoute.Request(LgUri.VOLUME_DOWN)
            RemoteKey.Mute -> return LgKeyRoute.ToggleMute
            RemoteKey.Power, RemoteKey.PowerOff -> return LgKeyRoute.PowerOff
            RemoteKey.PowerOn -> return LgKeyRoute.PowerOn
            else -> Unit
        }
        val name = buttonName(key)
        if (pointer && name != null && hasButton(key, releaseMajor)) {
            return LgKeyRoute.Button(name)
        }
        val fallback = requestFallback(key) ?: return null
        return if (fallback.service in services) LgKeyRoute.Request(fallback.uri) else null
    }

    /** Whether the TV's firmware has the pointer button for [key]. An unknown release has no `INPUT_HUB`. */
    fun hasButton(key: RemoteKey, releaseMajor: Int?): Boolean =
        key != RemoteKey.Input || (releaseMajor ?: 0) >= INPUT_HUB_RELEASE_MAJOR

    /**
     * Button names verified across aiowebostv, lgtv2, bscpylgtv and Connect SDK (section 9.3).
     * `POWER` is left out: what it does on the pointer socket is unverified, `system/turnOff` is
     * used instead.
     */
    fun buttonName(key: RemoteKey): String? = when (key) {
        RemoteKey.Up -> "UP"
        RemoteKey.Down -> "DOWN"
        RemoteKey.Left -> "LEFT"
        RemoteKey.Right -> "RIGHT"
        RemoteKey.Select -> "ENTER"
        RemoteKey.Back -> "BACK"
        RemoteKey.Home -> "HOME"
        RemoteKey.Menu, RemoteKey.Settings -> "MENU"
        RemoteKey.Exit -> "EXIT"
        RemoteKey.Info -> "INFO"
        RemoteKey.Guide -> "GUIDE"
        RemoteKey.ChannelUp -> "CHANNELUP"
        RemoteKey.ChannelDown -> "CHANNELDOWN"
        RemoteKey.Play -> "PLAY"
        RemoteKey.Pause -> "PAUSE"
        RemoteKey.Stop -> "STOP"
        RemoteKey.Rewind -> "REWIND"
        RemoteKey.FastForward -> "FASTFORWARD"
        RemoteKey.Record -> "RECORD"
        RemoteKey.Red -> "RED"
        RemoteKey.Green -> "GREEN"
        RemoteKey.Yellow -> "YELLOW"
        RemoteKey.Blue -> "BLUE"
        RemoteKey.Captions -> "CC"
        RemoteKey.Input -> "INPUT_HUB"
        RemoteKey.Digit0 -> "0"
        RemoteKey.Digit1 -> "1"
        RemoteKey.Digit2 -> "2"
        RemoteKey.Digit3 -> "3"
        RemoteKey.Digit4 -> "4"
        RemoteKey.Digit5 -> "5"
        RemoteKey.Digit6 -> "6"
        RemoteKey.Digit7 -> "7"
        RemoteKey.Digit8 -> "8"
        RemoteKey.Digit9 -> "9"
        else -> null
    }

    /** SSAP requests for keys when the pointer socket is not available, with the service each needs. */
    fun requestFallback(key: RemoteKey): LgRequestFallback? = when (key) {
        RemoteKey.ChannelUp -> LgRequestFallback(LgUri.CHANNEL_UP, "tv")
        RemoteKey.ChannelDown -> LgRequestFallback(LgUri.CHANNEL_DOWN, "tv")
        RemoteKey.Play -> LgRequestFallback(LgUri.MEDIA_PLAY, "media.controls")
        RemoteKey.Pause -> LgRequestFallback(LgUri.MEDIA_PAUSE, "media.controls")
        RemoteKey.Stop -> LgRequestFallback(LgUri.MEDIA_STOP, "media.controls")
        RemoteKey.Rewind -> LgRequestFallback(LgUri.MEDIA_REWIND, "media.controls")
        RemoteKey.FastForward -> LgRequestFallback(LgUri.MEDIA_FAST_FORWARD, "media.controls")
        else -> null
    }
}
