package app.telemote.protocols.samsung

import app.telemote.protocols.support.EndpointUrl
import app.telemote.protocols.support.JsonValue
import app.telemote.protocols.support.jsonObject
import java.net.URI
import java.net.URISyntaxException
import java.util.Base64

/**
 * How `ed.apps.launch` starts an app: web apps (`app_type` 2) with `DEEP_LINK`, native ones
 * (`app_type` 4) with `NATIVE_LAUNCH`.
 */
internal enum class SamsungLaunchType(val wireName: String) {
    DeepLink("DEEP_LINK"),
    NativeLaunch("NATIVE_LAUNCH"),
}

/** The `Cmd` of a key message: a press-and-release, or the two ends of a hold. */
internal enum class SamsungKeyCommand(val wireName: String) {
    Click("Click"),
    Press("Press"),
    Release("Release"),
}

/**
 * Encoders for app -> TV messages and the endpoint URLs (docs/protocols/samsung.md §3, §4.1, §4.4).
 * Pure functions, checked against `shared/protocol-fixtures/samsung`. Every message is one text
 * frame with sorted keys.
 */
internal object SamsungMessages {
    const val CHANNEL_PATH: String = "/api/v2/channels/samsung.remote.control"
    const val PLAIN_PORT: Int = 8_001
    const val SECURE_PORT: Int = 8_002

    private const val HEX_DIGITS = "0123456789ABCDEF"

    // region Messages

    fun key(code: String, command: SamsungKeyCommand): String = frame(
        "ms.remote.control",
        jsonObject {
            put("Cmd", command.wireName)
            put("DataOfCmd", code)
            put("Option", "false")
            put("TypeOfRemote", "SendRemoteKey")
        },
    )

    /** Sent once per keyboard session before the first text ("some TVs require this"). */
    fun textReceived(): String = frame(
        "ms.channel.emit",
        jsonObject {
            put("event", "custom.remote.textReceived")
            put("to", "broadcast")
        },
    )

    /** Replaces the whole content of the TV's focused field with [text]. */
    fun inputString(text: String): String = frame(
        "ms.remote.control",
        jsonObject {
            put("Cmd", base64(text))
            put("DataOfCmd", "base64")
            put("TypeOfRemote", "SendInputString")
        },
    )

    fun inputEnd(): String = frame("ms.remote.control", jsonObject { put("TypeOfRemote", "SendInputEnd") })

    /** A relative pointer move in TV pixels (only while the TV reports `ms.remote.touchEnable`). */
    fun pointerMove(dx: Int, dy: Int): String = frame(
        "ms.remote.control",
        jsonObject {
            put("Cmd", "Move")
            putObject("Position") {
                put("Time", "0")
                put("x", dx)
                put("y", dy)
            }
            put("TypeOfRemote", "ProcessMouseDevice")
        },
    )

    fun pointerClick(): String = frame(
        "ms.remote.control",
        jsonObject {
            put("Cmd", "LeftClick")
            put("TypeOfRemote", "ProcessMouseDevice")
        },
    )

    fun installedAppsRequest(): String = frame(
        "ms.channel.emit",
        jsonObject {
            put("event", "ed.installedApp.get")
            put("to", "host")
        },
    )

    fun launch(appId: String, type: SamsungLaunchType, metaTag: String): String = frame(
        "ms.channel.emit",
        jsonObject {
            putObject("data") {
                put("action_type", type.wireName)
                put("appId", appId)
                put("metaTag", metaTag)
            }
            put("event", "ed.apps.launch")
            put("to", "host")
        },
    )

    /** Standard base64 (padded) of the UTF-8 bytes of [text]. */
    fun base64(text: String): String = Base64.getEncoder().encodeToString(SamsungText.utf8(text))

    private fun frame(method: String, params: JsonValue): String = jsonObject {
        put("method", method)
        put("params", params)
    }.jsonString()

    // endregion

    // region URLs

    /**
     * `wss://<host>:8002/...?name=<base64>&token=<token>` or `ws://<host>:8001/...?name=<base64>`.
     * The token goes only to port 8002. Query values are percent-encoded (RFC 3986 unreserved
     * characters stay), so `=` in the base64 name becomes `%3D`.
     */
    fun channelUrl(host: String, secure: Boolean, clientName: String, token: String?): URI? {
        val base = EndpointUrl.make(
            scheme = if (secure) "wss" else "ws",
            host = host,
            port = if (secure) SECURE_PORT else PLAIN_PORT,
            path = CHANNEL_PATH,
        ) ?: return null
        val query = StringBuilder("name=").append(percentEncoded(base64(clientName)))
        if (secure && token != null) {
            query.append("&token=").append(percentEncoded(token))
        }
        return try {
            URI("$base?$query")
        } catch (_: URISyntaxException) {
            null
        }
    }

    /** `http://<host>:8001/api/v2/`. */
    fun deviceInfoUrl(host: String): URI? =
        EndpointUrl.make(scheme = "http", host = host, port = PLAIN_PORT, path = "/api/v2/")

    /** [value] with every UTF-8 byte except the RFC 3986 unreserved characters percent-encoded. */
    fun percentEncoded(value: String): String {
        val result = StringBuilder()
        for (byte in SamsungText.utf8(value)) {
            val unsigned = byte.toInt() and 0xFF
            if (isUnreserved(unsigned)) {
                result.append(unsigned.toChar())
            } else {
                result.append('%').append(HEX_DIGITS[unsigned ushr 4]).append(HEX_DIGITS[unsigned and 0x0F])
            }
        }
        return result.toString()
    }

    private fun isUnreserved(byte: Int): Boolean =
        byte in 'A'.code..'Z'.code || byte in 'a'.code..'z'.code || byte in '0'.code..'9'.code ||
            byte == '-'.code || byte == '.'.code || byte == '_'.code || byte == '~'.code

    // endregion
}
