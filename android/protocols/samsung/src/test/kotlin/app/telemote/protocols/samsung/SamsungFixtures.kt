// Ported from ios/Packages/Protocols/Tests/SamsungTizenTests/SamsungTestSupport.swift (fixtures part).
package app.telemote.protocols.samsung

import app.telemote.core.Bytes
import app.telemote.core.RemoteKey
import app.telemote.protocols.support.JsonLimits
import app.telemote.protocols.support.JsonValue
import app.telemote.transport.testing.Fixtures
import java.io.IOException

/** Every `ws-*` fixture (sessions recorded against the mock TV). */
val SAMSUNG_SESSION_FIXTURES: List<String> = listOf(
    "ws-app-icon", "ws-app-launch", "ws-app-launch-no-ack", "ws-app-launch-unknown", "ws-app-list",
    "ws-app-list-ignored", "ws-closed-before-connect", "ws-connect-port8001", "ws-connect-pre-event-flood",
    "ws-connect-pre-events", "ws-connect-token-new", "ws-connect-token-numeric", "ws-connect-token-reuse",
    "ws-connect-token-rotated", "ws-error-encrypted-tv", "ws-error-unknown-method", "ws-key-source", "ws-keys",
    "ws-ping", "ws-pointer", "ws-power-frame", "ws-power-off", "ws-power-on-network-standby", "ws-text-input",
    "ws-timeout-instant", "ws-timeout-prompt", "ws-unauthorized-deny", "ws-unauthorized-port8001",
    "ws-unauthorized-remembered", "ws-unsolicited-events",
)

/** A deterministic random number generator (SplitMix64), so fuzz runs are repeatable. */
class SplitMix64(seed: Long) {
    private var state: ULong = seed.toULong()

    fun next(): ULong {
        state += 0x9E3779B97F4A7C15UL
        var mixed = state
        mixed = (mixed xor (mixed shr 30)) * 0xBF58476D1CE4E5B9UL
        mixed = (mixed xor (mixed shr 27)) * 0x94D049BB133111EBUL
        return mixed xor (mixed shr 31)
    }

    /** A number in `0 until bound`; [bound] must be positive. */
    fun below(bound: Int): Int = (next() % bound.toULong()).toInt()

    /** A random element of a non-empty list. */
    fun <T> pick(items: List<T>): T = items[below(items.size)]

    fun byte(): Byte = next().toByte()
}

/** `shared/protocol-fixtures/samsung`. */
object SamsungFixtures {
    fun load(name: String): JsonValue =
        JsonValue.parse(Fixtures.bytes("shared/protocol-fixtures/samsung/$name.json"), JsonLimits.DOCUMENT)

    /** The `json` frames sent by [sender] ("tv" or "app"), in order, as text. */
    fun frames(fixture: JsonValue, sender: String): List<String> =
        fixture["frames"]?.arrayValue.orEmpty().mapNotNull { frame ->
            frame["json"]?.takeIf { frame["from"]?.stringValue == sender }?.jsonString()
        }

    /** The TV frames before the app's first frame (the handshake and what follows it at once). */
    fun handshakeFrames(fixture: JsonValue): List<String> {
        val result = ArrayList<String>()
        for (frame in fixture["frames"]?.arrayValue.orEmpty()) {
            if (frame["from"]?.stringValue == "app") break
            val json = frame["json"]?.takeIf { frame["from"]?.stringValue == "tv" } ?: continue
            val text = json.jsonString()
            repeat(frame["repeat"]?.intValue ?: 1) { result.add(text) }
        }
        return result
    }

    /** The first TV frame of fixture [name] whose event is [event]. */
    fun tvFrame(name: String, event: String): String =
        frames(load(name), "tv").firstOrNull { json(it)?.get("event")?.stringValue == event }
            ?: throw IOException("no $event in $name")

    /** The body of the device info answer in a `rest-device-info-*` fixture. */
    fun infoBody(name: String): Bytes {
        val body = load(name)["exchanges"]?.get(0)?.get("response")?.get("json")
            ?: throw IOException("no info body in $name")
        return body.jsonBytes()
    }

    /** The text of a fuzz case: `text`, or its `generate` recipe expanded (fixtures README, "Generated cases"). */
    fun payload(fuzzCase: JsonValue): String {
        fuzzCase["text"]?.stringValue?.let { return it }
        val recipe = fuzzCase["generate"]
        val parts = recipe?.get("parts")?.arrayValue.orEmpty()
        var fixedBytes = 0
        for (part in parts) {
            if (part["fill"] == JsonValue.Bool(true)) continue
            fixedBytes += SamsungText.utf8(part["text"]?.stringValue ?: "").size * (part["times"]?.intValue ?: 1)
        }
        val result = StringBuilder()
        for (part in parts) {
            val text = part["text"]?.stringValue ?: ""
            val total = recipe?.get("totalBytes")?.intValue
            if (part["fill"] == JsonValue.Bool(true) && total != null && text.isNotEmpty()) {
                repeat(maxOf(0, (total - fixedBytes) / SamsungText.utf8(text).size)) { result.append(text) }
            } else {
                repeat(part["times"]?.intValue ?: 1) { result.append(text) }
            }
        }
        return result.toString()
    }

    /** Parses JSON text for comparisons that ignore key order and spacing. */
    fun json(text: String): JsonValue? = try {
        JsonValue.parse(text, JsonLimits.DOCUMENT)
    } catch (_: Exception) {
        null
    }

    /** The [RemoteKey] whose serial name (the iOS raw value) is [name]. */
    fun remoteKey(name: String): RemoteKey? {
        val descriptor = RemoteKey.serializer().descriptor
        return RemoteKey.entries.firstOrNull { descriptor.getElementName(it.ordinal) == name }
    }
}
