// Ported from ios/Packages/Discovery/Sources/Discovery/Brands/SamsungDeviceInfo.swift.
package app.telemote.discovery

import app.telemote.core.MacAddress

/**
 * What a Samsung TV reports at `GET /api/v2/` on port 8001 (or 8002 over TLS), per
 * docs/protocols/samsung.md §3. Flags are the strings "true"/"false"; a missing key means unknown.
 * The SSID, IP and other personal fields are never read.
 */
internal data class SamsungDeviceInfo(
    val name: String?,
    /** Retail model, for example `QE55Q80TATXXU`. */
    val modelName: String?,
    /** Internal model code, for example `20_NIKEM_UHD`: its first two digits are the model year. */
    val modelCode: String?,
    val modelYear: Int?,
    /** Lower-cased UUID from `device.id`, `duid` or `udn`. */
    val deviceUuid: String?,
    val wifiMac: MacAddress?,
    val supportsTokenAuth: Boolean,
    val powerState: String?,
    val isFrameTv: Boolean?,
    /** `remote_touchPad` from `isSupport` (a JSON document inside a string); null when absent. */
    val hasTouchPad: Boolean?,
) {
    /**
     * 2014-2015 sets and other H and J series models only pair through encrypted PIN pairing, which
     * Telemote does not support (spec §6.1).
     */
    val needsEncryptedPairing: Boolean
        get() {
            val year = modelYear
            if (year != null && year < 2016) return true
            val characters = UnicodeText.characters(modelName ?: return false, limit = 5)
            if (characters.size < 5) return false
            return characters[4] == "H" || characters[4] == "J"
        }

    companion object {
        fun parse(json: ByteArray): SamsungDeviceInfo? {
            val root = JsonValue.decode(json) ?: return null
            if (!root.isObject) return null
            val device = root["device"] ?: JsonValue.Null
            if ((device["type"] ?: root["type"])?.stringValue != "Samsung SmartTV") return null
            val modelCode = DisplayText.clean(device["model"]?.stringValue, maximumLength = 40)
            val isSupport = root["isSupport"]?.stringValue?.let { JsonValue.decode(it) }
            return SamsungDeviceInfo(
                name = DisplayText.clean(device["name"]?.stringValue ?: root["name"]?.stringValue),
                modelName = DisplayText.clean(device["modelName"]?.stringValue, maximumLength = 40),
                modelCode = modelCode,
                modelYear = year(modelCode),
                deviceUuid = listOf(device["id"], device["duid"], device["udn"], root["id"])
                    .firstNotNullOfOrNull { HardwareId.uuidValue(it?.stringValue) },
                wifiMac = device["wifiMac"]?.stringValue?.let(MacAddress::parse),
                supportsTokenAuth = device["TokenAuthSupport"]?.flag ?: false,
                powerState = DisplayText.clean(device["PowerState"]?.stringValue, maximumLength = 20),
                isFrameTv = device["FrameTVSupport"]?.flag,
                hasTouchPad = isSupport?.get("remote_touchPad")?.flag,
            )
        }

        /** `15_HAWKM_UHD_2D` is a 2015 model. */
        fun year(modelCode: String?): Int? {
            if (modelCode == null) return null
            val prefix = UnicodeText.characters(modelCode, limit = 3)
            if (prefix.size != 3 || prefix[2] != "_") return null
            val year = SwiftText.int(prefix[0] + prefix[1]) ?: return null
            return if (year >= 10) 2000 + year else null
        }
    }
}
