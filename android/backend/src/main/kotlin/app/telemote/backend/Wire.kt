package app.telemote.backend

import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Request and response bodies exactly as docs/API.md spells them. Responses are read as the iOS
 * client reads them: unknown fields are ignored, a required field that is missing or of the wrong
 * type makes the answer unreadable ([BackendError.InvalidResponse]), and dates and error details
 * that do not parse are dropped instead.
 */
internal object Wire {
    // Requests

    fun emailStartRequest(email: String, locale: String?): ByteArray = buildJsonObject {
        put("email", email)
        if (locale != null) put("locale", locale)
    }.toBytes()

    fun verifyRequest(email: String, code: String, configuration: BackendConfiguration): ByteArray = buildJsonObject {
        put("email", email)
        put("code", code)
        put(
            "client",
            buildJsonObject {
                put("platform", configuration.platform)
                put("appVersion", configuration.appVersion)
                put("build", configuration.build)
            },
        )
    }.toBytes()

    fun refreshRequest(refreshToken: String): ByteArray = buildJsonObject {
        put("refreshToken", refreshToken)
    }.toBytes()

    // Responses

    class SessionResponse(
        val accessToken: String,
        val accessTokenExpiresIn: Int,
        val refreshToken: String,
        val refreshTokenExpiresIn: Int,
        val user: BackendUser,
        val isNewUser: Boolean?,
        val serverTime: Instant?,
    ) {
        override fun toString(): String = "SessionResponse(user=${user.id}, tokens=<redacted>)"

        /** The session to store; expiry times count from [receivedAt], the local time the answer arrived. */
        fun toStoredSession(receivedAt: Instant): StoredSession {
            if (accessToken.isEmpty() || refreshToken.isEmpty() || user.id.isEmpty()) invalid()
            return StoredSession(
                accessToken = accessToken,
                refreshToken = refreshToken,
                accessTokenExpiresAt = receivedAt.plusSeconds(maxOf(accessTokenExpiresIn, 0).toLong()),
                refreshTokenExpiresAt = receivedAt.plusSeconds(maxOf(refreshTokenExpiresIn, 0).toLong()),
                user = user,
                serverTime = serverTime?.let { ServerTimeObservation(it, receivedAt) },
            )
        }
    }

    class MeResponse(val user: BackendUser, val serverTime: Instant?)

    /** `{ "error": { "code", "message", "details"? } }`; `message` is for logs only and unused. */
    class ErrorEnvelope(val code: String, val retryAfterSeconds: Int?, val attemptsRemaining: Int?)

    fun sessionResponse(bytes: ByteArray): SessionResponse {
        val fields = Fields(parseObject(bytes))
        return SessionResponse(
            accessToken = fields.requiredString("accessToken"),
            accessTokenExpiresIn = fields.requiredInt("accessTokenExpiresIn"),
            refreshToken = fields.requiredString("refreshToken"),
            refreshTokenExpiresIn = fields.requiredInt("refreshTokenExpiresIn"),
            user = user(fields.requiredObject("user")),
            isNewUser = fields.optionalBoolean("isNewUser"),
            serverTime = fields.lenientDate("serverTime"),
        )
    }

    fun meResponse(bytes: ByteArray): MeResponse {
        val fields = Fields(parseObject(bytes))
        return MeResponse(user(fields.requiredObject("user")), fields.lenientDate("serverTime"))
    }

    /** Missing or out-of-range values fall back to the documented defaults. */
    fun emailCodeDelivery(bytes: ByteArray): EmailCodeDelivery {
        val fields = Fields(parseObject(bytes))
        return EmailCodeDelivery(
            resendAfterSeconds = fields.optionalInt("resendAfterSeconds")?.coerceIn(0, 3_600) ?: 60,
            expiresInSeconds = fields.optionalInt("expiresInSeconds")?.coerceIn(0, 86_400) ?: 600,
            codeLength = fields.optionalInt("codeLength")?.takeIf { it in 4..10 } ?: 6,
        )
    }

    /** The error envelope, or null when the body is not one (an HTML page, an empty body). */
    fun errorEnvelope(bytes: ByteArray): ErrorEnvelope? {
        val root = parseObjectOrNull(bytes) ?: return null
        val error = root["error"] as? JsonObject ?: return null
        val code = (error["code"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val details = error["details"] as? JsonObject
        return ErrorEnvelope(
            code = code,
            retryAfterSeconds = details?.get("retryAfterSeconds").asInt(),
            attemptsRemaining = details?.get("attemptsRemaining").asInt(),
        )
    }

    fun eventBatchResult(bytes: ByteArray): EventBatchResult {
        val fields = Fields(parseObject(bytes))
        return EventBatchResult(
            accepted = maxOf(0, fields.requiredInt("accepted")),
            rejected = maxOf(0, fields.requiredInt("rejected")),
        )
    }

    // Dates

    /** ISO 8601 with an offset (`Z`), with or without fractional seconds; null when it does not parse. */
    fun date(text: String): Instant? =
        try {
            OffsetDateTime.parse(text, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant()
        } catch (error: DateTimeParseException) {
            null
        }

    // Parsing

    internal val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    fun parseOrNull(bytes: ByteArray): JsonElement? =
        try {
            json.parseToJsonElement(bytes.decodeToString())
        } catch (error: IllegalArgumentException) {
            // SerializationException is an IllegalArgumentException.
            null
        }

    private fun parseObject(bytes: ByteArray): JsonObject = parseObjectOrNull(bytes) ?: invalid()

    private fun parseObjectOrNull(bytes: ByteArray): JsonObject? = parseOrNull(bytes) as? JsonObject

    private fun user(element: JsonObject): BackendUser {
        val fields = Fields(element)
        return BackendUser(
            id = fields.requiredString("id"),
            email = fields.requiredString("email"),
            createdAt = fields.lenientDate("createdAt"),
            firstLoginAt = fields.lenientDate("firstLoginAt"),
            trialEndsAt = fields.lenientDate("trialEndsAt"),
        )
    }

    private fun JsonObject.toBytes(): ByteArray = json.encodeToString(JsonObject.serializer(), this).encodeToByteArray()
}

/** A JSON number that is a whole `Int`, else null (strings, fractions and overflows included). */
internal fun JsonElement?.asInt(): Int? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()

/** The fields of a response object, read with the iOS client's rules. */
private class Fields(private val element: JsonObject) {
    fun requiredString(key: String): String =
        (element[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: invalid()

    fun requiredInt(key: String): Int = element[key].asInt() ?: invalid()

    fun requiredObject(key: String): JsonObject = element[key] as? JsonObject ?: invalid()

    /** Absent or null is null; a value of another type makes the answer unreadable. */
    fun optionalInt(key: String): Int? {
        val value = element[key]
        if (value == null || value is JsonNull) return null
        return value.asInt() ?: invalid()
    }

    fun optionalBoolean(key: String): Boolean? {
        val value = element[key]
        if (value == null || value is JsonNull) return null
        val primitive = value as? JsonPrimitive
        return primitive?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull() ?: invalid()
    }

    /** A date that never fails the answer: anything but a parsable ISO 8601 string is null. */
    fun lenientDate(key: String): Instant? =
        (element[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(Wire::date)
}

private fun invalid(): Nothing = throw BackendException(BackendError.InvalidResponse)
