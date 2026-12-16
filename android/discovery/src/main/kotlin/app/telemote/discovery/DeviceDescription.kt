// Ported from ios/Packages/Discovery/Sources/Discovery/SSDP/DeviceDescription.swift.
package app.telemote.discovery

/** The root device of a UPnP device description (the XML at an SSDP LOCATION). */
internal data class DeviceDescription(
    val deviceType: String?,
    val friendlyName: String?,
    val manufacturer: String?,
    val modelName: String?,
    val modelNumber: String?,
    val serialNumber: String?,
    /** `uuid:<uuid>` as written. */
    val udn: String?,
    /** Service types of the root device and its embedded devices (first 64). */
    val serviceTypes: List<String>,
) {
    /** True for a Roku device (it serves the ECP service). */
    val isRokuEcp: Boolean
        get() = serviceTypes.contains(ROKU_ECP_SERVICE) || deviceType?.startsWith("urn:roku-com:device:") == true

    companion object {
        /** Descriptions longer than this are not fetched in full. */
        const val MAXIMUM_BYTES = 131_072
        const val ROKU_ECP_SERVICE = "urn:roku-com:service:ecp:1"

        fun parse(xml: ByteArray): DeviceDescription? {
            val root = XmlTree.parseOrNull(xml) ?: return null
            if (root.localName != "root") return null
            val device = root.child("device") ?: return null
            return DeviceDescription(
                deviceType = device.value("deviceType"),
                friendlyName = DisplayText.clean(device.value("friendlyName")),
                manufacturer = DisplayText.clean(device.value("manufacturer")),
                modelName = DisplayText.clean(device.value("modelName")),
                modelNumber = DisplayText.clean(device.value("modelNumber"), maximumLength = 64),
                serialNumber = DisplayText.clean(device.value("serialNumber"), maximumLength = 64),
                udn = device.value("UDN"),
                serviceTypes = collectServiceTypes(device),
            )
        }

        private fun collectServiceTypes(device: XmlNode): List<String> {
            val devices = ArrayList<XmlNode>()
            devices.add(device)
            device.child("deviceList")?.let { devices += it.children(named = "device").take(16) }
            val types = ArrayList<String>()
            for (node in devices) {
                for (service in node.child("serviceList")?.children(named = "service").orEmpty()) {
                    val type = service.value("serviceType") ?: continue
                    if (types.size < 64) types.add(type)
                }
            }
            return types
        }
    }
}
