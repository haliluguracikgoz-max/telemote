// Ported from ios/Packages/Transport/Sources/TransportTesting/ScriptedWebSocket.swift (WebSocketTranscript).
package app.telemote.transport.testing

import app.telemote.transport.TransportError
import app.telemote.transport.WebSocketMessage
import kotlin.time.Duration.Companion.milliseconds

/**
 * Turns a recorded WebSocket session (the `frames` or `steps` of a fixture) into script steps.
 *
 * Each frame is an object with `from` and one payload: `json`, `text`, `none` + `forMs`, `silenceMs`,
 * `eof`, `close` or `closes`. Adapter frames become `Expect` steps, TV frames `Reply`, `Pause`,
 * `Fail(Closed)` (for `eof`) or `Close`. `repeat` and `delayMs` are applied; ping and pong frames are
 * skipped (the transport answers pings); `mock` and `user` frames are harness-only and skipped;
 * `clock` frames (`ms`) become pauses. Descriptive keys (`note`, `evidence`, `via`, `dynamic`,
 * `match`, `optional`, `unordered`, `minGapMs`, `meaning`) are ignored; any other key throws, so a
 * new fixture feature is never replayed wrongly.
 */
object WebSocketTranscript {
    /** A frame the transcript cannot replay; [index] counts from 0. */
    data class UnsupportedFrame(val index: Int, val reason: String) : Exception("frame ${index + 1}: $reason") {
        override fun toString(): String = "frame ${index + 1}: $reason"
    }

    /** Sides that only drive the harness (the mock's control API, a person at the TV). */
    private val harnessSides = setOf("mock", "user")

    private val knownKeys = setOf(
        "from", "on", "json", "text", "ping", "pong", "none", "forMs", "silenceMs", "eof", "close", "closes",
        "repeat", "delayMs", "ms", "note", "evidence", "via", "dynamic", "match", "optional", "unordered",
        "minGapMs", "meaning",
    )

    /**
     * @param adapter the `from` values of the adapter side (Samsung `app`, LG `client`).
     * @param peer the `from` values of the TV side.
     * @param channel when set, only frames whose `on` is this value, or that have no `on` (LG `main`).
     * @param matcher how the JSON of an adapter frame is checked; exact equality by default.
     * @throws UnsupportedFrame for a frame it cannot replay.
     */
    fun steps(
        frames: List<FixtureJson>,
        adapter: Set<String> = setOf("app", "client"),
        peer: Set<String> = setOf("tv"),
        channel: String? = null,
        matcher: (FixtureJson) -> WebSocketMatcher = { WebSocketMatcher.json(it) },
    ): List<WebSocketScriptStep> {
        val steps = ArrayList<WebSocketScriptStep>()
        for ((index, frame) in frames.withIndex()) {
            val fields = frame.objectValue
            val from = fields?.get("from")?.stringValue
            if (fields == null || from == null) throw UnsupportedFrame(index, "not an object with a string `from`")
            val on = fields["on"]?.stringValue
            if (channel != null && on != null && on != channel) continue
            val unknown = fields.keys.filter { it !in knownKeys }.minOrNull()
            if (unknown != null && from !in harnessSides) {
                throw UnsupportedFrame(index, "unsupported key `$unknown`")
            }
            val clockMilliseconds = if (from == "clock") fields["ms"]?.intValue else null
            when {
                from in adapter -> steps += adapterSteps(fields, index, matcher)
                from in peer -> steps += peerSteps(fields, index)
                clockMilliseconds != null -> steps += WebSocketScriptStep.Pause(clockMilliseconds.milliseconds)
                from !in harnessSides -> throw UnsupportedFrame(index, "unknown side `$from`")
            }
        }
        return steps
    }

    private fun adapterSteps(
        fields: Map<String, FixtureJson>,
        index: Int,
        matcher: (FixtureJson) -> WebSocketMatcher,
    ): List<WebSocketScriptStep> {
        val count = repeatCount(fields, index)
        val json = fields["json"]
        val text = fields["text"]?.stringValue
        return when {
            json != null -> List(count) { WebSocketScriptStep.Expect(matcher(json)) }
            text != null -> List(count) { WebSocketScriptStep.Expect(WebSocketMatcher.text(text)) }
            fields["ping"] != null || fields["pong"] != null -> emptyList()
            else -> throw UnsupportedFrame(index, "an adapter frame needs `json` or `text`")
        }
    }

    private fun peerSteps(fields: Map<String, FixtureJson>, index: Int): List<WebSocketScriptStep> {
        val steps = ArrayList<WebSocketScriptStep>()
        val delay = fields["delayMs"]?.intValue
        if (delay != null && delay > 0) {
            steps += WebSocketScriptStep.Pause(delay.milliseconds)
        }
        val count = repeatCount(fields, index)
        val json = fields["json"]
        val text = fields["text"]?.stringValue
        val silence = fields["forMs"]?.intValue ?: fields["silenceMs"]?.intValue
        when {
            json != null -> repeat(count) { steps += WebSocketScriptStep.Reply(WebSocketMessage.Text(json.jsonText)) }
            text != null -> repeat(count) { steps += WebSocketScriptStep.Reply(WebSocketMessage.Text(text)) }
            silence != null -> steps += WebSocketScriptStep.Pause(maxOf(0, silence).milliseconds)
            fields["eof"]?.boolValue == true -> steps += WebSocketScriptStep.Fail(TransportError.Closed)
            fields["close"] != null || fields["closes"]?.boolValue == true -> steps += WebSocketScriptStep.Close
            fields["ping"] == null && fields["pong"] == null ->
                throw UnsupportedFrame(index, "a TV frame needs a payload")
        }
        return steps
    }

    private fun repeatCount(fields: Map<String, FixtureJson>, index: Int): Int {
        val value = fields["repeat"] ?: return 1
        val count = value.intValue
        if (count == null || count !in 1..10_000) {
            throw UnsupportedFrame(index, "`repeat` must be a whole number from 1 to 10000")
        }
        return count
    }
}
