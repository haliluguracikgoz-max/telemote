package app.telemote.backend

import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The app build that sends usage events or diagnostics: the `client` object of `POST /v1/events`
 * and `POST /v1/diagnostics` (docs/API.md, "Analytics and diagnostics"). It names the build, never
 * the user, the device or the network. [BackendClient.telemetryClient] fills in this build's
 * platform, version and build.
 *
 * @property platform `android`.
 * @property appVersion the version name, e.g. `0.1.0`.
 * @property build the version code, e.g. `5`.
 * @property osVersion the system version, e.g. `17` (`Build.VERSION.RELEASE`).
 * @property locale the app's language: `en`, `fr`, `es`, `tr` or `ar` (a regional tag such as
 *   `tr-TR` works). Sent with events only.
 */
data class TelemetryClient(
    val platform: String,
    val appVersion: String,
    val build: String? = null,
    val osVersion: String? = null,
    val environment: Environment? = null,
    val locale: String? = null,
) {
    /** Where the build comes from. */
    enum class Environment(val wireName: String) {
        /** The Google Play production track. */
        Production("production"),

        /** A Google Play testing track (internal, closed or open testing). */
        Beta("beta"),

        /** A debug build. */
        Development("development"),
    }

    /** The `client` object; absent values are left out, and [locale] only when [includesLocale]. */
    internal fun toJson(includesLocale: Boolean): JsonObject = buildJsonObject {
        put("platform", platform)
        put("appVersion", appVersion)
        build?.let { put("build", it) }
        osVersion?.let { put("osVersion", it) }
        environment?.let { put("environment", it.wireName) }
        if (includesLocale) locale?.let { put("locale", it) }
    }
}

/**
 * One usage event, as `POST /v1/events` takes it (ADR 0004 lists the names and properties). Its
 * JSON form ([encode], [decode]) is that wire form, so the app's queue can keep events in it.
 *
 * @property name snake_case, e.g. `pairing_succeeded`.
 * @property at when it happened, by the server clock (the device clock corrected with the server
 *   clock offset). Sent and stored in whole seconds.
 * @property properties at most 20 entries with snake_case keys.
 */
data class AnalyticsEvent(
    val name: String,
    val at: Instant,
    val properties: Map<String, Value> = emptyMap(),
) {
    /**
     * A property value. Strings come only from closed enums in code (adapter ids, error cases): never
     * free text, error messages, TV names or addresses.
     */
    sealed interface Value {
        data class BoolValue(val value: Boolean) : Value

        data class IntValue(val value: Long) : Value

        /** A finite number; NaN and infinity are sent as `null`, so the server refuses that event alone. */
        data class DoubleValue(val value: Double) : Value

        /** 1 to 64 letters, digits, `.`, `_` or `-`. */
        data class StringValue(val value: String) : Value
    }

    internal fun toJson(): JsonObject = buildJsonObject {
        put("name", name)
        put("at", formatTime(at))
        if (properties.isNotEmpty()) {
            put(
                "properties",
                buildJsonObject {
                    for ((key, value) in properties) {
                        put(key, value.toJson())
                    }
                },
            )
        }
    }

    companion object {
        /** [events] in their wire form, as a JSON array. */
        fun encode(events: List<AnalyticsEvent>): String =
            Wire.json.encodeToString(JsonArray.serializer(), buildJsonArray { events.forEach { add(it.toJson()) } })

        /**
         * The events [encode] wrote. An entry that is not an event (no name, a time that is not
         * ISO 8601) is left out; a whole number reads back as an [Value.IntValue], so a
         * [Value.DoubleValue] with a whole value may come back as one.
         */
        fun decode(text: String): List<AnalyticsEvent> {
            val array = Wire.parseOrNull(text.encodeToByteArray()) as? JsonArray ?: return emptyList()
            return array.mapNotNull { (it as? JsonObject)?.let(::fromJson) }
        }

        internal fun fromJson(element: JsonObject): AnalyticsEvent? {
            val name = (element["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val time = (element["at"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val at = Wire.date(time) ?: return null
            val properties = (element["properties"] as? JsonObject)?.let { entries ->
                buildMap {
                    for ((key, value) in entries) {
                        value.toValue()?.let { put(key, it) }
                    }
                }
            }
            return AnalyticsEvent(name, at, properties.orEmpty())
        }

        /** ISO 8601 in UTC, whole seconds: `2027-01-15T08:00:00Z`. */
        internal fun formatTime(time: Instant): String =
            DateTimeFormatter.ISO_INSTANT.format(time.truncatedTo(ChronoUnit.SECONDS))

        private fun Value.toJson(): JsonElement = when (this) {
            is Value.BoolValue -> JsonPrimitive(value)
            is Value.IntValue -> JsonPrimitive(value)
            is Value.DoubleValue -> if (value.isFinite()) JsonPrimitive(value) else JsonNull
            is Value.StringValue -> JsonPrimitive(value)
        }

        private fun JsonElement.toValue(): Value? {
            val primitive = this as? JsonPrimitive ?: return null
            if (primitive is JsonNull) return null
            if (primitive.isString) return Value.StringValue(primitive.content)
            primitive.content.toBooleanStrictOrNull()?.let { return Value.BoolValue(it) }
            primitive.content.toLongOrNull()?.let { return Value.IntValue(it) }
            return primitive.content.toDoubleOrNull()?.let { Value.DoubleValue(it) }
        }
    }
}

/**
 * What the server did with a batch of events. The batch is done either way: the app deletes it.
 *
 * @property accepted events stored.
 * @property rejected events refused and dropped, never stored: an unknown name, a property that
 *   breaks the rules or a time out of range, or every event of a malformed batch.
 */
data class EventBatchResult(val accepted: Int, val rejected: Int)

/**
 * The kind of a diagnostics payload, by its wire name. The server takes the MetricKit kinds today
 * (docs/API.md); Android kinds need a server change first.
 */
enum class DiagnosticKind(val wireName: String) {
    /** An `MXDiagnosticPayload`: crashes, hangs, CPU and disk-write exceptions, launch diagnostics. */
    MetricKitDiagnostic("metrickit_diagnostic"),

    /** An `MXMetricPayload`: daily metrics. */
    MetricKitMetric("metrickit_metric"),
}

/** What the server did with a diagnostics payload. The payload is done either way: the app deletes it. */
enum class DiagnosticDelivery {
    /** Stored (`204`). */
    Stored,

    /**
     * Refused (`400`, or not a JSON object with at least one member, which is not sent at all): it
     * will never be stored.
     */
    Refused,
}
