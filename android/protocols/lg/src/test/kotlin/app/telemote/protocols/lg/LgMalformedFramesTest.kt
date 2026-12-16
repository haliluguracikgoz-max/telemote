// Ported from ios/Packages/Protocols/Tests/LGWebOSTests/LGMockFrameTests.swift (the fixture half).
package app.telemote.protocols.lg

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The tv-to-client cases of `fuzz-frames.json`, which the mock TV injects in the integration tests. */
internal object LgMalformedFrames {
    /** In the fixture's order. */
    val NAMES: List<String> = listOf(
        "tv.masked-frame",
        "tv.reserved-opcode",
        "tv.rsv1-set",
        "tv.control-too-long",
        "tv.fragmented-ping",
        "tv.continuation-without-start",
        "tv.new-message-inside-fragmented",
        "tv.invalid-utf8",
        "tv.binary-frame",
        "tv.length-64bit-msb",
        "tv.length-not-minimal",
        "tv.truncated-header",
        "tv.truncated-payload",
        "tv.close-invalid-code",
        "tv.close-1byte-payload",
        "tv.oversized-announced",
        "tv.unsolicited-pong",
        "tv.ping-with-payload",
    )

    /** After these no client can go on: the TV closes the TCP connection in the middle of a frame. */
    val END_THE_LINK: Set<String> = setOf("tv.truncated-header", "tv.truncated-payload")
}

internal class LgMalformedFramesTest {
    @Test
    fun theMalformedFramesAreTheFixtureCases() {
        val cases = LgFixtures.cases("fuzz-frames.json").filter { it["direction"]?.stringValue == "tv-to-client" }
        assertEquals(LgMalformedFrames.NAMES, cases.mapNotNull { it["name"]?.stringValue })
    }
}
