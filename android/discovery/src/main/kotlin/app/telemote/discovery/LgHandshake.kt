// Ported from ios/Packages/Discovery/Sources/Discovery/Brands/LGHandshake.swift.
package app.telemote.discovery

/**
 * The part of LG's SSAP handshake that identifies a webOS TV without pairing
 * (docs/protocols/lg.md §3): `hello` (the payload object is mandatory) and, before registration, an
 * optional `getSystemInfo` for the model name. Neither shows anything on the TV.
 */
internal object LgHandshake {
    const val HELLO = """{"id":"hello","type":"hello","payload":{}}"""
    const val SYSTEM_INFO_ID = "telemote-system-info"
    const val SYSTEM_INFO_REQUEST =
        """{"id":"telemote-system-info","type":"request","uri":"ssap://system/getSystemInfo","payload":{}}"""

    data class Hello(
        /** Lower-cased `deviceUUID`: the TV's identity. */
        val deviceUuid: String?,
        val osVersion: String?,
    )

    /** The TV's `hello` answer; null for anything else. */
    fun parseHello(text: String): Hello? {
        val message = JsonValue.decode(text) ?: return null
        if (message["type"]?.stringValue != "hello") return null
        val payload = message["payload"]?.takeIf { it.isObject } ?: return null
        val isTv = payload["deviceType"]?.stringValue == "tv"
        val isWebOs = payload["deviceOS"]?.stringValue?.lowercase() == "webos"
        if (!isTv && !isWebOs) return null
        return Hello(
            deviceUuid = HardwareId.uuidValue(payload["deviceUUID"]?.stringValue),
            osVersion = DisplayText.clean(payload["deviceOSVersion"]?.stringValue, maximumLength = 32),
        )
    }

    /** True for any answer to the `getSystemInfo` request (a response or an error). */
    fun isSystemInfoReply(text: String): Boolean = JsonValue.decode(text)?.get("id")?.stringValue == SYSTEM_INFO_ID

    /** The model name of a successful `getSystemInfo` answer. */
    fun modelName(systemInfoReply: String): String? {
        val message = JsonValue.decode(systemInfoReply) ?: return null
        if (message["id"]?.stringValue != SYSTEM_INFO_ID || message["type"]?.stringValue != "response") return null
        return DisplayText.clean(message["payload"]?.get("modelName")?.stringValue, maximumLength = 40)
    }
}
