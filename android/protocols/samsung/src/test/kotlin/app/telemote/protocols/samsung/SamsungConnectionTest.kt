// Ported from ios/Packages/Protocols/Tests/SamsungTizenTests/SamsungConnectionTests.swift.
package app.telemote.protocols.samsung

import app.telemote.core.Bytes
import app.telemote.core.Capability
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.DeviceCredentials
import app.telemote.core.InMemoryCredentialStore
import app.telemote.core.KeyAction
import app.telemote.core.MacAddress
import app.telemote.core.PairingPrompt
import app.telemote.core.RemoteKey
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.protocols.samsung.SamsungTestTv.Companion.CERTIFICATE
import app.telemote.protocols.samsung.SamsungTestTv.Companion.DEVICE_ID
import app.telemote.protocols.samsung.SamsungTestTv.Companion.HOST
import app.telemote.protocols.samsung.SamsungTestTv.Companion.MAC
import app.telemote.protocols.samsung.SamsungTestTv.Companion.PAIRED_CREDENTIALS
import app.telemote.protocols.samsung.SamsungTestTv.Companion.ROTATED_TOKEN
import app.telemote.protocols.samsung.SamsungTestTv.Companion.TOKEN
import app.telemote.protocols.samsung.SamsungTizenTest.Companion.INFO_2015
import app.telemote.protocols.samsung.SamsungTizenTest.Companion.INFO_2016
import app.telemote.protocols.samsung.SamsungTizenTest.Companion.INFO_2020_STANDBY
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.transport.PeerCertificate
import app.telemote.transport.ServerTrust
import app.telemote.transport.TransportError
import app.telemote.transport.WebSocketMessage
import app.telemote.transport.testing.FakeClientIdentityProvider
import app.telemote.transport.testing.FakeDatagramSender
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.FakeStreamConnector
import app.telemote.transport.testing.FakeWebSocketConnector
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.Test

/** The channel URLs the fake TV sees (client name "Telemote"). */
object ChannelUrl {
    const val PATH: String = "/api/v2/channels/samsung.remote.control?name=VGVsZW1vdGU%3D"
    const val SECURE: String = "wss://192.168.1.20:8002$PATH"
    const val PLAIN: String = "ws://192.168.1.20:8001$PATH"
}

private val CREDENTIALS_UNAVAILABLE = TVError.ProtocolViolation("Credentials unavailable")

private fun connectFrame(fixture: String): WebSocketMessage =
    WebSocketMessage.Text(SamsungFixtures.tvFrame(fixture, "ms.channel.connect"))

/** Samsung pairing. */
class SamsungPairingTest {
    @Test
    fun pairsThroughTheAllowPrompt() = samsungTest { tv ->
        val controller = tv.controller
        val pairing = tv.pairing
        val task = tv.start { controller.connect(pairing) }
        val socket = tv.socket()
        tv.advance(SamsungTiming.PROMPT_SHOWN)
        tv.waitForConnection(ConnectionState.Pairing(PairingPrompt.AcceptOnTV))
        socket.receive(connectFrame("ws-connect-token-new"))
        task.finish()
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        assertEquals(listOf<PairingPrompt>(PairingPrompt.AcceptOnTV), pairing.prompts)
        assertEquals(1, pairing.finishCount)
        val stored = assertNotNull(tv.storedCredentials())
        assertEquals(TOKEN, stored.token)
        assertEquals(CERTIFICATE.sha256, stored.pinnedCertificateSha256)
        assertEquals(mapOf("paired" to "1", "mac" to MAC), stored.extras)
        val request = assertNotNull(tv.connector.requests.firstOrNull())
        assertEquals(ChannelUrl.SECURE, request.url.toString())
        assertEquals(ServerTrust.TrustOnFirstUse(null), request.trust)
        // No silence limit: a quiet TV is no dead TV (#21).
        assertNull(request.idleTimeout)
        assertEquals(listOf(SamsungMessages.installedAppsRequest()), socket.sentText)
    }

    @Test
    fun reconnectsWithTheStoredTokenAndPin() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        tv.connectPaired()
        assertEquals(ConnectionState.Connected, tv.controller.state.value.connection)
        val request = assertNotNull(tv.connector.requests.firstOrNull())
        assertEquals(ChannelUrl.SECURE + "&token=48213750", request.url.toString())
        assertEquals(ServerTrust.TrustOnFirstUse(CERTIFICATE.sha256), request.trust)
        assertEquals(PAIRED_CREDENTIALS, tv.storedCredentials())
        assertTrue(tv.pairing.prompts.isEmpty())
    }

    @Test
    fun storesARotatedToken() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        tv.connectPaired("ws-connect-token-rotated")
        assertEquals(ROTATED_TOKEN, tv.storedCredentials()?.token)
    }

    @Test
    fun aDeniedPromptIsRejected() = samsungTest { tv ->
        val controller = tv.controller
        val pairing = tv.pairing
        val denial = SamsungFixtures.tvFrame("ws-unauthorized-deny", "ms.channel.unauthorized")
        val task = tv.start { controller.connect(pairing) }
        val socket = tv.socket()
        tv.advance(SamsungTiming.PROMPT_SHOWN)
        tv.waitForConnection(ConnectionState.Pairing(PairingPrompt.AcceptOnTV))
        socket.receive(WebSocketMessage.Text(denial))
        assertThrowsTv(TVError.PairingRejected) { task.finish() }
        assertEquals(ConnectionState.Failed(TVError.PairingRejected), controller.state.value.connection)
        assertTrue(socket.closed)
        assertNull(tv.storedCredentials())
        assertEquals(1, pairing.finishCount)
    }

    @Test
    fun anUnansweredPromptTimesOut() = samsungTest { tv ->
        val controller = tv.controller
        val task = tv.start { controller.connect(tv.pairing) }
        tv.run()
        tv.advance(SamsungTiming.PROMPT_SHOWN)
        tv.advance(SamsungTiming.PAIRING)
        assertThrowsTv(TVError.PairingTimedOut) { task.finish() }
        assertEquals(ConnectionState.Failed(TVError.PairingTimedOut), controller.state.value.connection)
    }

    @Test
    fun anInstantTimeoutShowsNoPrompt() = samsungTest { tv ->
        val timeout = SamsungFixtures.tvFrame("ws-timeout-instant", "ms.channel.timeOut")
        val task = tv.start { tv.controller.connect(tv.pairing) }
        tv.socket().receive(WebSocketMessage.Text(timeout))
        assertThrowsTv(TVError.PairingTimedOut) { task.finish() }
        assertTrue(tv.pairing.prompts.isEmpty())
    }

    @Test
    fun aSocketClosedBeforeTheResultMeansAccessDenied() = samsungTest { tv ->
        val task = tv.start { tv.controller.connect(tv.pairing) }
        tv.socket().close()
        assertThrowsTv(TVError.PairingRejected) { task.finish() }
    }

    @Test
    fun aFloodOfEventsBeforeTheResultFails() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        assertThrowsTv(TVError.ProtocolViolation("No pairing result")) {
            tv.connectPaired("ws-connect-pre-event-flood")
        }
        assertTrue(tv.socket().closed)
    }

    @Test
    fun pairingNeedsAScreenBeforeAnyNetworkAccess() = samsungTest { tv ->
        assertThrowsTv(TVError.PairingRequired) { tv.controller.connect(null) }
        assertTrue(tv.http.requests.isEmpty())
        assertEquals(0, tv.socketCount)
    }

    @Test
    fun aFailedCredentialWriteFailsThePairing() = samsungTest { tv ->
        tv.failsCredentialWrites = true
        val controller = tv.controller
        val pairing = tv.pairing
        val task = tv.start { controller.connect(pairing) }
        val socket = tv.socket()
        socket.receive(connectFrame("ws-connect-token-new"))
        // Reported at once, not at the next reconnect, and with a static text: never the token.
        assertThrowsTv(CREDENTIALS_UNAVAILABLE) { task.finish() }
        val state = controller.state.value
        assertEquals(ConnectionState.Failed(CREDENTIALS_UNAVAILABLE), state.connection)
        assertFalse(state.toString().contains(TOKEN))
        assertTrue(socket.closed)
        assertTrue(socket.sentText.isEmpty())
        assertEquals(1, pairing.finishCount)
        assertNull(tv.storedCredentials())
    }
}

/**
 * A TV we paired with stays paired: a reconnect waits for its answer, and only a refusal or an
 * unanswered prompt ends the pairing; the adapter never deletes what it stored (#21).
 */
class SamsungReconnectTest {
    @Test
    fun aSlowAnswerToTheStoredTokenIsNoPrompt() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val controller = tv.controller
        val frames = SamsungFixtures.handshakeFrames(SamsungFixtures.load("ws-connect-token-reuse"))
        val task = tv.start { controller.connect(null) }
        val socket = tv.socket()
        // Well past the first-pairing heuristic: still connecting, no prompt, the socket open.
        tv.advance(3.seconds)
        assertEquals(ConnectionState.Connecting, controller.state.value.connection)
        assertFalse(socket.closed)
        for (frame in frames) socket.receive(WebSocketMessage.Text(frame))
        task.finish()
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        assertEquals(PAIRED_CREDENTIALS, tv.storedCredentials())
    }

    @Test
    fun aPromptOnReconnectWaitsForTheAnswer() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val controller = tv.controller
        val task = tv.start { controller.connect(null) }
        val socket = tv.socket()
        tv.advance(SamsungTiming.PAIRED_PROMPT_SHOWN)
        // No pairing screen, yet the state says so and the attempt keeps waiting.
        tv.waitForConnection(ConnectionState.Pairing(PairingPrompt.AcceptOnTV))
        assertFalse(socket.closed)
        socket.receive(connectFrame("ws-connect-token-rotated"))
        task.finish()
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
        assertEquals(ROTATED_TOKEN, tv.storedCredentials()?.token)
    }

    @Test
    fun aPromptTheTvEndsOnReconnectTimesOut() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        // "Access Notification" asks every time and nobody answered: the TV ends its own prompt.
        // `PairingTimedOut` is not retried, so no retry brings the prompt back (decision 10).
        val controller = tv.controller
        val timeout = SamsungFixtures.tvFrame("ws-timeout-prompt", "ms.channel.timeOut")
        val task = tv.start { controller.connect(null) }
        val socket = tv.socket()
        tv.advance(SamsungTiming.PAIRED_PROMPT_SHOWN)
        tv.waitForConnection(ConnectionState.Pairing(PairingPrompt.AcceptOnTV))
        socket.receive(WebSocketMessage.Text(timeout))
        assertThrowsTv(TVError.PairingTimedOut) { task.finish() }
        assertEquals(ConnectionState.Failed(TVError.PairingTimedOut), controller.state.value.connection)
        assertTrue(socket.closed)
        assertEquals(PAIRED_CREDENTIALS, tv.storedCredentials())
    }

    @Test
    fun aSilentTvOnReconnectLooksAsleep() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        // No answer at all until our own limit, not even the time-out that ends a real prompt: a TV in
        // standby that took the socket, for example. Asleep, so the session keeps trying (#21).
        val controller = tv.controller
        val task = tv.start { controller.connect(null) }
        tv.run()
        tv.advance(SamsungTiming.PAIRED_PROMPT_SHOWN)
        tv.waitForConnection(ConnectionState.Pairing(PairingPrompt.AcceptOnTV))
        tv.advance(SamsungTiming.PAIRING)
        assertThrowsTv(TVError.TimedOut) { task.finish() }
        assertEquals(ConnectionState.Asleep, controller.state.value.connection)
        assertTrue(tv.socket().closed)
        assertEquals(PAIRED_CREDENTIALS, tv.storedCredentials())
    }

    @Test
    fun aRefusedTokenMeansThePairingIsRevoked() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val denial = SamsungFixtures.tvFrame("ws-unauthorized-deny", "ms.channel.unauthorized")
        val task = tv.start { tv.controller.connect(null) }
        tv.socket().receive(WebSocketMessage.Text(denial))
        assertThrowsTv(TVError.Unauthorized) { task.finish() }
        assertEquals(ConnectionState.Failed(TVError.Unauthorized), tv.controller.state.value.connection)
        assertEquals(PAIRED_CREDENTIALS, tv.storedCredentials())
    }

    @Test
    fun anInstantTimeoutLooksAsleep() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val timeout = SamsungFixtures.tvFrame("ws-timeout-instant", "ms.channel.timeOut")
        val task = tv.start { tv.controller.connect(null) }
        tv.socket().receive(WebSocketMessage.Text(timeout))
        assertThrowsTv(TVError.TimedOut) { task.finish() }
        assertEquals(ConnectionState.Asleep, tv.controller.state.value.connection)
        assertEquals(PAIRED_CREDENTIALS, tv.storedCredentials())
    }

    @Test
    fun aSocketClosedBeforeTheResultIsWorthAnotherAttempt() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val task = tv.start { tv.controller.connect(null) }
        tv.socket().close()
        assertThrowsTv(TVError.ProtocolViolation("Closed before the pairing result")) { task.finish() }
        assertEquals(PAIRED_CREDENTIALS, tv.storedCredentials())
    }

    @Test
    fun aStoredTokenNeverFallsBackToPort8001() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        tv.secureFailure = TransportError.TimedOut
        assertThrowsTv(TVError.TimedOut) { tv.controller.connect(null) }
        assertEquals(listOf(ChannelUrl.SECURE + "&token=48213750"), tv.connector.requests.map { it.url.toString() })
        assertEquals(ConnectionState.Asleep, tv.controller.state.value.connection)
        assertEquals(PAIRED_CREDENTIALS, tv.storedCredentials())
    }

    @Test
    fun aReconnectWithNothingNewWritesNothing() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        tv.failsCredentialWrites = true
        tv.connectPaired()
        assertEquals(ConnectionState.Connected, tv.controller.state.value.connection)
    }

    @Test
    fun aFailedWriteOfARotatedTokenFailsTheReconnect() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        tv.failsCredentialWrites = true
        assertThrowsTv(CREDENTIALS_UNAVAILABLE) { tv.connectPaired("ws-connect-token-rotated") }
        assertTrue(tv.socket().closed)
        assertEquals(PAIRED_CREDENTIALS, tv.storedCredentials())
    }

    @Test
    fun aFailedCredentialReadIsReported() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        tv.failsCredentialReads = true
        assertThrowsTv(CREDENTIALS_UNAVAILABLE) { tv.controller.connect(null) }
        // Neither "never paired" nor "asleep", and nothing reached the network.
        assertEquals(ConnectionState.Failed(CREDENTIALS_UNAVAILABLE), tv.controller.state.value.connection)
        assertTrue(tv.http.requests.isEmpty())
    }
}

/** Samsung connection. */
class SamsungConnectionTest {
    @Test
    fun setsWithoutTokensUsePort8001() = samsungTest(INFO_2016) { tv ->
        val frames = SamsungFixtures.handshakeFrames(SamsungFixtures.load("ws-connect-port8001"))
        val task = tv.start { tv.controller.connect(tv.pairing) }
        val socket = tv.socket()
        for (frame in frames) socket.receive(WebSocketMessage.Text(frame))
        task.finish()
        assertEquals(listOf(ChannelUrl.PLAIN), tv.connector.requests.map { it.url.toString() })
        val stored = assertNotNull(tv.storedCredentials())
        assertNull(stored.token)
        assertNull(stored.pinnedCertificateSha256)
        assertEquals("1", stored.extras["paired"])
    }

    @Test
    fun aTokenTvNeverUsesPort8001() = samsungTest { tv ->
        // Not even when 8002 fails on a first pairing: a TV paired on 8001 has no token, so it would
        // ask again at its next connection (#21). The 8002 failure is the answer.
        tv.secureFailure = TransportError.ConnectionRefused
        val pairing = tv.pairing
        assertThrowsTv(TVError.ConnectionRefused) { tv.controller.connect(pairing) }
        assertEquals(listOf(ChannelUrl.SECURE), tv.connector.requests.map { it.url.toString() })
        assertEquals(ConnectionState.Asleep, tv.controller.state.value.connection)
        assertTrue(pairing.prompts.isEmpty())
        assertEquals(1, pairing.finishCount)
        assertNull(tv.storedCredentials())
    }

    @Test
    fun aTokenTvPairedOnPort8001EarlierMovesToPort8002() =
        samsungTest(credentials = DeviceCredentials(extras = mapOf("paired" to "1"))) { tv ->
            // Builds before #21 could pair a token TV on 8001: "paired", but no token and no pin. Its next
            // connection goes to 8002, where the TV asks once more; the token it hands out then stays.
            tv.connectPaired("ws-connect-token-new")
            assertEquals(ConnectionState.Connected, tv.controller.state.value.connection)
            val request = assertNotNull(tv.connector.requests.firstOrNull())
            assertEquals(1, tv.connector.requests.size)
            assertEquals(ChannelUrl.SECURE, request.url.toString())
            assertEquals(ServerTrust.TrustOnFirstUse(null), request.trust)
            val stored = assertNotNull(tv.storedCredentials())
            assertEquals(TOKEN, stored.token)
            assertEquals(CERTIFICATE.sha256, stored.pinnedCertificateSha256)
        }

    @Test
    fun aChangedCertificateStopsTheConnection() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        tv.certificate = PeerCertificate(der = Bytes.of(0x30, 0x00), sha256 = Bytes.of(ByteArray(32) { 0xCD.toByte() }))
        assertThrowsTv(TVError.CertificateChanged) { tv.controller.connect(null) }
        assertEquals(1, tv.connector.requests.size)
        assertTrue(tv.socket().closed)
        assertEquals(ConnectionState.Failed(TVError.CertificateChanged), tv.controller.state.value.connection)
        // Token and old pin stay: replacing the pin is the user's decision, never the adapter's.
        assertEquals(PAIRED_CREDENTIALS, tv.storedCredentials())
    }

    @Test
    fun encryptedSeriesAreUnsupported() = samsungTest(INFO_2015, PAIRED_CREDENTIALS) { tv ->
        assertThrowsTv(TVError.Unsupported) { tv.controller.connect(null) }
        assertEquals(0, tv.socketCount)
        assertEquals(ConnectionState.Failed(TVError.Unsupported), tv.controller.state.value.connection)
    }

    @Test
    fun aTvInStandbyCountsAsAsleep() = samsungTest(INFO_2020_STANDBY, PAIRED_CREDENTIALS) { tv ->
        assertThrowsTv(TVError.Unreachable) { tv.controller.connect(null) }
        assertEquals(0, tv.socketCount)
        assertEquals(ConnectionState.Asleep, tv.controller.state.value.connection)
        assertEquals(setOf(Capability.PowerOn), tv.controller.state.value.capabilities)
    }

    @Test
    fun anUnreachableTvCountsAsAsleep() = samsungTest(info = null, credentials = PAIRED_CREDENTIALS) { tv ->
        assertThrowsTv(TVError.TimedOut) { tv.controller.connect(null) }
        assertEquals(SamsungTiming.DEVICE_INFO_ATTEMPTS, tv.http.requests.size)
        assertEquals(ConnectionState.Asleep, tv.controller.state.value.connection)
    }

    @Test
    fun concurrentConnectsShareOneAttempt() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val controller = tv.controller
        val frames = SamsungFixtures.handshakeFrames(SamsungFixtures.load("ws-connect-token-reuse"))
        val first = tv.start { controller.connect(null) }
        val socket = tv.socket()
        val second = tv.start { controller.connect(null) }
        tv.run()
        for (frame in frames) socket.receive(WebSocketMessage.Text(frame))
        first.finish()
        second.finish()
        assertEquals(1, tv.socketCount)
    }

    @Test
    fun disconnectClosesTheChannel() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired()
        tv.controller.disconnect()
        assertTrue(socket.closed)
        assertEquals(ConnectionState.Disconnected, tv.controller.state.value.connection)
        assertThrowsTv(TVError.Unreachable) { tv.controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap)) }
        tv.connectPaired()
        assertEquals(2, tv.socketCount)
    }

    @Test
    fun disconnectCancelsAPairingInProgress() = samsungTest { tv ->
        val controller = tv.controller
        val pairing = tv.pairing
        val task = tv.start { controller.connect(pairing) }
        tv.run()
        tv.advance(SamsungTiming.PROMPT_SHOWN)
        tv.waitForConnection(ConnectionState.Pairing(PairingPrompt.AcceptOnTV))
        controller.disconnect()
        assertThrowsTv(TVError.Cancelled) { task.finish() }
        assertEquals(ConnectionState.Disconnected, controller.state.value.connection)
        assertTrue(tv.socket().closed)
        assertEquals(1, pairing.finishCount)
    }

    /**
     * Android only: a coroutine can be cancelled before it starts, a Swift task cannot. An attempt
     * that a disconnect stops before it ran still ends the pairing screen, and touches no network.
     */
    @Test
    fun aDisconnectBeforeTheAttemptRanEndsItAtOnce() = samsungTest { tv ->
        val pairing = tv.pairing
        val connect = tv.start { tv.controller.connect(pairing) }
        val stop = tv.start { tv.controller.disconnect() }
        tv.run()
        assertThrowsTv(TVError.Cancelled) { connect.finish() }
        stop.finish()
        assertEquals(ConnectionState.Disconnected, tv.controller.state.value.connection)
        assertEquals(1, pairing.finishCount)
        assertTrue(tv.http.requests.isEmpty())
        assertEquals(0, tv.socketCount)
    }

    @Test
    fun aDroppedChannelDisconnects() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired()
        // A dead socket: TCP keep-alive gave up.
        socket.fail(TransportError.TimedOut)
        tv.waitForConnection(ConnectionState.Disconnected)
        assertEquals(setOf(Capability.PowerOn), tv.controller.state.value.capabilities)
        assertThrowsTv(TVError.Unreachable) { tv.controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap)) }
        // A drop is no lost pairing: everything stored stays (#21).
        assertEquals(PAIRED_CREDENTIALS, tv.storedCredentials())
    }

    @Test
    fun publishesWhatTheTvSupports() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        tv.connectPaired()
        val state = tv.controller.state.value
        assertEquals(
            SamsungTizenController.BASE_CAPABILITIES + Capability.PowerOn,
            state.capabilities,
        )
        assertEquals(SamsungKeys.SUPPORTED, state.supportedKeys)
        assertEquals(SamsungKeys.SUPPORTED, state.holdableKeys)
        assertFalse(state.isTextInputFocused)
    }

    @Test
    fun theRefreshedDeviceCarriesWhatTheTvReported() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        assertNull(tv.controller.refreshedDevice())
        tv.connectPaired()
        val refreshed = assertNotNull(tv.controller.refreshedDevice())
        assertEquals(DEVICE_ID, refreshed.id)
        assertEquals("[TV] Samsung 6 Series (55)", refreshed.name)
        assertEquals("Samsung", refreshed.manufacturer)
        assertEquals("UE55MU6400", refreshed.model)
        assertEquals(MacAddress.parse(MAC), refreshed.macAddress)
        assertEquals(setOf("uuid:3f688ac0-3687-4145-b4ff-da4c40c6eb6d"), refreshed.hardwareIds)
        assertEquals(
            SamsungTizenController.BASE_CAPABILITIES + Capability.PowerOn,
            refreshed.capabilities,
        )
    }

    @Test
    fun theAdapterMakesASamsungController() {
        val device = TVDevice(tvProtocol = TVProtocol.SamsungTizen, name = "TV", host = HOST)
        val dependencies = AdapterDependencies(
            webSockets = FakeWebSocketConnector(failingWith = TransportError.ConnectionRefused),
            http = FakeHttpClient { _ -> throw TransportError.ConnectionRefused },
            streams = FakeStreamConnector(failingWith = TransportError.ConnectionRefused),
            datagrams = FakeDatagramSender(),
            clientIdentities = FakeClientIdentityProvider { _, _ -> throw TransportError.ConnectionRefused },
            credentials = InMemoryCredentialStore(),
            clientName = "Telemote",
        )
        val controller = SamsungAdapter.makeController(device, dependencies)
        assertEquals(TVProtocol.SamsungTizen, SamsungAdapter.tvProtocol)
        assertIs<SamsungTizenController>(controller)
        assertEquals(device, controller.device)
    }
}
