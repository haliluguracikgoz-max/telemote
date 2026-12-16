// Ported from ios/Packages/Discovery/Sources/Discovery/Brands/RokuDeviceInfo.swift.
package app.telemote.discovery

import app.telemote.core.MacAddress

/**
 * What a Roku device reports at `GET /query/device-info` on port 8060 (docs/protocols/roku.md). Text
 * is trimmed and empty means missing, the first of a repeated element wins, unknown elements are
 * ignored and booleans are `true`/`false` in any case.
 */
internal data class RokuDeviceInfo(
    val serialNumber: String?,
    val deviceId: String?,
    val udn: String?,
    val vendorName: String?,
    val modelName: String?,
    val modelNumber: String?,
    /**
     * The first non-empty of user-device-name, friendly-device-name, default-device-name,
     * friendly-model-name and model-name, else "Roku".
     */
    val displayName: String,
    /** The room the user set on the device. */
    val userDeviceLocation: String?,
    val isTv: Boolean,
    val softwareVersion: String?,
    val networkType: String?,
    val wifiMac: MacAddress?,
    val ethernetMac: MacAddress?,
    val powerMode: String?,
    /** `enabled`, `limited`, `permissive` or `default`, lower-cased. */
    val ecpSettingMode: String?,
    val supportsWakeOnWlan: Boolean,
    val supportsTvPowerControl: Boolean?,
) {
    val isPoweredOn: Boolean get() = powerMode == "PowerOn"

    /** The MAC address to wake the device with: Ethernet when it is wired, else Wi-Fi. */
    val wakeMac: MacAddress?
        get() = if (networkType?.lowercase() == "ethernet") ethernetMac ?: wifiMac else wifiMac ?: ethernetMac

    companion object {
        private val NAME_ELEMENTS = listOf(
            "user-device-name", "friendly-device-name", "default-device-name", "friendly-model-name", "model-name",
        )

        fun parse(xml: ByteArray): RokuDeviceInfo? {
            val root = XmlTree.parseOrNull(xml) ?: return null
            if (root.name != "device-info") return null
            return RokuDeviceInfo(
                serialNumber = DisplayText.clean(root.value("serial-number"), maximumLength = 64),
                deviceId = DisplayText.clean(root.value("device-id"), maximumLength = 64),
                udn = DisplayText.clean(root.value("udn"), maximumLength = 64),
                vendorName = DisplayText.clean(root.value("vendor-name")),
                modelName = DisplayText.clean(root.value("model-name")),
                modelNumber = DisplayText.clean(root.value("model-number"), maximumLength = 64),
                displayName = NAME_ELEMENTS.firstNotNullOfOrNull { DisplayText.clean(root.value(it)) } ?: "Roku",
                userDeviceLocation = DisplayText.clean(root.value("user-device-location")),
                isTv = flag(root.value("is-tv")) ?: false,
                softwareVersion = DisplayText.clean(root.value("software-version"), maximumLength = 64),
                networkType = DisplayText.clean(root.value("network-type"), maximumLength = 64),
                wifiMac = root.value("wifi-mac")?.let(MacAddress::parse),
                ethernetMac = root.value("ethernet-mac")?.let(MacAddress::parse),
                powerMode = DisplayText.clean(root.value("power-mode"), maximumLength = 64),
                ecpSettingMode = DisplayText.clean(root.value("ecp-setting-mode"), maximumLength = 64)?.lowercase(),
                supportsWakeOnWlan = flag(root.value("supports-wake-on-wlan")) ?: false,
                supportsTvPowerControl = flag(root.value("supports-tv-power-control")),
            )
        }

        fun flag(text: String?): Boolean? = when (text?.lowercase()) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }
}
