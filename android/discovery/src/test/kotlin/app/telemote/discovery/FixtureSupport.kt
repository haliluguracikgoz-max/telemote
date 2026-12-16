// Ported from the fixture helpers in ios/Packages/Discovery/Tests/DiscoveryTests/DiscoveryTests.swift.
package app.telemote.discovery

import app.telemote.transport.testing.FixtureJson
import app.telemote.transport.testing.Fixtures
import java.util.Base64

/** Fixture paths under the repository root. */
object FixtureFiles {
    const val ROKU = "shared/protocol-fixtures/roku/manifest.json"
    const val LG_SSDP = "shared/protocol-fixtures/lg/ssdp.json"
    const val LG_HANDSHAKE = "shared/protocol-fixtures/lg/handshake.json"
    const val SAMSUNG_DISCOVERY = "shared/protocol-fixtures/samsung/discovery.json"

    fun rokuBody(file: String): String = "shared/protocol-fixtures/roku/$file"

    fun samsungDeviceInfo(name: String): String = "shared/protocol-fixtures/samsung/rest-device-info-$name.json"
}

/** The bytes of a fixture file. */
fun fixtureBytes(path: String): ByteArray = Fixtures.bytes(path).toByteArray()

/**
 * The bytes of a fixture body: text under [textKey], base64 under [base64Key], or `generate` pieces
 * (`text` repeated `count` times).
 */
fun FixtureJson.bytes(textKey: String, base64Key: String): ByteArray {
    this[textKey]?.stringValue?.let { return it.toByteArray(Charsets.UTF_8) }
    this[base64Key]?.stringValue?.let { return Base64.getDecoder().decode(it) }
    val pieces = required(this["generate"]?.arrayValue, "body of ${this.jsonText.take(80)}")
    val out = java.io.ByteArrayOutputStream()
    for (piece in pieces) {
        val text = required(piece["text"]?.stringValue, "generate text")
        val count = required(piece["count"]?.intValue, "generate count")
        val bytes = text.toByteArray(Charsets.UTF_8)
        repeat(count) { out.write(bytes) }
    }
    return out.toByteArray()
}

/** The first element of an array whose [key] is [value]. */
fun FixtureJson.element(key: String, value: String): FixtureJson? =
    arrayValue?.firstOrNull { it[key]?.stringValue == value }

/** [value], or a failed test saying what was [missing]. */
fun <T : Any> required(value: T?, missing: String = "a value"): T = value ?: throw AssertionError("missing $missing")
