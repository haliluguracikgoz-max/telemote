package app.telemote.backend

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The remote configuration (`GET /v1/config?platform=android`): the minimum app version, the free
 * window new accounts get, per-brand kill switches and feature flags. Keys the app does not know
 * are ignored; values of the wrong type are skipped, so a server-side typo never breaks the app.
 *
 * @property minimumAppVersion `major[.minor[.patch]]`; older apps must update.
 * @property freeWindowHours whole hours of free use a new account gets (ADR 0002), for display such
 *   as "24 hours free". Each account's own end is [BackendUser.trialEndsAt]; never derive it from
 *   this value. Null when missing or out of range.
 * @property killSwitches `true` hides that brand's adapter (keys: `samsung`, `lg`, `roku`,
 *   `androidtv`, ...).
 * @property features feature flags, e.g. `aiAssistant`, `casting`, `mirroring`.
 */
data class RemoteConfig(
    val minimumAppVersion: String = "0",
    val freeWindowHours: Int? = null,
    val killSwitches: Map<String, Boolean> = emptyMap(),
    val features: Map<String, Boolean> = emptyMap(),
) {
    /** True when the server disabled the brand [key] (missing keys are enabled). */
    fun isKillSwitchOn(key: String): Boolean = killSwitches[key] ?: false

    /** True when the server enabled the feature [key] (missing keys are disabled). */
    fun isFeatureEnabled(key: String): Boolean = features[key] ?: false

    /** True when [appVersion] is older than [minimumAppVersion]. Unparsable versions never block. */
    fun requiresUpdate(appVersion: String): Boolean {
        val minimum = AppVersion.parse(minimumAppVersion) ?: return false
        val current = AppVersion.parse(appVersion) ?: return false
        return current < minimum
    }

    /** The document as JSON, in the server's shape. */
    fun toJson(): String = Wire.json.encodeToString(JsonObject.serializer(), toJsonObject())

    internal fun toJsonObject(): JsonObject = buildJsonObject {
        put("minimumAppVersion", minimumAppVersion)
        freeWindowHours?.let { put("freeWindowHours", it) }
        put("killSwitches", buildJsonObject { killSwitches.toSortedMap().forEach { (key, value) -> put(key, value) } })
        put("features", buildJsonObject { features.toSortedMap().forEach { (key, value) -> put(key, value) } })
    }

    companion object {
        /** The longest free window the server hands out (`freeWindowHours`, 0 to 720 hours). */
        val freeWindowHoursRange = 0..720

        /** Reads a config document leniently; null when [text] is not a JSON object. */
        fun fromJson(text: String): RemoteConfig? =
            (Wire.parseOrNull(text.encodeToByteArray()) as? JsonObject)?.let(::from)

        internal fun from(document: JsonObject): RemoteConfig = RemoteConfig(
            minimumAppVersion = (document["minimumAppVersion"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: "0",
            freeWindowHours = document["freeWindowHours"].asInt()?.takeIf { it in freeWindowHoursRange },
            killSwitches = flags(document["killSwitches"]),
            features = flags(document["features"]),
        )

        private fun flags(element: JsonElement?): Map<String, Boolean> {
            val entries = element as? JsonObject ?: return emptyMap()
            return buildMap {
                for ((key, value) in entries) {
                    val flag = (value as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()
                    if (flag != null) put(key, flag)
                }
            }
        }
    }
}

/**
 * A remote configuration with the `ETag` it came with. Persist it ([toJson]; it holds no personal
 * data) and pass it back to [BackendClient.remoteConfig] so an unchanged document costs a
 * `304 Not Modified`.
 */
data class RemoteConfigSnapshot(val config: RemoteConfig, val etag: String?) {
    fun toJson(): String {
        val document = buildJsonObject {
            put("config", config.toJsonObject())
            etag?.let { put("etag", it) }
        }
        return Wire.json.encodeToString(JsonObject.serializer(), document)
    }

    companion object {
        /** A snapshot [toJson] wrote; null when [text] is not one. */
        fun fromJson(text: String): RemoteConfigSnapshot? {
            val document = Wire.parseOrNull(text.encodeToByteArray()) as? JsonObject ?: return null
            val config = document["config"] as? JsonObject ?: return null
            val etag = (document["etag"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            return RemoteConfigSnapshot(RemoteConfig.from(config), etag)
        }
    }
}

/** An app version `major[.minor[.patch]]` with numeric parts; missing parts count as 0. */
class AppVersion private constructor(
    /** Always three parts: major, minor, patch. */
    val parts: List<Int>,
) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion): Int {
        for (index in parts.indices) {
            val order = parts[index].compareTo(other.parts[index])
            if (order != 0) return order
        }
        return 0
    }

    override fun equals(other: Any?): Boolean = other is AppVersion && other.parts == parts

    override fun hashCode(): Int = parts.hashCode()

    override fun toString(): String = parts.joinToString(".")

    companion object {
        /** The version in [text], or null when it is not `major[.minor[.patch]]` with 1 to 9 ASCII digits a part. */
        fun parse(text: String): AppVersion? {
            val pieces = text.trim { it == ' ' || it == '\t' }.split('.')
            if (pieces.size !in 1..3) return null
            val parts = pieces.map { piece ->
                if (piece.length !in 1..9 || !piece.all { it in '0'..'9' }) return null
                piece.toInt()
            }
            return AppVersion(parts + List(3 - parts.size) { 0 })
        }
    }
}
