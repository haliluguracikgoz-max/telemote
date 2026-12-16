package app.telemote.features.onboarding.discovery

import app.telemote.core.DeviceId
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import java.text.BreakIterator

/** What happens when the user connects to a TV, shown as a short hint under its name. */
enum class PairingHint {
    /** Samsung and LG: the user confirms a prompt on the TV. */
    ConfirmOnTv,

    /** Android TV and Google TV, and the PIN brands: the user types a code the TV shows. */
    CodeOnTv,

    /** Roku: there is no pairing step. */
    NoPairing,
    ;

    companion object {
        /** The hint for a protocol; null for protocols that are not paired (DLNA, the Demo TV). */
        fun of(tvProtocol: TVProtocol): PairingHint? = when (tvProtocol) {
            TVProtocol.SamsungTizen, TVProtocol.LgWebOs -> ConfirmOnTv
            TVProtocol.AndroidTvRemote,
            TVProtocol.FireTv,
            TVProtocol.VizioSmartCast,
            TVProtocol.SonyBravia,
            TVProtocol.PhilipsJointSpace,
            -> CodeOnTv
            TVProtocol.RokuEcp -> NoPairing
            TVProtocol.Dlna, TVProtocol.Demo -> null
        }
    }
}

/**
 * Brand names as plain text: trademarks, never logos, written the same way in every language (like
 * the names TVs report about themselves), so they are data rather than localized copy.
 */
object TVBrandName {
    /** The brand names a protocol family stands for, in display order. */
    fun names(tvProtocol: TVProtocol): List<String> = when (tvProtocol) {
        TVProtocol.SamsungTizen -> listOf("Samsung")
        TVProtocol.LgWebOs -> listOf("LG")
        TVProtocol.RokuEcp -> listOf("Roku")
        TVProtocol.AndroidTvRemote -> listOf("Android TV", "Google TV")
        TVProtocol.FireTv -> listOf("Fire TV")
        TVProtocol.VizioSmartCast -> listOf("Vizio")
        TVProtocol.SonyBravia -> listOf("Sony")
        TVProtocol.PhilipsJointSpace -> listOf("Philips")
        TVProtocol.Dlna, TVProtocol.Demo -> emptyList()
    }
}

/**
 * One TV in the discovery list: the device plus what the row shows. Texts come from the TV itself,
 * so they are cleaned (control and bidi override characters removed, length capped) before they
 * reach the screen.
 */
data class DiscoveredTV(val device: TVDevice) {
    /** The TV's own name (or the user's name for it); never empty. */
    val name: String

    /**
     * The maker, as plain text: the protocol's brand for Samsung and LG, otherwise what the TV reports
     * (Roku and Android TV sets come from many makers).
     */
    val brand: String? = brandOf(device)

    /** The model, when the TV reports one that differs from its name. */
    val model: String?

    val hint: PairingHint? = PairingHint.of(device.tvProtocol)

    val id: DeviceId get() = device.id
    val host: String get() = device.host
    val tvProtocol: TVProtocol get() = device.tvProtocol

    init {
        val model = cleaned(device.model)
        val name = cleaned(device.displayName) ?: model ?: brand ?: device.host
        this.name = name
        this.model = if (model == name) null else model
    }

    companion object {
        /** The longest name, brand or model a row shows, in characters as people see them. */
        const val MAXIMUM_TEXT_LENGTH = 80

        internal fun brandOf(device: TVDevice): String? {
            val family = TVBrandName.names(device.tvProtocol).firstOrNull()
            return when (device.tvProtocol) {
                TVProtocol.SamsungTizen, TVProtocol.LgWebOs -> family
                else -> cleaned(device.manufacturer) ?: family
            }
        }

        /**
         * Display text from a TV: control characters become spaces, bidi embedding, override and
         * isolate characters are dropped (they could disguise a name), whitespace is trimmed and the
         * length capped. Null when nothing is left.
         */
        internal fun cleaned(text: String?): String? {
            if (text == null) return null
            val builder = StringBuilder(text.length)
            var index = 0
            while (index < text.length) {
                val codePoint = text.codePointAt(index)
                index += Character.charCount(codePoint)
                when {
                    Character.getType(codePoint) == Character.CONTROL.toInt() -> builder.append(' ')
                    isBidiControl(codePoint) -> Unit
                    else -> builder.appendCodePoint(codePoint)
                }
            }
            val trimmed = builder.toString().trim()
            if (trimmed.isEmpty()) return null
            return prefix(trimmed, MAXIMUM_TEXT_LENGTH)
        }

        private fun isBidiControl(codePoint: Int): Boolean =
            codePoint in 0x202A..0x202E || codePoint in 0x2066..0x2069

        /** The first [count] user-perceived characters, so no letter or emoji is cut in half. */
        private fun prefix(text: String, count: Int): String {
            val characters = BreakIterator.getCharacterInstance()
            characters.setText(text)
            var end = 0
            repeat(count) {
                val next = characters.next()
                if (next == BreakIterator.DONE) return text
                end = next
            }
            return text.substring(0, end)
        }
    }
}
