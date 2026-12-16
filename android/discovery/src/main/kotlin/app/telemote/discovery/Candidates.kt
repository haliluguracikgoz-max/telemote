// Ported from ios/Packages/Discovery/Sources/Discovery/Brands/Candidates.swift.
package app.telemote.discovery

import app.telemote.core.Capability
import app.telemote.core.MacAddress
import app.telemote.core.TVProtocol

/** One finding about a TV from one strategy, before merging. */
internal data class DeviceCandidate(
    val tvProtocol: TVProtocol,
    val host: String,
    val port: Int? = null,
    val name: RankedName? = null,
    val manufacturer: String? = null,
    val model: String? = null,
    val macAddress: MacAddress? = null,
    val hardwareIds: Set<String> = emptySet(),
    val room: String? = null,
    val capabilities: Set<Capability>,
    /** Null when this finding says nothing about support; the latest non-null value wins. */
    val support: TVSupport? = null,
    val source: DiscoverySource,
)

/**
 * A first guess at what a TV supports, from its protocol and what discovery learned. The live
 * capabilities come from the controller once connected.
 */
internal object CapabilityGuess {
    fun samsung(hasTouchPad: Boolean?, hasMac: Boolean): Set<Capability> {
        val capabilities = linkedSetOf(
            Capability.Dpad, Capability.Volume, Capability.Mute, Capability.Channel, Capability.Power,
            Capability.NumberPad, Capability.MediaTransport, Capability.ColorKeys, Capability.Keyboard,
            Capability.AppList, Capability.AppLaunch,
        )
        if (hasTouchPad == true) capabilities.add(Capability.Touchpad)
        if (hasMac) capabilities.add(Capability.PowerOn)
        return capabilities
    }

    fun lg(hasMac: Boolean): Set<Capability> {
        val capabilities = linkedSetOf(
            Capability.Dpad, Capability.Volume, Capability.AbsoluteVolume, Capability.Mute, Capability.Channel,
            Capability.Power, Capability.NumberPad, Capability.MediaTransport, Capability.ColorKeys,
            Capability.Keyboard, Capability.Pointer, Capability.AppList, Capability.AppLaunch, Capability.InputList,
            Capability.InputSwitch, Capability.ChannelList,
        )
        if (hasMac) capabilities.add(Capability.PowerOn)
        return capabilities
    }

    fun roku(isTv: Boolean): Set<Capability> {
        val capabilities = linkedSetOf(
            Capability.Dpad, Capability.MediaTransport, Capability.Keyboard, Capability.AppList,
            Capability.AppLaunch, Capability.AppIcons, Capability.DeepLink,
        )
        if (isTv) {
            capabilities += listOf(
                Capability.Volume, Capability.Mute, Capability.Power, Capability.PowerOn, Capability.Channel,
                Capability.InputSwitch,
            )
        }
        return capabilities
    }

    val ANDROID_TV: Set<Capability> = setOf(
        Capability.Dpad, Capability.Volume, Capability.Mute, Capability.Power, Capability.MediaTransport,
        Capability.NumberPad, Capability.Keyboard, Capability.DeepLink, Capability.Channel,
    )
}

/** Builds candidates from what each strategy learned. */
internal object CandidateFactory {
    fun samsung(info: SamsungDeviceInfo, host: String): DeviceCandidate = DeviceCandidate(
        tvProtocol = TVProtocol.SamsungTizen,
        host = host,
        name = RankedName.of(info.name, RankedName.Rank.DeviceApi) ?: RankedName.of(info.modelName, RankedName.Rank.Model),
        manufacturer = "Samsung",
        model = info.modelName,
        macAddress = info.wifiMac,
        hardwareIds = info.deviceUuid?.let { setOf(HardwareId.uuid(it)) }.orEmpty(),
        capabilities = CapabilityGuess.samsung(hasTouchPad = info.hasTouchPad, hasMac = info.wifiMac != null),
        support = if (info.needsEncryptedPairing) {
            TVSupport.Unsupported(UnsupportedReason.EncryptedPairing)
        } else {
            TVSupport.Supported
        },
        source = DiscoverySource.UnicastProbe,
    )

    fun roku(info: RokuDeviceInfo, host: String): DeviceCandidate {
        val ids = LinkedHashSet<String>()
        info.serialNumber?.let { ids.add(HardwareId.serial(it)) }
        HardwareId.uuidValue(info.udn)?.let { ids.add(HardwareId.uuid(it)) }
        listOfNotNull(info.wifiMac, info.ethernetMac).forEach { ids.add(HardwareId.mac(it)) }
        return DeviceCandidate(
            tvProtocol = TVProtocol.RokuEcp,
            host = host,
            name = RankedName.of(info.displayName, RankedName.Rank.DeviceApi),
            manufacturer = info.vendorName,
            model = info.modelName,
            macAddress = info.wakeMac,
            hardwareIds = ids,
            room = info.userDeviceLocation,
            capabilities = CapabilityGuess.roku(isTv = info.isTv),
            support = TVSupport.Supported,
            source = DiscoverySource.UnicastProbe,
        )
    }

    /** A Roku identified by its HTTP server but without device details (ECP disabled or refused). */
    fun roku(host: String, support: TVSupport?): DeviceCandidate = DeviceCandidate(
        tvProtocol = TVProtocol.RokuEcp,
        host = host,
        capabilities = CapabilityGuess.roku(isTv = false),
        support = support,
        source = DiscoverySource.UnicastProbe,
    )

    /** A Roku that answered `ST: roku:ecp`. Whether it is a TV is only known from device-info. */
    fun roku(advertisement: SsdpAdvertisement): DeviceCandidate {
        val ids = LinkedHashSet<String>()
        advertisement.rokuSerial?.let { ids.add(HardwareId.serial(it)) }
        advertisement.wakeup?.macAddress?.let { ids.add(HardwareId.mac(it)) }
        return DeviceCandidate(
            tvProtocol = TVProtocol.RokuEcp,
            host = advertisement.host,
            macAddress = advertisement.wakeup?.macAddress,
            hardwareIds = ids,
            capabilities = CapabilityGuess.roku(isTv = false),
            source = DiscoverySource.Ssdp,
        )
    }

    fun lg(hello: LgHandshake.Hello, modelName: String?, host: String): DeviceCandidate = DeviceCandidate(
        tvProtocol = TVProtocol.LgWebOs,
        host = host,
        name = RankedName.of(modelName, RankedName.Rank.Model),
        manufacturer = "LG",
        model = modelName,
        hardwareIds = hello.deviceUuid?.let { setOf(HardwareId.uuid(it)) }.orEmpty(),
        capabilities = CapabilityGuess.lg(hasMac = false),
        support = TVSupport.Supported,
        source = DiscoverySource.UnicastProbe,
    )

    /** An LG TV that answered the second-screen search target. */
    fun lg(advertisement: SsdpAdvertisement): DeviceCandidate = DeviceCandidate(
        tvProtocol = TVProtocol.LgWebOs,
        host = advertisement.host,
        name = RankedName.of(advertisement.lgDeviceName, RankedName.Rank.Announced),
        manufacturer = "LG",
        hardwareIds = advertisement.deviceUuid?.let { setOf(HardwareId.uuid(it)) }.orEmpty(),
        capabilities = CapabilityGuess.lg(hasMac = false),
        source = DiscoverySource.Ssdp,
    )

    fun androidTv(host: String, name: RankedName?, bluetoothMac: MacAddress?, source: DiscoverySource): DeviceCandidate =
        DeviceCandidate(
            tvProtocol = TVProtocol.AndroidTvRemote,
            host = host,
            name = name,
            hardwareIds = bluetoothMac?.let { setOf(HardwareId.bluetooth(it)) }.orEmpty(),
            capabilities = CapabilityGuess.ANDROID_TV,
            source = source,
        )
}
