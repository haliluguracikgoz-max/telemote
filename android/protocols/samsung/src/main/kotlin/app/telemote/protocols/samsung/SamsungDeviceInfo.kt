package app.telemote.protocols.samsung

import app.telemote.core.Bytes
import app.telemote.core.MacAddress
import app.telemote.core.TVError
import app.telemote.protocols.support.JsonLimits
import app.telemote.protocols.support.JsonValue

/**
 * The answer of `GET http://<ip>:8001/api/v2/` (docs/protocols/samsung.md §3), decoded by the rules
 * in `shared/protocol-fixtures/samsung/README.md`. Every flag is a string on the wire; a missing flag
 * means "unknown", never "false".
 *
 * Privacy: [name], [deviceId] and [wakeOnLanAddress] identify the TV or the home network. They stay
 * on the device and never reach analytics, diagnostics or logs ([toString] leaves them out).
 */
internal data class SamsungDeviceInfo(
    /** Model year from the `NN_` prefix of `device.model`, for example 2020. */
    val modelYear: Int? = null,
    /** Retail model code (`device.modelName`), data from the TV. */
    val modelName: String? = null,
    /** The TV's own name (`device.name`), data from the TV, not localized text. */
    val name: String? = null,
    /** `device.id` (`uuid:...`). */
    val deviceId: String? = null,
    /** `device.TokenAuthSupport` is "true": the token flow on port 8002 exists. */
    val supportsTokenAuth: Boolean = false,
    /** Null when the TV does not report it (2016 and 2017 sets). */
    val powerState: PowerState? = null,
    /** `device.FrameTVSupport`; null when absent. */
    val isFrameTv: Boolean? = null,
    /** `isSupport.remote_touchPad`; null when unknown. */
    val supportsTouchPad: Boolean? = null,
    /** `device.wifiMac`, used for Wake-on-LAN. */
    val wakeOnLanAddress: MacAddress? = null,
    /** The `isSupport` object (JSON encoded inside a string), when it decodes. */
    val isSupport: Map<String, JsonValue>? = null,
    val unsupportedReason: UnsupportedReason? = null,
) {
    enum class PowerState(val wireName: String) {
        On("on"),
        Standby("standby"),
    }

    /** Why a Samsung TV cannot be driven by this adapter. */
    enum class UnsupportedReason(val wireName: String) {
        /** 2014-2015 H/J series: encrypted PIN pairing on port 8000 (spec §6.1). */
        EncryptedPairing("encrypted-pairing"),
    }

    /** False for sets that need a pairing flow this adapter does not implement. */
    val isSupported: Boolean get() = unsupportedReason == null

    override fun toString(): String =
        "SamsungDeviceInfo(modelYear=$modelYear, supportsTokenAuth=$supportsTokenAuth, powerState=$powerState, " +
            "isFrameTv=$isFrameTv, supportsTouchPad=$supportsTouchPad, unsupportedReason=$unsupportedReason)"

    companion object {
        /** The largest info body accepted. Real bodies are about 2 KB. */
        const val MAXIMUM_BODY_BYTES: Int = 256 * 1_024

        private const val SMART_TV = "Samsung SmartTV"
        private val LIMITS = JsonLimits(maximumBytes = MAXIMUM_BODY_BYTES, maximumDepth = 16)

        /**
         * Decodes an info body. Throws [TVError.ProtocolViolation] when it is not JSON, too large, or
         * not from a Samsung TV.
         */
        fun parse(body: Bytes): SamsungDeviceInfo {
            val root = JsonValue.parse(body, LIMITS)
            val members = root.objectValue ?: throw TVError.ProtocolViolation("Not a Samsung TV")
            val device = members["device"]?.objectValue ?: throw TVError.ProtocolViolation("Not a Samsung TV")
            if (members["type"]?.stringValue != SMART_TV && device["type"]?.stringValue != SMART_TV) {
                throw TVError.ProtocolViolation("Not a Samsung TV")
            }
            val modelName = device["modelName"]?.stringValue
            val isSupport = members["isSupport"]?.stringValue?.let(::innerObject)
            val power = device["PowerState"]?.stringValue?.lowercase()
            return SamsungDeviceInfo(
                modelYear = modelYear(device["model"]?.stringValue),
                modelName = modelName,
                name = device["name"]?.stringValue,
                deviceId = device["id"]?.stringValue,
                supportsTokenAuth = flag(device["TokenAuthSupport"]) == true,
                powerState = PowerState.entries.firstOrNull { it.wireName == power },
                isFrameTv = flag(device["FrameTVSupport"]),
                supportsTouchPad = isSupport?.let { flag(it["remote_touchPad"]) },
                wakeOnLanAddress = device["wifiMac"]?.stringValue?.let(SamsungWakeOnLan::parseMac),
                isSupport = isSupport,
                unsupportedReason = if (needsEncryptedPairing(modelName)) UnsupportedReason.EncryptedPairing else null,
            )
        }

        /** The object a JSON string holds, read with the same limits; null for anything else. */
        private fun innerObject(text: String): Map<String, JsonValue>? = try {
            JsonValue.parse(SamsungText.utf8(text), LIMITS).objectValue
        } catch (_: TVError) {
            null
        }

        /** A string flag: "true" (any case) is true, any other string false, anything else unknown. */
        fun flag(value: JsonValue?): Boolean? = value?.stringValue?.let { it.lowercase() == "true" }

        /** `16_JAZZL_UHD_BASIC` is 2016: the two ASCII digits before the first underscore. */
        fun modelYear(model: String?): Int? {
            if (model == null || model.length < 3 || model[2] != '_') return null
            val tens = model[0].takeIf { it in '0'..'9' } ?: return null
            val ones = model[1].takeIf { it in '0'..'9' } ?: return null
            return 2_000 + (tens - '0') * 10 + (ones - '0')
        }

        /** 2014-2015 sets have `H` or `J` as the fifth character of the model code (`UE48JU6400`). */
        fun needsEncryptedPairing(modelName: String?): Boolean =
            modelName != null && modelName.length >= 5 && (modelName[4] == 'H' || modelName[4] == 'J')

        /**
         * The lower-cased UUID of `uuid:<uuid>` or a bare UUID (`device.id`), as discovery records it
         * in `TVDevice.hardwareIds` (with the `uuid:` prefix); null for anything else.
         */
        fun uuid(text: String?): String? {
            if (text == null) return null
            var body = SamsungText.trimHorizontalWhitespace(text)
            // Only the ASCII letters of "uuid:" lower-case into it, so the prefix is 5 UTF-16 units.
            if (body.lowercase().startsWith("uuid:")) {
                body = body.substring(5)
            }
            if (body.length !in 8..64 || !body.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == '-' }) {
                return null
            }
            return body.lowercase()
        }
    }
}
