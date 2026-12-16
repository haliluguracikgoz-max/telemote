package app.telemote.features.pairing

import app.telemote.core.TVProtocol
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * How long the pairing screen waits. The adapters own the protocol timeouts
 * (`docs/protocols/<brand>.md`); these values drive the countdown on screen and are a safety net for
 * an adapter that never answers.
 */
data class PairingTiming(
    /** How long the TV keeps its accept prompt on screen: the countdown the user sees. */
    val acceptWindow: Duration,
    /**
     * Extra wait after the countdown ends (adapters wait a little longer than the TV) before the
     * screen reports that the request expired.
     */
    val acceptGrace: Duration = 15.seconds,
    /**
     * Longest wait for a step that shows no prompt and asks for no code (opening the connection, or
     * finishing it after the TV accepted).
     */
    val connectTimeout: Duration = 45.seconds,
    /** Longest wait for the TV to check a submitted code. */
    val codeCheckTimeout: Duration = 20.seconds,
) {
    companion object {
        /**
         * Defaults per protocol. Samsung keeps "Allow" on screen for about 30 s and its adapter waits
         * 35 s (samsung.md §4.2); LG cancels its prompt after 120 s and its adapter waits 130 s
         * (lg.md §5.3). The connect timeout covers LG's slowest handshake (scheme fallback included).
         */
        fun standard(tvProtocol: TVProtocol): PairingTiming = when (tvProtocol) {
            TVProtocol.SamsungTizen -> PairingTiming(acceptWindow = 30.seconds)
            TVProtocol.LgWebOs -> PairingTiming(acceptWindow = 120.seconds)
            else -> PairingTiming(acceptWindow = 60.seconds)
        }
    }
}
