// Ported from ios/Packages/Protocols/Sources/LGWebOS/SSAPCodec.swift.
package app.telemote.protocols.lg

import app.telemote.core.TVError
import app.telemote.protocols.support.JsonLimits
import app.telemote.protocols.support.JsonValue

/**
 * A failed SSAP request: the TV's `error` string split at its first space
 * (`"401 insufficient permissions"`), with the details a service puts in the payload
 * (docs/protocols/lg.md section 4).
 */
internal class SsapError(
    /** The leading status number (400, 401, 403, 404, 500), when there is one. */
    val code: Int?,
    message: String,
    /** The frame's payload: a `500 Application error` carries `errorCode` and `errorText` here. */
    val payload: Map<String, JsonValue> = emptyMap(),
) {
    /** The text after the number, such as `cancelled`, cut to [MAXIMUM_MESSAGE_LENGTH] characters. */
    val message: String = LgText.prefix(message, MAXIMUM_MESSAGE_LENGTH)

    /**
     * The service's own error code (`-102`, `POWER_ERROR_0005`): a string from some services, a
     * number from others.
     */
    val serviceErrorCode: String?
        get() {
            val value = payload["errorCode"] ?: return null
            return value.stringValue ?: value.longValue?.toString()
        }

    /** `401 insufficient permissions (not registered)`: the TV no longer knows our client key. */
    val isNotRegistered: Boolean
        get() = code == 401 && message.contains("not registered")

    /**
     * The error a failed command or query reports: a missing permission or service means the TV
     * does not offer it to us. `not registered` ends the session, but it is no refusal of the key,
     * which the TV accepted when registering.
     */
    val requestFailure: TVError
        get() = when {
            isNotRegistered -> TVError.Unreachable
            code == 401 || code == 403 || code == 404 -> TVError.Unsupported
            else -> TVError.ProtocolViolation("SSAP request failed")
        }

    override fun equals(other: Any?): Boolean =
        other is SsapError && other.code == code && other.message == message && other.payload == payload

    override fun hashCode(): Int = ((code ?: 0) * 31 + message.hashCode()) * 31 + payload.hashCode()

    override fun toString(): String = "SsapError(code=$code, message=$message)"

    companion object {
        /** Error strings are short; longer ones are cut to this many characters. */
        const val MAXIMUM_MESSAGE_LENGTH: Int = 256

        /** Splits `"<code> <text>"`; a string without a leading status number is all message. */
        fun parse(errorString: String, payload: Map<String, JsonValue> = emptyMap()): SsapError {
            val space = errorString.indexOf(' ')
            val first = if (space >= 0) errorString.substring(0, space) else errorString
            val number = LgText.smallInteger(first)
            return if (number != null && number in 100..599) {
                SsapError(number, if (space >= 0) errorString.substring(space + 1) else "", payload)
            } else {
                SsapError(null, errorString, payload)
            }
        }
    }
}

/** What a request got back. */
internal sealed interface SsapOutcome {
    data class Success(val payload: Map<String, JsonValue>) : SsapOutcome

    data class Failure(val error: SsapError) : SsapOutcome
}

/** One text frame from the TV on the main socket, after validation. */
internal sealed interface SsapInbound {
    /** The reply to `hello` (the TV sends it without an id). */
    data class Hello(val payload: Map<String, JsonValue>) : SsapInbound

    /** The reply to a request, or an update of a subscription (it keeps the subscribe id). */
    data class Response(val id: String, val payload: Map<String, JsonValue>) : SsapInbound

    /** The end of registration, with the client key. */
    data class Registered(val id: String?, val payload: Map<String, JsonValue>) : SsapInbound

    data class Error(val id: String?, val error: SsapError) : SsapInbound

    /** A reply to [id] that cannot be used: the request fails with a protocol violation. */
    data class Invalid(val id: String, val reason: String) : SsapInbound

    /** A frame type this client does not know, or a response without an id: ignored. */
    data object Ignored : SsapInbound

    /**
     * Success for a reply without `returnValue: false`; failure for an error frame, a reply with
     * `returnValue: false` (lgtv2 and Connect SDK treat it as a failure) and an unusable reply.
     */
    val outcome: SsapOutcome
        get() = when (this) {
            is Hello -> SsapOutcome.Success(payload)
            is Response -> payloadOutcome(payload)
            is Registered -> payloadOutcome(payload)
            is Error -> SsapOutcome.Failure(error)
            is Invalid -> SsapOutcome.Failure(SsapError(null, reason))
            Ignored -> SsapOutcome.Failure(SsapError(null, "Ignored frame"))
        }

    private fun payloadOutcome(payload: Map<String, JsonValue>): SsapOutcome =
        if (payload["returnValue"]?.boolValue == false) {
            SsapOutcome.Failure(SsapError(null, "returnValue false", payload))
        } else {
            SsapOutcome.Success(payload)
        }
}

/** SSAP frames on the main socket (docs/protocols/lg.md section 4): pure functions, defensive decoding. */
internal object SsapCodec {
    /** Frames up to 8 MiB: a channel list can take megabytes (aiowebostv uses the same limit). */
    val LIMITS: JsonLimits = JsonLimits(maximumBytes = 8 * 1_024 * 1_024, maximumDepth = 32)

    /** Our ids are short; a longer one cannot be ours. */
    const val MAXIMUM_ID_LENGTH: Int = 64

    /**
     * Decodes a text frame from the TV. A frame that is not an SSAP message at all (not JSON, not an
     * object, no string `type`, an id that is neither a string nor a whole number) throws
     * [TVError.ProtocolViolation]; the controller ignores it.
     */
    fun decode(text: String): SsapInbound {
        val members = JsonValue.parse(text, LIMITS).objectValue
            ?: throw TVError.ProtocolViolation("SSAP frame is not an object")
        val type = members["type"]?.stringValue ?: throw TVError.ProtocolViolation("SSAP frame has no type")
        val id = identifier(members["id"])
        val payload = when (val value = members["payload"]) {
            null, JsonValue.Null -> emptyMap()
            is JsonValue.Obj -> value.members
            else -> return invalid(id, "SSAP payload is not an object")
        }
        return when (type) {
            "hello" -> SsapInbound.Hello(payload)
            "response" -> if (id == null) SsapInbound.Ignored else SsapInbound.Response(id, payload)
            "registered" -> SsapInbound.Registered(id, payload)
            "error" -> {
                val error = members["error"]?.stringValue ?: return invalid(id, "SSAP error is not a string")
                SsapInbound.Error(id, SsapError.parse(error, payload))
            }
            else -> SsapInbound.Ignored
        }
    }

    /** `hello`, always with `payload`: webOS 25 ignores a hello without it. */
    fun hello(id: String): String = frame(type = "hello", id = id, payload = emptyMap())

    /** `register` with the unsigned manifest, and `client-key` only when there is one. */
    fun register(id: String, clientKey: String?): String {
        val payload = LinkedHashMap<String, JsonValue>()
        payload["forcePairing"] = JsonValue.Bool(false)
        payload["pairingType"] = JsonValue.Str("PROMPT")
        payload["manifest"] = LgManifest.json
        if (clientKey != null) {
            payload["client-key"] = JsonValue.Str(clientKey)
        }
        return frame(type = "register", id = id, payload = payload)
    }

    fun request(id: String, uri: String, payload: Map<String, JsonValue> = emptyMap()): String =
        frame(type = "request", id = id, uri = uri, payload = payload)

    fun subscribe(id: String, uri: String, payload: Map<String, JsonValue> = emptyMap()): String =
        frame(type = "subscribe", id = id, uri = uri, payload = payload)

    /** `unsubscribe` names the subscribe id; the `uri` is harmless. */
    fun unsubscribe(id: String, uri: String): String = frame(type = "unsubscribe", id = id, uri = uri, payload = null)

    private fun frame(type: String, id: String, uri: String? = null, payload: Map<String, JsonValue>?): String {
        val members = LinkedHashMap<String, JsonValue>()
        members["type"] = JsonValue.Str(type)
        members["id"] = JsonValue.Str(id)
        if (uri != null) {
            members["uri"] = JsonValue.Str(uri)
        }
        if (payload != null) {
            members["payload"] = JsonValue.Obj(payload)
        }
        return JsonValue.Obj(members).jsonString()
    }

    private fun identifier(value: JsonValue?): String? = when (value) {
        null, JsonValue.Null -> null
        is JsonValue.Str -> {
            if (LgText.utf8Length(value.value) > MAXIMUM_ID_LENGTH) {
                throw TVError.ProtocolViolation("SSAP id is too long")
            }
            value.value
        }
        is JsonValue.Num -> value.longValue?.toString() ?: throw TVError.ProtocolViolation("SSAP id is not a whole number")
        else -> throw TVError.ProtocolViolation("SSAP id is not a string or a number")
    }

    private fun invalid(id: String?, reason: String): SsapInbound =
        if (id == null) throw TVError.ProtocolViolation(reason) else SsapInbound.Invalid(id, reason)
}
