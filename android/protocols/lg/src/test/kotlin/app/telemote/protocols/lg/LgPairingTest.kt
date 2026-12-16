// Ported from ios/Packages/Protocols/Tests/LGWebOSTests/LGPairingTests.swift.
package app.telemote.protocols.lg

import app.telemote.core.ConnectionState
import app.telemote.core.PairingPrompt
import app.telemote.core.TVError
import app.telemote.protocols.support.JsonValue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class LgPairingTest {
    private val prompting = ConnectionState.Pairing(PairingPrompt.AcceptOnTV)

    @Test
    fun pairsWhenTheUserAccepts() = runTest {
        val tv = FakeLgTv()
        val controller = tv.controller(this)
        val pairing = RecordingPairing()
        val seen = controller.recordConnections(this)
        controller.connect(pairing)
        val untilConnected = seen.take(seen.indexOf(ConnectionState.Connected) + 1)
        assertEquals(
            listOf(ConnectionState.Disconnected, ConnectionState.Connecting, prompting, ConnectionState.Connecting, ConnectionState.Connected),
            untilConnected,
        )
        assertEquals(listOf("show", "finish"), pairing.events)
        assertEquals(LgFixtures.request("handshake.json", "register.prompt-accepted"), tv.core.frames("register").first())
    }

    @Test
    fun storesTheKeyAndThePin() = runTest {
        val tv = FakeLgTv()
        tv.controller(this).connect(RecordingPairing())
        val credentials = tv.credentials() ?: fail("credentials")
        assertEquals(FakeLgTv.ISSUED_KEY, credentials.clientKey)
        assertEquals(FakeLgTv.PIN, credentials.pinnedCertificateSha256)
        assertEquals("wss", credentials.extras[LgCredentialKey.TRANSPORT])
        assertEquals(LgFixtures.DEVICE_UUID, credentials.extras[LgCredentialKey.DEVICE_UUID])
    }

    @Test
    fun reportsADeclinedPrompt() = runTest {
        val tv = FakeLgTv(FakeLgTv.Options.webOs26().apply { promptAnswer = FakeLgTv.PromptAnswer.Decline })
        val controller = tv.controller(this)
        val pairing = RecordingPairing()
        assertEquals(TVError.PairingRejected, assertThrows<TVError> { controller.connect(pairing) })
        assertEquals(listOf("show", "finish"), pairing.events)
        assertEquals(ConnectionState.Failed(TVError.PairingRejected), controller.state.value.connection)
        assertNull(tv.credentials())
        assertEquals(true, tv.core.latestMain?.closed)
    }

    @Test
    fun aCancelAfterTheTVGaveUpIsATimeout() = runTest {
        val tv = FakeLgTv(FakeLgTv.Options.webOs26().apply { promptAnswer = FakeLgTv.PromptAnswer.Decline })
        val controller = tv.controller(this, timing = LgTiming(promptExpiry = Duration.ZERO))
        assertEquals(TVError.PairingTimedOut, assertThrows<TVError> { controller.connect(RecordingPairing()) })
    }

    @Test
    fun stopsWaitingForAnAnswer() = runTest {
        val tv = FakeLgTv(FakeLgTv.Options.webOs26().apply { promptAnswer = FakeLgTv.PromptAnswer.Later })
        val controller = tv.controller(this, timing = LgTiming(promptTimeout = 100.milliseconds))
        val pairing = RecordingPairing()
        assertEquals(TVError.PairingTimedOut, assertThrows<TVError> { controller.connect(pairing) })
        assertEquals(listOf("show", "finish"), pairing.events)
        assertEquals(ConnectionState.Failed(TVError.PairingTimedOut), controller.state.value.connection)
    }

    @Test
    fun waitsForTheUserOnTheTV() = runTest {
        val tv = FakeLgTv(FakeLgTv.Options.webOs26().apply { promptAnswer = FakeLgTv.PromptAnswer.Later })
        val controller = tv.controller(this)
        val connecting = async { controller.connect(RecordingPairing()) }
        controller.waitForState { it.connection == prompting }
        tv.core.answerPrompt(accepting = true)
        connecting.await()
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        assertEquals(FakeLgTv.ISSUED_KEY, tv.credentials()?.clientKey)
    }

    /** Kotlin form of the iOS task cancel: the caller gets the CancellationException, never a TVError. */
    @Test
    fun cancellingTheCallerStopsPairing() = runTest {
        val tv = FakeLgTv(FakeLgTv.Options.webOs26().apply { promptAnswer = FakeLgTv.PromptAnswer.Later })
        val controller = tv.controller(this)
        val pairing = RecordingPairing()
        val connecting = async { controller.connect(pairing) }
        controller.waitForState { it.connection == prompting }
        connecting.cancel()
        assertThrows<CancellationException> { connecting.await() }
        assertEquals(listOf("show", "finish"), pairing.events)
        assertEquals(ConnectionState.Disconnected, controller.state.value.connection)
        assertEquals(true, tv.core.latestMain?.closed)
        assertNull(tv.credentials()?.clientKey)
    }

    @Test
    fun disconnectingStopsPairing() = runTest {
        val tv = FakeLgTv(FakeLgTv.Options.webOs26().apply { promptAnswer = FakeLgTv.PromptAnswer.Later })
        val controller = tv.controller(this)
        val pairing = RecordingPairing()
        val connecting = async { runCatching { controller.connect(pairing) } }
        controller.waitForState { it.connection == prompting }
        controller.disconnect()
        assertEquals(TVError.Cancelled, connecting.await().exceptionOrNull())
        assertEquals(listOf("show", "finish"), pairing.events)
        assertEquals(ConnectionState.Disconnected, controller.state.value.connection)
        assertEquals(true, tv.core.latestMain?.closed)
    }

    @Test
    fun needsAPairingScreenWithoutAKey() = runTest {
        val tv = FakeLgTv()
        val controller = tv.controller(this)
        assertEquals(TVError.PairingRequired, assertThrows<TVError> { controller.connect(null) })
        assertTrue(tv.core.frames("register").isEmpty())
        assertEquals(ConnectionState.Failed(TVError.PairingRequired), controller.state.value.connection)
    }

    @Test
    fun neverSendsAKeyToAnotherTV() = runTest {
        val paired = FakeLgTv.paired()
        val credentials = paired.copy(
            extras = paired.extras + (LgCredentialKey.DEVICE_UUID to "c0ffee00-0000-4000-8000-000000000002"),
        )
        val tv = FakeLgTv(credentials = credentials)
        val controller = tv.controller(this)
        // Another TV at the paired TV's address: not reachable as the paired TV, no lost pairing.
        assertEquals(TVError.Unreachable, assertThrows<TVError> { controller.connect(null) })
        assertTrue(tv.core.frames("register").isEmpty())
        assertEquals(credentials, tv.credentials())
        // With a pairing screen the TV prompts, and its key replaces the other TV's.
        controller.connect(RecordingPairing())
        assertNull(tv.core.frames("register").first()["payload"]?.get("client-key"))
        val stored = tv.credentials() ?: fail("credentials")
        assertEquals(FakeLgTv.ISSUED_KEY, stored.clientKey)
        assertEquals(LgFixtures.DEVICE_UUID, stored.extras[LgCredentialKey.DEVICE_UUID])
    }

    @Test
    fun anUnknownKeyNeedsThePairingScreen() = runTest {
        val tv = FakeLgTv(credentials = FakeLgTv.paired(LgFixtures.UNKNOWN_KEY))
        val controller = tv.controller(this)
        assertEquals(TVError.PairingRequired, assertThrows<TVError> { controller.connect(null) })
        val register = tv.core.frames("register").first()
        assertEquals(LgFixtures.UNKNOWN_KEY, register["payload"]?.get("client-key")?.stringValue)
        assertEquals(true, tv.core.latestMain?.closed)
        // The refused key stays stored until a new pairing replaces it, marked as refused.
        assertEquals(FakeLgTv.refused(LgFixtures.UNKNOWN_KEY), tv.credentials())
        // Until the user pairs again, connects without a pairing screen leave the TV alone.
        assertEquals(TVError.PairingRequired, assertThrows<TVError> { controller.connect(null) })
        assertEquals(1, tv.core.mainCount)
    }

    @Test
    fun aKeyRefusedAtRegistrationStaysStored() = runTest {
        val options = FakeLgTv.Options.webOs26().apply { refusedKeys = setOf(LgFixtures.CLIENT_KEY) }
        val tv = FakeLgTv(options, FakeLgTv.paired())
        val controller = tv.controller(this)
        assertEquals(TVError.Unauthorized, assertThrows<TVError> { controller.connect(null) })
        assertEquals(ConnectionState.Failed(TVError.Unauthorized), controller.state.value.connection)
        assertEquals(FakeLgTv.refused(), tv.credentials())
        assertEquals(TVError.PairingRequired, assertThrows<TVError> { controller.connect(null) })
        assertEquals(1, tv.core.frames("register").size)
    }

    @Test
    fun aKeyRefusedWhileTheUserPairsIsReplaced() = runTest {
        val options = FakeLgTv.Options.webOs26().apply { refusedKeys = setOf(LgFixtures.CLIENT_KEY) }
        val tv = FakeLgTv(options, FakeLgTv.refused())
        val pairing = RecordingPairing()
        tv.controller(this).connect(pairing)
        assertEquals(listOf("show", "finish"), pairing.events)
        val sentKeys = tv.core.frames("register").map { it["payload"]?.get("client-key")?.stringValue }
        assertEquals(listOf(LgFixtures.CLIENT_KEY, null), sentKeys)
        val stored = tv.credentials() ?: fail("credentials")
        assertEquals(FakeLgTv.ISSUED_KEY, stored.clientKey)
        assertNull(stored.extras[LgCredentialKey.KEY_REFUSED])
    }

    @Test
    fun aTVThatDoesNotAnswerIsNoPairingProblem() = runTest {
        val options = FakeLgTv.Options.webOs26().apply { ignoresRegister = true }
        val tv = FakeLgTv(options, FakeLgTv.paired())
        val controller = tv.controller(this, timing = LgTiming(handshakeTimeout = 100.milliseconds))
        assertEquals(TVError.TimedOut, assertThrows<TVError> { controller.connect(null) })
        assertEquals(ConnectionState.Failed(TVError.TimedOut), controller.state.value.connection)
        assertEquals(FakeLgTv.paired(), tv.credentials())
    }

    @Test
    fun anUnknownKeyIsReplacedAfterTheUserAccepts() = runTest {
        val tv = FakeLgTv(credentials = FakeLgTv.refused(LgFixtures.UNKNOWN_KEY))
        val pairing = RecordingPairing()
        tv.controller(this).connect(pairing)
        assertEquals(listOf("show", "finish"), pairing.events)
        // The user's pairing still sends the stored key first; the TV prompts because it does not know it.
        val register = tv.core.frames("register").first()
        assertEquals(LgFixtures.UNKNOWN_KEY, register["payload"]?.get("client-key")?.stringValue)
        val stored = tv.credentials() ?: fail("credentials")
        assertEquals(FakeLgTv.ISSUED_KEY, stored.clientKey)
        assertEquals(FakeLgTv.PIN, stored.pinnedCertificateSha256)
        assertNull(stored.extras[LgCredentialKey.KEY_REFUSED])
    }

    @Test
    fun keepsTheStoredKeyWhenTheTVSendsNone() {
        val payload = LgFixtures.replyPayload("handshake.json", "register.registered-without-key")
        assertNull(LgClientKey.parse(payload))
        val hello = LgHelloInfo.from(mapOf("deviceUUID" to JsonValue.Str(LgFixtures.DEVICE_UUID)))
        val credentials = FakeLgTv.paired()
        assertEquals(LgFixtures.CLIENT_KEY, LgPairing.usableKey(credentials, hello))
        assertEquals(LgFixtures.CLIENT_KEY, LgPairing.usableKey(credentials, LgHelloInfo.from(emptyMap())))
        assertNull(LgPairing.usableKey(FakeLgTv.paired("bad key"), hello))
    }
}
