// CEO contract (ADR 0005), ported from ios/Packages/RemoteCore/Sources/RemoteCore/TVController.swift.
// Propose changes through the CEO session.
package app.telemote.core

import kotlinx.coroutines.flow.StateFlow

/**
 * Errors every adapter reports. The message is a short static description for diagnostics: never a
 * token, code, address or name. No stack trace: these are expected outcomes, and the singletons
 * would otherwise carry the trace of whoever created them first.
 */
sealed class TVError(message: String) : Exception(message) {
    override fun fillInStackTrace(): Throwable = this

    /**
     * The TV did not answer (off, asleep or on another network). As the state of a session
     * ([ConnectionState.Failed]) it says more: the TV is on, because it announces itself on the
     * network, but it cannot be reached.
     */
    data object Unreachable : TVError("unreachable")

    /**
     * The TV is on the network but refuses the connection: it is starting up. The adapter of a TV that
     * does this in standby throws [Unreachable] instead.
     */
    data object ConnectionRefused : TVError("connection refused")

    data object TimedOut : TVError("timed out")

    /** The TV needs pairing and no pairing UI is available (for example in a widget). */
    data object PairingRequired : TVError("pairing required")

    /** The user declined the prompt on the TV. */
    data object PairingRejected : TVError("pairing rejected")

    data object PairingTimedOut : TVError("pairing timed out")

    data object InvalidPairingCode : TVError("invalid pairing code")

    /** The TV revoked our token or key: pair again. */
    data object Unauthorized : TVError("unauthorized")

    /** The TV does not support this command or query. */
    data object Unsupported : TVError("unsupported")

    /** Roku "Control by mobile apps" is set to Limited (Roku OS 14.1+). */
    data object LimitedMode : TVError("limited mode")

    /** The TV presented a different certificate than the one pinned on first use. */
    data object CertificateChanged : TVError("certificate changed")

    /** TOFU was requested for a host that is not a private, link-local or unique-local address. */
    data object UntrustedHost : TVError("untrusted host")

    /** The TV sent something we could not understand. [detail] is static text, never TV data. */
    data class ProtocolViolation(val detail: String) : TVError("protocol violation: $detail")

    /** The backend disabled this protocol remotely (a firmware update broke it). */
    data object DisabledRemotely : TVError("disabled remotely")

    data object Cancelled : TVError("cancelled")
}

/** The connection lifecycle shown in the connection chip. */
sealed interface ConnectionState {
    data object Disconnected : ConnectionState

    data object Connecting : ConnectionState

    /** Waiting for the user (prompt on the TV or a code to enter). */
    data class Pairing(val prompt: PairingPrompt) : ConnectionState

    data object Connected : ConnectionState

    data class Reconnecting(val attempt: Int) : ConnectionState

    /** Known TV that does not answer; the UI offers "Wake TV" when [Capability.PowerOn] is supported. */
    data object Asleep : ConnectionState

    data class Failed(val error: TVError) : ConnectionState
}

/** Volume as reported by the TV, when it reports it. */
data class VolumeState(
    /** 0..100, when known. */
    val level: Int? = null,
    val isMuted: Boolean? = null,
)

/** A snapshot of a controller, published on every change. */
data class ControllerState(
    val connection: ConnectionState = ConnectionState.Disconnected,
    /** What the connected TV supports (model and firmware dependent). Empty until connected. */
    val capabilities: Set<Capability> = emptySet(),
    /** Keys the connected TV accepts. */
    val supportedKeys: Set<RemoteKey> = emptySet(),
    /** Keys with native press-and-hold ([KeyAction.Down] / [KeyAction.Up]). Others accept [KeyAction.Tap] only. */
    val holdableKeys: Set<RemoteKey> = emptySet(),
    val volume: VolumeState? = null,
    val foregroundAppId: String? = null,
    /**
     * The [TVInput.id] (as [TVController.inputs] lists it) of the source the TV shows now; null when
     * unknown or when an app is in front. Set only by adapters with [Capability.InputList].
     */
    val currentInputId: String? = null,
    /** The TV has a text field focused (show the keyboard). */
    val isTextInputFocused: Boolean = false,
)

/** What the TV asks the user to do while pairing. */
sealed interface PairingPrompt {
    /** Accept the prompt shown on the TV (Samsung "Allow", LG). */
    data object AcceptOnTV : PairingPrompt

    /** Type the code the TV shows (Android TV, Vizio, Fire TV). */
    data class EnterCode(val format: CodeFormat) : PairingPrompt
}

/** The shape of a pairing code. */
data class CodeFormat(val length: Int, val alphabet: Alphabet) {
    enum class Alphabet { Digits, Hexadecimal }

    /**
     * The code in canonical form (ASCII digits, upper-case hex, no spaces or dashes), or null when it
     * does not fit. Decimal digits from any script count (Arabic keyboards type ٤٥٦٧), and the
     * mapping is locale-independent, so Turkish dotted and dotless i rules never apply.
     */
    fun normalized(input: String): String? {
        val result = StringBuilder()
        var offset = 0
        while (offset < input.length) {
            val codePoint = input.codePointAt(offset)
            offset += Character.charCount(codePoint)
            if (codePoint == '-'.code || Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) {
                continue
            }
            val decimal = if (Character.getType(codePoint) == Character.DECIMAL_DIGIT_NUMBER.toInt()) {
                Character.digit(codePoint, 10).takeIf { it in 0..9 }
            } else {
                null
            }
            val value = when (alphabet) {
                Alphabet.Digits -> decimal
                Alphabet.Hexadecimal -> hexLetterValue(codePoint) ?: decimal
            } ?: return null
            result.append(SYMBOLS[value])
        }
        return result.toString().takeIf { it.length == length }
    }

    companion object {
        private const val SYMBOLS = "0123456789ABCDEF"

        /** Android TV Remote v2: six hexadecimal characters. */
        val SIX_HEX: CodeFormat = CodeFormat(6, Alphabet.Hexadecimal)

        /** A four-digit PIN (Vizio, Fire TV). */
        val FOUR_DIGITS: CodeFormat = CodeFormat(4, Alphabet.Digits)

        /** A-F in ASCII or full width, either case. */
        private fun hexLetterValue(codePoint: Int): Int? = when (codePoint) {
            in 'A'.code..'F'.code -> codePoint - 'A'.code + 10
            in 'a'.code..'f'.code -> codePoint - 'a'.code + 10
            in 0xFF21..0xFF26 -> codePoint - 0xFF21 + 10
            in 0xFF41..0xFF46 -> codePoint - 0xFF41 + 10
            else -> null
        }
    }
}

/** UI hooks an adapter calls while pairing, implemented by the pairing screen. */
interface PairingInteraction {
    /** The TV now shows a prompt; show the matching brand-specific instructions. */
    suspend fun show(prompt: PairingPrompt)

    /**
     * Asks for the code the TV shows. [attempt] starts at 1 and grows after a wrong code. Throws
     * [TVError.Cancelled] when the user cancels.
     */
    suspend fun requestCode(format: CodeFormat, attempt: Int): String

    /** Pairing ended, successfully or not. */
    suspend fun finish()
}

/**
 * A connection to one TV through its brand protocol. Implementations are safe to call from any
 * coroutine (they serialize their own state, as the iOS actors do) and load and save their secrets
 * through the [CredentialStore] the factory injects.
 */
interface TVController {
    /** The TV this controller drives. */
    val device: TVDevice

    /** The latest snapshot; collect it for every change (it replays the current value). */
    val state: StateFlow<ControllerState>

    /**
     * Connects, pairing first through [pairing] when the TV requires it. Throws
     * [TVError.PairingRequired] when pairing is needed and [pairing] is null.
     */
    suspend fun connect(pairing: PairingInteraction?)

    /** Closes every socket. Safe to call at any time. */
    suspend fun disconnect()

    /** Sends one command. Throws [TVError.Unsupported] for a command the TV does not support. */
    suspend fun perform(command: Command)

    /** Installed apps (needs [Capability.AppList]). */
    suspend fun apps(): List<TVApp> = throw TVError.Unsupported

    /** Inputs (needs [Capability.InputList]). */
    suspend fun inputs(): List<TVInput> = throw TVError.Unsupported

    /** Channels (needs [Capability.ChannelList]). */
    suspend fun channels(): List<TVChannel> = throw TVError.Unsupported

    /**
     * [device] updated with what the TV reported about itself while connecting (MAC address for
     * Wake TV, model, hardware id, firmware), or null when it reported nothing beyond [device]. The
     * session manager reads it after each successful connect and saves it, keeping what the user
     * chose (such as a name they gave the TV).
     */
    fun refreshedDevice(): TVDevice? = null
}

/** Creates the adapter for a device. The app registers one factory that knows every protocol. */
interface TVControllerFactory {
    suspend fun makeController(device: TVDevice): TVController
}

/** Protocols the backend disabled remotely, checked before connecting. */
interface KillSwitchProvider {
    suspend fun isDisabled(tvProtocol: TVProtocol): Boolean
}
