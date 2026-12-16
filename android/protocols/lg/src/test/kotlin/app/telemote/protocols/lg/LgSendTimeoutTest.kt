// Ported from ios/Packages/Protocols/Tests/LGWebOSTests/LGSendTimeoutTests.swift.
package app.telemote.protocols.lg

import app.telemote.core.ConnectionState
import app.telemote.core.TVError
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * A send that does not complete ends as `TimedOut` once `PendingReplies` bounds it (issue #21). That
 * is no refusal by the TV: the key stays, nothing marks it refused, and the next automatic connect
 * registers with it. The main socket that fails such sends is [TimingOutSendConnection].
 */
internal class LgSendTimeoutTest {
    @ParameterizedTest
    @ValueSource(strings = ["hello", "register"])
    fun aSendThatTimesOutKeepsThePairing(frameType: String) = runTest {
        val options = FakeLgTv.Options.webOs26().apply { sendTimesOut = setOf(frameType) }
        val tv = FakeLgTv(options, FakeLgTv.paired())
        val controller = tv.controller(this)
        assertEquals(TVError.TimedOut, assertThrows<TVError> { controller.connect(null) })
        assertEquals(ConnectionState.Failed(TVError.TimedOut), controller.state.value.connection)
        assertEquals(FakeLgTv.paired(), tv.credentials())

        tv.core.update { it.sendTimesOut = emptySet() }
        controller.connect(null)
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        val sentKeys = tv.core.frames("register").map { it["payload"]?.get("client-key")?.stringValue }
        assertEquals(listOf(LgFixtures.CLIENT_KEY), sentKeys)
        val stored = tv.credentials() ?: fail("credentials")
        assertEquals(LgFixtures.CLIENT_KEY, stored.clientKey)
        assertNull(stored.extras[LgCredentialKey.KEY_REFUSED])
    }

    @Test
    fun aRegisterThatTimesOutBeforeThePromptIsNoPairingTimeOut() = runTest {
        val tv = FakeLgTv(FakeLgTv.Options.webOs26().apply { sendTimesOut = setOf("register") })
        val controller = tv.controller(this)
        val pairing = RecordingPairing()
        assertEquals(TVError.TimedOut, assertThrows<TVError> { controller.connect(pairing) })
        assertEquals(ConnectionState.Failed(TVError.TimedOut), controller.state.value.connection)
        assertTrue(pairing.events.isEmpty())
        assertNull(tv.credentials())
    }
}
