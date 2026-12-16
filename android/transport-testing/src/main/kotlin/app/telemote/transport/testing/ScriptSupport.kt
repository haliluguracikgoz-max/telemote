// Ported from ios/Packages/Transport/Sources/TransportTesting/ScriptedWebSocket.swift (shared parts).
package app.telemote.transport.testing

import app.telemote.core.Bytes
import app.telemote.transport.WebSocketMessage
import kotlinx.coroutines.CompletableDeferred

/** Shared bookkeeping of a scripted peer: what the adapter sent, violations, and the end. */
internal class ScriptProgress<M> {
    private val lock = Any()
    private val sentItems = ArrayList<M>()
    private val violationItems = ArrayList<String>()
    private var closedFlag = false
    private val finished = CompletableDeferred<Unit>()

    val sent: List<M> get() = synchronized(lock) { sentItems.toList() }
    val violations: List<String> get() = synchronized(lock) { violationItems.toList() }
    val isFinished: Boolean get() = finished.isCompleted
    val isClosed: Boolean get() = synchronized(lock) { closedFlag }

    /** Records an item from the adapter; false when the connection is closed. */
    fun record(item: M): Boolean = synchronized(lock) {
        if (closedFlag) {
            false
        } else {
            sentItems.add(item)
            true
        }
    }

    fun violate(description: String) {
        synchronized(lock) { violationItems.add(description) }
    }

    fun markClosed() {
        synchronized(lock) { closedFlag = true }
    }

    fun finish() {
        finished.complete(Unit)
    }

    suspend fun waitUntilFinished() {
        finished.await()
    }
}

/** Short descriptions of messages for violation reports. */
internal object ScriptDescription {
    fun message(message: WebSocketMessage): String = when (message) {
        is WebSocketMessage.Text -> "text ${clipped(message.text)}"
        is WebSocketMessage.Binary -> "binary ${hex(message.bytes)}"
    }

    fun json(message: WebSocketMessage): FixtureJson? = (message as? WebSocketMessage.Text)?.let { FixtureJson.parse(it.text) }

    fun clipped(text: String, limit: Int = 300): String =
        if (text.length <= limit) text else "${text.take(limit)}… (${text.length} characters)"

    fun hex(bytes: Bytes, limit: Int = 64): String {
        val shown = bytes.copyOfRange(0, minOf(limit, bytes.size)).hex()
        return if (bytes.size <= limit) shown else "$shown… (${bytes.size} bytes)"
    }
}
