// Ported from ios/Packages/Protocols/Tests/RokuECPTests/RokuFixtures.swift.
package app.telemote.protocols.roku

import app.telemote.core.Bytes
import app.telemote.core.TVError
import app.telemote.core.encodeUtf8
import app.telemote.transport.HttpResponse
import app.telemote.transport.testing.Fixtures
import java.util.Base64
import kotlin.random.Random
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** `shared/protocol-fixtures/roku/manifest.json` (format version 1), read once. */
internal object RokuFixtures {
    const val DIRECTORY: String = "shared/protocol-fixtures/roku"

    val manifest: RokuFixtureManifest by lazy {
        RokuFixtureManifest(Json.parseToJsonElement(Fixtures.string("$DIRECTORY/manifest.json")).jsonObject)
    }

    fun data(path: String): Bytes = Fixtures.bytes("$DIRECTORY/$path")
}

internal class RokuFixtureManifest(json: JsonObject) {
    val formatVersion: Int = json.int("formatVersion")
    val brand: String = json.string("brand")
    val http: List<HttpFixture> = json.objects("http").map(::HttpFixture)
    val parsing: List<ParsingFixture> = json.objects("parsing").map(::ParsingFixture)
    val encoding: List<EncodingFixture> = json.objects("encoding").map(::EncodingFixture)

    fun httpCase(id: String): HttpFixture = http.firstOrNull { it.id == id } ?: error("No HTTP case $id")
}

/** One request and the answer a Roku (or the mock) gives to it. */
internal class HttpFixture(json: JsonObject) {
    val id: String = json.string("id")
    val method: String = json.obj("request").string("method")
    val target: String = json.obj("request").string("target")

    /** Null: no HTTP answer at all. */
    private val response: JsonObject? = json["response"] as? JsonObject
    val parser: String? = json.optionalString("parser")
    val expect: JsonObject = json.obj("expect")
    val outcome: String? = expect.optionalString("outcome")

    fun responseBody(): Bytes {
        val response = response ?: return Bytes.EMPTY
        val bodyFile = response.optionalString("bodyFile")
        if (bodyFile != null) {
            return RokuFixtures.data(bodyFile)
        }
        return (response.optionalString("body") ?: "").encodeUtf8()
    }

    fun httpResponse(): HttpResponse? {
        val response = response ?: return null
        val headers = LinkedHashMap<String, String>()
        for (field in response["headers"]?.jsonArray ?: JsonArray(emptyList())) {
            val parts = field.jsonArray
            if (parts.size == 2) {
                headers[parts[0].jsonPrimitive.content.lowercase()] = parts[1].jsonPrimitive.content
            }
        }
        return HttpResponse(response.int("status"), headers, responseBody())
    }

    override fun toString(): String = id
}

/** A body for one parser and whether the reference client accepts it. */
internal class ParsingFixture(json: JsonObject) {
    val id: String = json.string("id")
    val parser: String = json.string("parser")
    private val body: String? = json.optionalString("body")
    private val bodyBase64: String? = json.optionalString("bodyBase64")
    val generate: JsonArray? = json["generate"] as? JsonArray
    val expect: JsonObject = json.obj("expect")
    val result: String = expect.string("result")

    fun bodyData(): Bytes {
        body?.let { return it.encodeUtf8() }
        bodyBase64?.let { return Bytes.wrap(Base64.getDecoder().decode(it)) }
        val pieces = generate ?: error("No body in $id")
        val out = StringBuilder()
        for (piece in pieces) {
            val text = piece.jsonObject.string("text")
            repeat(piece.jsonObject.int("count")) { out.append(text) }
        }
        return out.toString().encodeUtf8()
    }

    override fun toString(): String = id
}

/** An input for one encoder and the request targets (or packet) it must produce. */
internal class EncodingFixture(json: JsonObject) {
    val id: String = json.string("id")
    val kind: String = json.string("kind")
    val action: String? = json.optionalString("action")
    val key: String? = json.optionalString("key")
    val text: String? = json.optionalString("text")
    val appId: String? = json.optionalString("appId")
    val params: List<List<String>>? = (json["params"] as? JsonArray)?.map { pair ->
        pair.jsonArray.map { it.jsonPrimitive.content }
    }
    val mac: String? = json.optionalString("mac")
    val targets: List<String>? = (json.obj("expect")["targets"] as? JsonArray)?.map { it.jsonPrimitive.content }
    val packetBase64: String? = json.obj("expect").optionalString("packetBase64")

    override fun toString(): String = id
}

/**
 * The adapter's parsers by the fixtures' parser names, with their outputs in the shape of the
 * fixtures' `expect` blocks (the reference client's field names), so a parsed value and an expected
 * one compare as JSON.
 */
internal object ParsedValues {
    val PARSER_NAMES: List<String> = listOf(
        "deviceInfo",
        "apps",
        "activeApp",
        "mediaPlayer",
        "tvChannels",
        "tvActiveChannel",
        "audioDevice",
        "rootDescription",
    )

    fun parse(parser: String, body: Bytes): JsonElement = when (parser) {
        "deviceInfo" -> EcpParser.deviceInfo(body).toJson()
        "apps" -> JsonArray(EcpParser.apps(body).map { it.toJson() })
        "activeApp" -> EcpParser.activeApp(body).toJson()
        "mediaPlayer" -> EcpParser.mediaPlayer(body).toJson()
        "tvChannels" -> JsonArray(EcpParser.tvChannels(body).map { it.toJson() })
        "tvActiveChannel" -> EcpParser.tvActiveChannel(body)?.toJson() ?: JsonNull
        "audioDevice" -> EcpParser.audioDevice(body).toJson()
        "rootDescription" -> EcpParser.rootDescription(body).toJson()
        else -> error("Unknown parser $parser")
    }

    /** The output [expect] names for [parser]; null when it names none (a JSON null is a value). */
    fun expected(parser: String, expect: JsonObject): JsonElement? {
        require(parser in PARSER_NAMES) { "Unknown parser $parser" }
        return expect[parser]
    }

    fun RokuDeviceInfo.toJson(): JsonObject = json(
        "serialNumber" to serialNumber,
        "deviceId" to deviceId,
        "udn" to udn,
        "vendorName" to vendorName,
        "modelName" to modelName,
        "modelNumber" to modelNumber,
        "displayName" to displayName,
        "userDeviceLocation" to userDeviceLocation,
        "isTV" to isTv,
        "softwareVersion" to softwareVersion,
        "softwareBuild" to softwareBuild,
        "networkType" to networkType,
        "wifiMAC" to wifiMac,
        "ethernetMAC" to ethernetMac,
        "powerMode" to powerMode,
        "isPoweredOn" to isPoweredOn,
        "ecpSettingMode" to ecpSettingMode,
        "supportsWakeOnWLAN" to supportsWakeOnWlan,
        "supportsFindRemote" to supportsFindRemote,
        "supportsTVPowerControl" to supportsTvPowerControl,
        "supportsAudioVolumeControl" to supportsAudioVolumeControl,
    )

    fun RokuApp.toJson(): JsonObject = json("id" to id, "name" to name, "type" to type)

    fun RokuActiveApp.toJson(): JsonObject = json(
        "appId" to appId,
        "name" to name,
        "type" to type,
        "isHome" to isHome,
        "screensaverActive" to screensaverActive,
    )

    fun RokuMediaPlayer.toJson(): JsonObject = json(
        "state" to state.rawValue,
        "error" to error,
        "appId" to appId,
        "positionMs" to positionMs,
        "durationMs" to durationMs,
        "isLive" to isLive,
    )

    fun RokuTVChannel.toJson(): JsonObject = json("number" to number, "name" to name, "userHidden" to userHidden)

    fun RokuTVActiveChannel.toJson(): JsonObject = json(
        "number" to number,
        "name" to name,
        "activeInput" to activeInput,
        "programTitle" to programTitle,
    )

    fun RokuAudioDevice.toJson(): JsonObject = json("volume" to volume, "muted" to muted)

    fun RokuRootDescription.toJson(): JsonObject = json(
        "isRokuECP" to isRokuEcp,
        "friendlyName" to friendlyName,
        "manufacturer" to manufacturer,
        "modelName" to modelName,
        "serialNumber" to serialNumber,
        "udn" to udn,
    )

    private fun json(vararg fields: Pair<String, Any?>): JsonObject =
        JsonObject(fields.associate { (name, value) -> name to jsonValue(value) })

    private fun jsonValue(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        else -> error("No JSON form for ${value::class}")
    }
}

/**
 * `assertEquals` through its `Object` overload, so a number and a nullable number compare without an
 * overload ambiguity between JUnit's primitive and boxed variants.
 */
internal fun expectEquals(expected: Any?, actual: Any?, message: String? = null) {
    org.junit.jupiter.api.Assertions.assertEquals(expected, actual, message)
}

/** True for [TVError.ProtocolViolation]. */
internal val Throwable.isProtocolViolation: Boolean get() = this is TVError.ProtocolViolation

/** A small, fast, seedable generator (SplitMix64), so fuzz runs repeat exactly. */
internal class SplitMix64(seed: Long) : Random() {
    private var state = seed

    fun nextRaw(): Long {
        state += -0x61c8864680b583ebL
        var value = state
        value = (value xor (value ushr 30)) * -0x40a7b892e31b1a47L
        value = (value xor (value ushr 27)) * -0x6b2fb644ecceee15L
        return value xor (value ushr 31)
    }

    override fun nextBits(bitCount: Int): Int = (nextRaw() ushr (64 - bitCount)).toInt() and (-bitCount shr 31)

    /** A random element, or null for an empty list. */
    fun <T> pick(items: List<T>): T? = if (items.isEmpty()) null else items[nextInt(items.size)]
}

private fun JsonObject.optionalString(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.string(key: String): String = optionalString(key) ?: error("No string $key")

private fun JsonObject.int(key: String): Int = (this[key] as? JsonPrimitive)?.intOrNull ?: error("No number $key")

private fun JsonObject.obj(key: String): JsonObject = this[key] as? JsonObject ?: error("No object $key")

private fun JsonObject.objects(key: String): List<JsonObject> =
    (this[key] as? JsonArray)?.map { it.jsonObject } ?: error("No array $key")
