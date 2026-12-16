// Ported from ios/Packages/Protocols/Sources/LGWebOS/LGLink.swift.
package app.telemote.protocols.lg

import app.telemote.core.Capability
import app.telemote.core.DeviceCredentials
import app.telemote.core.MacAddress
import app.telemote.core.RemoteKey
import app.telemote.core.TVApp
import app.telemote.core.TVDevice
import app.telemote.protocols.support.KeepAliveSupervisor
import app.telemote.protocols.support.PendingReplies
import app.telemote.transport.WebSocketConnection
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/**
 * One connection to the TV: the main socket and what the controller learned on it. Only the
 * controller's thread touches it, except [model] and [macAddresses], which
 * [LgController.refreshedDevice] reads from any thread.
 */
internal class LgLink(
    val id: Int,
    val connection: WebSocketConnection,
    val endpoint: LgEndpoint,
    scope: CoroutineScope,
    timeSource: TimeSource.WithComparableMarks,
) {
    val replies: PendingReplies<String, SsapInbound> = PendingReplies(scope, timeSource)
    var receiveJob: Job? = null
    var keepAlive: KeepAliveSupervisor? = null

    /** What the store holds for this TV, kept current as the controller saves. */
    var credentials: DeviceCredentials = DeviceCredentials()
    var hello: LgHelloInfo = LgHelloInfo()
    var services: Set<String> = emptySet()

    /** Subscription ids and what each follows. */
    val subscriptions: MutableMap<String, LgSubscription> = HashMap()
    var observesKeyboard: Boolean = false
    var pointer: WebSocketConnection? = null
    var pointerJob: Job? = null

    /** Counts pointer sockets, so the end of a closed one never clears its replacement. */
    var pointerGeneration: Int = 0

    /**
     * A pointer socket opened on this connection: buttons and the pointer work, and the socket is
     * reopened on demand after a close.
     */
    var pointerAvailable: Boolean = false

    /** The TV refused the pointer socket (a permission the manifest lacks): not asked again. */
    var pointerRefused: Boolean = false
    val pointerRemainder: LgPointerRemainder = LgPointerRemainder()
    var powerState: LgPowerState? = null
    var volume: LgVolumeStatus? = null
    var foregroundAppId: String? = null
    var isTextInputFocused: Boolean = false
    var apps: List<TVApp>? = null
    var inputs: List<LgInput>? = null

    /** Wake-on-LAN addresses: the stored ones, then what `getinfo` reports. */
    @Volatile var macAddresses: List<MacAddress> = emptyList()

    /** The model name from `getSystemInfo`, for the device record. */
    @Volatile var model: String? = null

    /** The screen was turned off through this connection (webOS 4.x reports no power state). */
    var screenTurnedOff: Boolean = false

    /** webOS 4.x: the screen service is `com.webos.service.tv.power`. */
    var usesLegacyScreenService: Boolean = false

    /** How [key] reaches this TV; null when it cannot. */
    fun route(key: RemoteKey): LgKeyRoute? =
        LgKeyMap.route(key, pointer = pointerAvailable, services = services, releaseMajor = hello.releaseMajor)

    companion object {
        /** Waiter keys of the handshake. Request ids are numbers, so they never collide with these. */
        const val HELLO_ID: String = "hello"
        const val REGISTER_ID: String = "register_0"

        /** The final frame of registration (`registered` or an error), after a PROMPT acknowledgement. */
        const val REGISTER_RESULT_KEY: String = "register_0/result"
    }
}

/**
 * Capabilities and keys from what the TV answered (capability-driven UI: nothing is reported that
 * the TV did not confirm).
 */
internal object LgCapabilities {
    fun capabilities(link: LgLink, device: TVDevice): Set<Capability> {
        val result = mutableSetOf(Capability.Volume, Capability.Mute, Capability.Power, Capability.Keyboard)
        result.addAll(keyCapabilities(link))
        result.addAll(contentCapabilities(link))
        if (link.volume?.acceptsLevel == true) {
            result.add(Capability.AbsoluteVolume)
        }
        if ((link.hello.releaseMajor ?: 0) >= 4) {
            result.add(Capability.ScreenOff)
        }
        // The session manager wakes a sleeping TV with `device.macAddress` only.
        if (device.macAddress != null) {
            result.add(Capability.PowerOn)
        }
        return result
    }

    /** Keys the TV accepts. None is holdable: SSAP has no press-and-hold. */
    fun keys(link: LgLink, capabilities: Set<Capability>): Set<RemoteKey> {
        val keys = RemoteKey.entries.filterTo(mutableSetOf()) { link.route(it) != null }
        if (Capability.PowerOn !in capabilities) {
            keys.remove(RemoteKey.PowerOn)
        }
        return keys
    }

    private fun keyCapabilities(link: LgLink): Set<Capability> {
        if (link.pointerAvailable) {
            return setOf(
                Capability.Dpad,
                Capability.NumberPad,
                Capability.MediaTransport,
                Capability.ColorKeys,
                Capability.Channel,
                Capability.Pointer,
                Capability.Touchpad,
            )
        }
        val result = mutableSetOf<Capability>()
        if ("tv" in link.services) {
            result.add(Capability.Channel)
        }
        if ("media.controls" in link.services) {
            result.add(Capability.MediaTransport)
        }
        return result
    }

    private fun contentCapabilities(link: LgLink): Set<Capability> {
        val result = mutableSetOf<Capability>()
        val apps = link.apps
        if (apps != null) {
            result.addAll(listOf(Capability.AppList, Capability.AppLaunch, Capability.DeepLink))
            if (apps.any { it.iconUrl != null }) {
                result.add(Capability.AppIcons)
            }
        }
        if (link.inputs != null) {
            result.addAll(listOf(Capability.InputList, Capability.InputSwitch))
        }
        // getChannelList closes the socket on a TV without tuned channels: only in Live TV.
        if (link.foregroundAppId == LgForegroundApp.LIVE_TV && "tv" in link.services) {
            result.add(Capability.ChannelList)
        }
        return result
    }
}
