package app.telemote.protocols.samsung

import app.telemote.core.TVError
import app.telemote.transport.WebSocketMessage
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The pure part of pairing (docs/protocols/samsung.md §4.2): after the WebSocket upgrade the TV sends
 * events until a terminal one (`ms.channel.connect`, `ms.channel.unauthorized` or
 * `ms.channel.timeOut`). Other events are skipped, at most [MAXIMUM_SKIPPED_MESSAGES] of them.
 */
internal class SamsungHandshake {
    sealed interface Outcome {
        data class Connected(val token: String?) : Outcome {
            override fun toString(): String = "Connected(token=${if (token == null) "null" else "<redacted>"})"
        }

        data object Denied : Outcome

        data object TimedOut : Outcome

        /** Too many non-terminal messages: an unexpected response. */
        data object GaveUp : Outcome
    }

    var skippedMessages: Int = 0
        private set

    /** The last touch state the TV announced before the result (The Frame sends touch events first). */
    var touchEnabled: Boolean? = null
        private set

    /** The outcome once [message] is terminal; null to keep waiting. */
    fun receive(message: WebSocketMessage): Outcome? {
        val text = (message as? WebSocketMessage.Text)?.text ?: return skip()
        val event = try {
            SamsungEvent.decode(text)
        } catch (_: TVError) {
            SamsungEvent.Ignored
        }
        when (event) {
            is SamsungEvent.Connected -> return Outcome.Connected(event.token)
            SamsungEvent.Unauthorized -> return Outcome.Denied
            SamsungEvent.PairingTimedOut -> return Outcome.TimedOut
            SamsungEvent.TouchEnabled -> touchEnabled = true
            SamsungEvent.TouchDisabled -> touchEnabled = false
            else -> Unit
        }
        return skip()
    }

    private fun skip(): Outcome? {
        skippedMessages += 1
        return if (skippedMessages > MAXIMUM_SKIPPED_MESSAGES) Outcome.GaveUp else null
    }

    companion object {
        const val MAXIMUM_SKIPPED_MESSAGES: Int = 32

        /**
         * The token of a result, or the error it means (docs §4.2, §8). [paired]: we connected to
         * this TV before (stored credentials), so it knows us. [promptShown]: the attempt already
         * waited long enough to say the TV shows its prompt.
         */
        fun token(outcome: Outcome, paired: Boolean, promptShown: Boolean): String? = when (outcome) {
            is Outcome.Connected -> outcome.token
            // A TV that knew us refuses us: a revoked pairing. Otherwise the user chose Deny.
            Outcome.Denied -> throw if (paired) TVError.Unauthorized else TVError.PairingRejected
            // An instant time-out comes without a prompt: another subnet, or a TV going to sleep.
            // For a TV we paired with that is no lost pairing (#21).
            Outcome.TimedOut -> throw if (paired && !promptShown) TVError.TimedOut else TVError.PairingTimedOut
            Outcome.GaveUp -> throw TVError.ProtocolViolation("No pairing result")
        }

        /**
         * The socket closed after the upgrade without a result. Home Assistant reads that as access
         * denied (docs §8), which fits a first pairing. A TV we paired with refuses with
         * `ms.channel.unauthorized`, so for it this is a failed attempt to retry (#21).
         */
        fun closedBeforeResult(paired: Boolean): TVError =
            if (paired) TVError.ProtocolViolation("Closed before the pairing result") else TVError.PairingRejected

        /**
         * No result within [SamsungTiming.PAIRING]. A TV that shows its prompt ends it itself with
         * `ms.channel.timeOut` after about 30 s ([token]), so a TV we paired with that said nothing
         * at all is silent, not waiting for the user: in standby with the socket still accepted, for
         * example. That is asleep and worth another attempt, never a stop (#21).
         */
        fun expired(paired: Boolean): TVError = if (paired) TVError.TimedOut else TVError.PairingTimedOut
    }
}

/** What the handshake waits for, in arrival order. */
internal sealed interface SamsungHandshakeSignal {
    /**
     * No result yet after [SamsungTiming.PROMPT_SHOWN] ([SamsungTiming.PAIRED_PROMPT_SHOWN] for a TV
     * we paired with): the TV shows its Allow prompt.
     */
    data object PromptDue : SamsungHandshakeSignal

    /** No result within [SamsungTiming.PAIRING]. */
    data object Expired : SamsungHandshakeSignal

    data class Finished(val outcome: SamsungHandshake.Outcome) : SamsungHandshakeSignal

    /** The socket closed (null) or failed before a result. */
    data class Closed(val error: TVError?) : SamsungHandshakeSignal
}

/** What to do with the stored token after `ms.channel.connect` (fixtures README, "Token action"). */
internal sealed interface SamsungTokenAction {
    /** First token for this TV. */
    data class Store(val token: String) : SamsungTokenAction {
        override fun toString(): String = "Store(<redacted>)"
    }

    /** The stored token stays (the TV sent the same one, or none). */
    data object Keep : SamsungTokenAction

    /** The TV handed out a new token. */
    data class Replace(val token: String) : SamsungTokenAction {
        override fun toString(): String = "Replace(<redacted>)"
    }

    /** Nothing stored and nothing received (port 8001). */
    data object None : SamsungTokenAction

    /** The token to store afterwards. */
    fun apply(stored: String?): String? = when (this) {
        is Store -> token
        is Replace -> token
        Keep, None -> stored
    }

    companion object {
        fun of(received: String?, stored: String?): SamsungTokenAction = when {
            received == null && stored == null -> None
            received == null -> Keep
            stored == null -> Store(received)
            received == stored -> Keep
            else -> Replace(received)
        }
    }
}

/** Which remote channel to open (docs §4.1). */
internal enum class SamsungChannel {
    /** `wss://<ip>:8002` with a token, TLS pinned on first use. */
    Secure,

    /** `ws://<ip>:8001`, name only. */
    Plain,
    ;

    companion object {
        /**
         * The one channel for this TV: 8002 when it supports token pairing, else 8001 (2016 sets);
         * null for unsupported sets. A token TV never uses 8001, not even when 8002 fails during a
         * first pairing: 8001 takes no token, so a TV paired there would ask again at its next
         * connection or refuse 8001 altogether (§4.1), and a paired TV must never ask again (#21).
         */
        fun of(info: SamsungDeviceInfo): SamsungChannel? = when {
            !info.isSupported -> null
            info.supportsTokenAuth -> Secure
            else -> Plain
        }
    }
}

/** Timeouts and pacing (docs §4.3, §6, §8). */
internal object SamsungTiming {
    val DEVICE_INFO: Duration = 2.seconds
    const val DEVICE_INFO_ATTEMPTS: Int = 2

    /** TCP connect, TLS and the WebSocket upgrade. */
    val CONNECT: Duration = 5.seconds

    /** No result this long after the upgrade means the TV shows its Allow prompt. */
    val PROMPT_SHOWN: Duration = 1_500.milliseconds

    /**
     * The same for a TV we paired with. It should answer without a prompt, so a slow answer is no
     * reason to say "Choose Allow on your TV" early; the attempt waits for the result (#21).
     */
    val PAIRED_PROMPT_SHOWN: Duration = 5.seconds

    /** The prompt stays up about 30 s: no result after this long ends the attempt. */
    val PAIRING: Duration = 35.seconds
    val APP_LIST: Duration = 4.seconds

    /** Newer TVs send no launch acknowledgement: after this the launch counts as sent. */
    val LAUNCH_ACKNOWLEDGEMENT: Duration = 3.seconds

    // No silence limit on the channel (`WebSocketRequest.idleTimeout` stays null): with a 12 s limit
    // the owner's 2023 set dropped every 30-40 s and each drop looked like a lost pairing (#21).
    // TCP keep-alive (about 25 s), failed sends and the standby poll find a dead channel (§4.3).

    /** How often a connected TV that reports `PowerState` is asked whether it went to standby. */
    val STANDBY_POLL: Duration = 10.seconds

    /** Between the messages of one command (digits, then Enter). */
    val SEQUENCE_GAP: Duration = 300.milliseconds

    /** A hold without a release ends after this long, so a lost touch-up cannot keep a key down. */
    val MAXIMUM_HOLD: Duration = 30.seconds

    /** The Frame switches off on a long power press: Press every 100 ms for 4 s, then Release. */
    val FRAME_POWER_INTERVAL: Duration = 100.milliseconds
    const val FRAME_POWER_PRESSES: Int = 40
}
