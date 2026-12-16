package app.telemote.protocols.androidtv

import app.telemote.core.Capability

/**
 * Feature bits in `remote_configure.code1` and `remote_set_active.active` (§7.2). The session uses
 * the bits both sides announce; the UI shows only the controls they unlock.
 */
@JvmInline
internal value class RemoteFeatures(val rawValue: Int) {
    operator fun contains(feature: RemoteFeatures): Boolean = rawValue and feature.rawValue == feature.rawValue

    infix fun intersect(other: RemoteFeatures): RemoteFeatures = RemoteFeatures(rawValue and other.rawValue)

    operator fun plus(other: RemoteFeatures): RemoteFeatures = RemoteFeatures(rawValue or other.rawValue)

    fun isEmpty(): Boolean = rawValue == 0

    /**
     * The capabilities these features give. Remote v2 has no app, channel or input lists, no
     * absolute volume and no way to turn on a TV that left the network, so those never appear.
     */
    val capabilities: Set<Capability>
        get() {
            val result = LinkedHashSet<Capability>()
            if (KEY in this) result += KEY_CAPABILITIES
            if (IME in this) result += Capability.Keyboard
            if (APP_LINK in this) {
                result += Capability.AppLaunch
                result += Capability.DeepLink
            }
            return result
        }

    override fun toString(): String = "RemoteFeatures($rawValue)"

    companion object {
        val NONE = RemoteFeatures(0)
        val PING = RemoteFeatures(1)
        val KEY = RemoteFeatures(2)
        val IME = RemoteFeatures(4)
        val VOICE = RemoteFeatures(8)
        val UNKNOWN_1 = RemoteFeatures(16)
        val POWER = RemoteFeatures(32)
        val VOLUME = RemoteFeatures(64)
        val APP_LINK = RemoteFeatures(512)

        /**
         * What Telemote asks for: 615, as tronikos does. VOICE (8) stays off until the app streams
         * microphone audio (§8).
         */
        val REQUESTED = PING + KEY + IME + POWER + VOLUME + APP_LINK

        /**
         * Controls that need only key events (§7.4). Volume and power change through keys; levels
         * and the power state are reports from the TV (§7.7).
         */
        private val KEY_CAPABILITIES: Set<Capability> = setOf(
            Capability.Dpad,
            Capability.Touchpad,
            Capability.Volume,
            Capability.Mute,
            Capability.Channel,
            Capability.Power,
            Capability.NumberPad,
            Capability.MediaTransport,
            Capability.ColorKeys,
            Capability.Gamepad,
        )
    }
}
