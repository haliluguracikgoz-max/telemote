// Ported from ios/Packages/Protocols/Sources/RokuECP/ECPModels.swift.
package app.telemote.protocols.roku

import app.telemote.core.MacAddress

/**
 * The fields of `GET /query/device-info` the adapter uses (docs/protocols/roku.md section 5.2).
 * The identifiers (serial number, device id, UDN, MAC addresses, names, location) never leave the
 * phone: [toString] redacts them.
 */
data class RokuDeviceInfo(
    val serialNumber: String? = null,
    val deviceId: String? = null,
    val udn: String? = null,
    val vendorName: String? = null,
    val modelName: String? = null,
    val modelNumber: String? = null,
    /**
     * The first non-empty of `user-device-name`, `friendly-device-name`, `default-device-name`,
     * `friendly-model-name` and `model-name`, else "Roku".
     */
    val displayName: String = "Roku",
    val userDeviceLocation: String? = null,
    val isTv: Boolean = false,
    val softwareVersion: String? = null,
    val softwareBuild: String? = null,
    val networkType: String? = null,
    /** Lowercase `aa:bb:cc:dd:ee:ff`. */
    val wifiMac: String? = null,
    /** Lowercase `aa:bb:cc:dd:ee:ff`. */
    val ethernetMac: String? = null,
    /**
     * As sent: `PowerOn`, `Ready` (standby with the network up), `PowerOff`; anything other than
     * `PowerOn` means the TV is not on.
     */
    val powerMode: String? = null,
    val isPoweredOn: Boolean = false,
    /** `ecp-setting-mode`, lowercased; null on firmware without the field (Roku OS 14.1.4). */
    val ecpSettingMode: String? = null,
    val supportsWakeOnWlan: Boolean = false,
    val supportsFindRemote: Boolean = false,
    /** Roku OS 15.0+ streaming players: TV power control over HDMI-CEC is on. Null when absent. */
    val supportsTvPowerControl: Boolean? = null,
    /** Roku OS 15.0+ streaming players: TV volume control over HDMI-CEC is on. Null when absent. */
    val supportsAudioVolumeControl: Boolean? = null,
) {
    /** The "Control by mobile apps" mode device-info reports ([RokuControlMode.Unknown] without the field). */
    val controlMode: RokuControlMode get() = RokuControlMode.of(ecpSettingMode)

    /** The MAC address of the interface the device uses now (Wake-on-LAN), else the other one. */
    val activeMacAddress: MacAddress?
        get() {
            val candidates = if (networkType?.lowercase() == "ethernet") {
                listOf(ethernetMac, wifiMac)
            } else {
                listOf(wifiMac, ethernetMac)
            }
            return candidates.firstNotNullOfOrNull { candidate -> candidate?.let { MacAddress.parse(it) } }
        }

    /** True when `software-version` is at least `major.minor`. */
    fun isSoftwareVersionAtLeast(major: Int, minor: Int): Boolean {
        val parts = (softwareVersion ?: "").split('.').filter { it.isNotEmpty() }.map { versionNumber(it) ?: 0 }
        val first = parts.firstOrNull() ?: return false
        val second = parts.getOrElse(1) { 0 }
        return first > major || (first == major && second >= minor)
    }

    override fun toString(): String =
        "RokuDeviceInfo(model: ${modelName ?: "null"}, software: ${softwareVersion ?: "null"}, isTv: $isTv, " +
            "power: ${powerMode ?: "null"}, mode: ${ecpSettingMode ?: "null"}, identifiers: <redacted>)"

    private companion object {
        /** An optionally signed run of ASCII digits, as Swift's `Int(_:)` reads it; null otherwise. */
        fun versionNumber(text: String): Int? {
            val digits = if (text.startsWith("+") || text.startsWith("-")) text.substring(1) else text
            if (digits.isEmpty() || digits.any { it !in '0'..'9' }) {
                return null
            }
            return text.toIntOrNull()
        }
    }
}

/** Roku OS 14.1+ "Control by mobile apps" (docs/protocols/roku.md section 4). */
enum class RokuControlMode {
    /** Not reported by the firmware and not settled by a probe or a refusal yet. */
    Unknown,
    Enabled,

    /** Like Enabled, and also accepts requests from outside the local network. */
    Permissive,

    /** The default since Roku OS 14.1: only device-info and active-app answer (observed). */
    Limited,

    /** Every ECP request answers 401. */
    Disabled,
    ;

    /** Keys, text entry, icons and the app list are refused. */
    val refusesControl: Boolean get() = this == Limited || this == Disabled

    companion object {
        /**
         * The mode for an `ecp-setting-mode` value. `default` was never observed and counts as
         * Enabled; values this version does not know are [Unknown], so the adapter probes.
         */
        fun of(settingValue: String?): RokuControlMode = when ((settingValue ?: "").lowercase()) {
            "enabled", "default" -> Enabled
            "permissive" -> Permissive
            "limited" -> Limited
            "disabled" -> Disabled
            else -> Unknown
        }
    }
}

/** An entry of `GET /query/apps`: an app (`type` `appl`) or, on Roku TVs, an input (`tvin`). */
internal data class RokuApp(val id: String, val name: String, val type: String? = null) {
    /** A Roku TV input (`tvinput.hdmi1`, `tvinput.dtv`...), listed together with the apps. */
    val isInput: Boolean get() = type == "tvin"
}

/** `GET /query/active-app`. The home screen is an app element without an id. */
data class RokuActiveApp(
    val appId: String?,
    val name: String?,
    val type: String?,
    val isHome: Boolean,
    val screensaverActive: Boolean,
)

/** `GET /query/media-player`: what the foreground app is playing. */
data class RokuMediaPlayer(
    val state: State,
    val error: Boolean,
    val appId: String?,
    val positionMs: Long?,
    val durationMs: Long?,
    val isLive: Boolean,
) {
    enum class State(val rawValue: String) {
        /** No media player (`none`). */
        Inactive("none"),
        Close("close"),
        Open("open"),
        Startup("startup"),
        Buffer("buffer"),
        Play("play"),
        Pause("pause"),
        Stop("stop"),
        Finished("finished"),
        Error("error"),

        /** A state this version does not know. */
        Unknown("unknown"),
        ;

        companion object {
            fun of(rawValue: String): State? = entries.firstOrNull { it.rawValue == rawValue }
        }
    }
}

/** A channel of `GET /query/tv-channels` (Roku TVs). */
internal data class RokuTVChannel(val number: String, val name: String?, val userHidden: Boolean)

/** `GET /query/tv-active-channel` (Roku TVs). */
internal data class RokuTVActiveChannel(
    val number: String,
    val name: String?,
    val activeInput: Boolean,
    val programTitle: String?,
)

/** `GET /query/audio-device` (Roku OS 16.1+): the device-wide level and mute. */
internal data class RokuAudioDevice(val volume: Int?, val muted: Boolean?)

/** `GET /`: the UPnP root description at the SSDP `LOCATION`. */
internal data class RokuRootDescription(
    val isRokuEcp: Boolean,
    val friendlyName: String?,
    val manufacturer: String?,
    val modelName: String?,
    val serialNumber: String?,
    val udn: String?,
)
