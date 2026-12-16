package app.telemote.protocols.lg

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Timeouts and delays of the LG controller (docs/protocols/lg.md section 13). Tests shorten them. */
internal data class LgTiming(
    /** TCP, TLS and the WebSocket upgrade. */
    val connectTimeout: Duration = 3.seconds,
    /** `hello`, `getSystemInfo`, the first reply to `register` and the setup after it. */
    val handshakeTimeout: Duration = 10.seconds,
    /** The user's answer to the prompt on the TV (the TV itself gives up after 120 s). */
    val promptTimeout: Duration = 130.seconds,
    /** A `403 cancelled` this long after the prompt appeared is the TV's own timeout, not a refusal. */
    val promptExpiry: Duration = 115.seconds,
    val commandTimeout: Duration = 5.seconds,
    /** Queries that can return long lists (channels). */
    val queryTimeout: Duration = 20.seconds,
    /** After `400 prevent registering` (the TV is booting): wait, then connect again. */
    val bootRetryDelay: Duration = 2.seconds,
    val bootRetries: Int = 5,
    /** A request this often keeps the socket alive. */
    val keepAliveInterval: Duration = 10.seconds,
    /** This much silence closes the socket. */
    val keepAliveTimeout: Duration = 15.seconds,
) {
    companion object {
        val STANDARD: LgTiming = LgTiming()
    }
}
