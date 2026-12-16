// CEO contract (ADR 0005), ported from ios/Packages/RemoteCore/Sources/RemoteCore/Identity.swift.
// Propose changes through the CEO session.
package app.telemote.core

import java.util.Locale
import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** A stable local identifier for a saved TV. Generated on this device; never sent to the backend. */
@Serializable
@JvmInline
value class DeviceId(val rawValue: String) {
    override fun toString(): String = rawValue

    companion object {
        /** A new random identifier. */
        fun random(): DeviceId = DeviceId(UUID.randomUUID().toString().lowercase(Locale.ROOT))
    }
}

/**
 * The control protocol (adapter family) a TV speaks. Adapters, pairing flows and kill switches are
 * keyed by it. [rawValue] (also the serial name) matches the `killSwitches` keys of the backend
 * config (docs/API.md).
 */
@Serializable
enum class TVProtocol(val rawValue: String) {
    @SerialName("samsung") SamsungTizen("samsung"),
    @SerialName("lg") LgWebOs("lg"),
    @SerialName("roku") RokuEcp("roku"),
    @SerialName("androidtv") AndroidTvRemote("androidtv"),
    @SerialName("firetv") FireTv("firetv"),
    @SerialName("vizio") VizioSmartCast("vizio"),
    @SerialName("sony") SonyBravia("sony"),
    @SerialName("philips") PhilipsJointSpace("philips"),
    @SerialName("dlna") Dlna("dlna"),
    @SerialName("demo") Demo("demo"),
    ;

    companion object {
        fun fromRawValue(value: String): TVProtocol? = entries.firstOrNull { it.rawValue == value }
    }
}

/** A 48-bit hardware address, used only for Wake-on-LAN and de-duplication. Never logged or sent. */
@Serializable(with = MacAddressSerializer::class)
class MacAddress private constructor(private val value: Long) {
    /** The six bytes, most significant first. */
    val bytes: ByteArray
        get() = ByteArray(6) { index -> (value ushr (8 * (5 - index))).toByte() }

    /** `AA:BB:CC:DD:EE:FF`. */
    override fun toString(): String {
        val out = StringBuilder(17)
        for (index in 0 until 6) {
            val byte = ((value ushr (8 * (5 - index))) and 0xFF).toInt()
            if (index > 0) out.append(':')
            out.append(HEX_UPPER[byte ushr 4]).append(HEX_UPPER[byte and 0x0F])
        }
        return out.toString()
    }

    override fun equals(other: Any?): Boolean = other is MacAddress && other.value == value

    override fun hashCode(): Int = value.hashCode()

    companion object {
        private const val HEX_UPPER = "0123456789ABCDEF"

        /** Exactly six bytes, else null. */
        fun of(bytes: ByteArray): MacAddress? {
            if (bytes.size != 6) return null
            var value = 0L
            for (byte in bytes) value = (value shl 8) or (byte.toLong() and 0xFF)
            return MacAddress(value)
        }

        /** Parses `aa:bb:cc:dd:ee:ff`, `AA-BB-CC-DD-EE-FF`, `aabb.ccdd.eeff` or `aabbccddeeff`. */
        fun parse(string: String): MacAddress? {
            var value = 0L
            var digits = 0
            for (char in string) {
                val digit = when (char) {
                    in '0'..'9' -> char - '0'
                    in 'a'..'f' -> char - 'a' + 10
                    in 'A'..'F' -> char - 'A' + 10
                    ':', '-', '.', ' ' -> continue
                    else -> return null
                }
                digits += 1
                if (digits > 12) return null
                value = (value shl 4) or digit.toLong()
            }
            return if (digits == 12) MacAddress(value) else null
        }
    }
}

internal object MacAddressSerializer : KSerializer<MacAddress> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("app.telemote.core.MacAddress", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: MacAddress) = encoder.encodeString(value.toString())

    override fun deserialize(decoder: Decoder): MacAddress =
        MacAddress.parse(decoder.decodeString()) ?: throw SerializationException("Invalid MAC address")
}
