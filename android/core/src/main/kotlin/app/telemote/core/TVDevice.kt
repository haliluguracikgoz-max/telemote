// CEO contract (ADR 0005), ported from ios/Packages/RemoteCore/Sources/RemoteCore/TVDevice.swift.
// Propose changes through the CEO session.
package app.telemote.core

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive

/**
 * A TV the user saved (or the virtual Demo TV). Secrets never live here: they are in the
 * [CredentialStore]. Names come from the TV itself (data, not localized text).
 *
 * Decoding is lenient where a stored TV could otherwise be lost: capabilities and keys this version
 * does not know are dropped, and a missing or damaged list decodes as empty.
 */
@Serializable
data class TVDevice(
    val id: DeviceId = DeviceId.random(),
    val tvProtocol: TVProtocol,
    /** Manufacturer as reported by the TV (for example "Sony" for a Google TV set), plain text. */
    val manufacturer: String? = null,
    val model: String? = null,
    /** Friendly name reported by the TV. */
    val name: String,
    /** The user's own name for this TV, if they renamed it. */
    val customName: String? = null,
    /** IPv4 or IPv6 literal (preferred) or host name. */
    val host: String,
    /** A non-default control port, when discovery found one. */
    val port: Int? = null,
    val macAddress: MacAddress? = null,
    val room: String? = null,
    /** Capabilities seen at the last successful connection (the live ones come from the controller). */
    @Serializable(with = CapabilitySetSerializer::class)
    val capabilities: Set<Capability> = emptySet(),
    /** Keys the TV reported at the last successful connection (the live set is [ControllerState.supportedKeys]). */
    @Serializable(with = RemoteKeySetSerializer::class)
    val supportedKeys: Set<RemoteKey> = emptySet(),
    /** When the TV last answered, in milliseconds since the Unix epoch. */
    val lastSeenEpochMillis: Long? = null,
    /** Hardware identifiers (UPnP UUID, serial) used only to de-duplicate discovery results. */
    val hardwareIds: Set<String> = emptySet(),
) {
    /** The name to show: the user's own name, else the TV's. */
    val displayName: String get() = customName ?: name
}

/**
 * A feature a connected TV supports. The UI shows a control only when the active TV reports the
 * capability it needs: never a disabled or broken control (capability-driven UI).
 */
@Serializable
enum class Capability {
    @SerialName("dpad") Dpad,

    /** Relative volume up and down. */
    @SerialName("volume") Volume,

    /** Setting a volume level from 0 to 100. */
    @SerialName("absoluteVolume") AbsoluteVolume,
    @SerialName("mute") Mute,
    @SerialName("channel") Channel,

    /** Power off (or toggle, where the TV supports it). */
    @SerialName("power") Power,

    /** Power on through Wake-on-LAN or a protocol command. */
    @SerialName("powerOn") PowerOn,
    @SerialName("numberPad") NumberPad,
    @SerialName("mediaTransport") MediaTransport,
    @SerialName("colorKeys") ColorKeys,

    /** Text input into the TV's focused field. */
    @SerialName("keyboard") Keyboard,

    /** Swipe gestures mapped to the d-pad. */
    @SerialName("touchpad") Touchpad,

    /** A relative pointer (LG Magic Remote style). */
    @SerialName("pointer") Pointer,
    @SerialName("voiceSearch") VoiceSearch,
    @SerialName("appList") AppList,
    @SerialName("appLaunch") AppLaunch,
    @SerialName("appIcons") AppIcons,
    @SerialName("deepLink") DeepLink,
    @SerialName("channelList") ChannelList,
    @SerialName("inputList") InputList,
    @SerialName("inputSwitch") InputSwitch,
    @SerialName("screenOff") ScreenOff,
    @SerialName("casting") Casting,
    @SerialName("mirroring") Mirroring,
    @SerialName("gamepad") Gamepad,
}

/** An app installed on the TV. */
@Serializable
data class TVApp(val id: String, val name: String, val iconUrl: String? = null)

/** A TV input (HDMI, tuner...). The user may rename inputs in the app ("PlayStation"). */
@Serializable
data class TVInput(val id: String, val name: String)

/** A broadcast channel. */
@Serializable
data class TVChannel(val id: String, val number: String? = null, val name: String? = null)

/**
 * A set of enum values stored by serial name. In JSON, names this version does not know are
 * dropped and anything that is not an array decodes as an empty set.
 */
abstract class LenientEnumSetSerializer<E : Enum<E>>(
    private val entries: List<E>,
    elementSerializer: KSerializer<E>,
) : KSerializer<Set<E>> {
    private val delegate = SetSerializer(elementSerializer)
    private val bySerialName: Map<String, E> =
        entries.associateBy { elementSerializer.descriptor.getElementName(it.ordinal) }

    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: Set<E>) = delegate.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): Set<E> {
        val json = decoder as? JsonDecoder ?: return delegate.deserialize(decoder)
        val array = json.decodeJsonElement() as? JsonArray ?: return emptySet()
        return array.mapNotNullTo(LinkedHashSet()) { element ->
            (element as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(bySerialName::get)
        }
    }
}

object RemoteKeySetSerializer : LenientEnumSetSerializer<RemoteKey>(RemoteKey.entries, RemoteKey.serializer())

object CapabilitySetSerializer : LenientEnumSetSerializer<Capability>(Capability.entries, Capability.serializer())
