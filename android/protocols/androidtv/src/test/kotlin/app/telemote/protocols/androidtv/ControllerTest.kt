package app.telemote.protocols.androidtv

import app.telemote.core.Bytes
import app.telemote.core.Capability
import app.telemote.core.CodeFormat
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.KeyAction
import app.telemote.core.PairingPrompt
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.core.VolumeState
import app.telemote.transport.ServerTrust
import app.telemote.transport.TransportError
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class ControllerPairingTest {
    @Test
    fun pairsWithTheCodeTheTvShows() = runTest {
        val harness = ControllerHarness(this)
        val pairing = ScriptedPairing(listOf("fc a1 b2"))
        harness.controller.connect(pairing)
        assertEquals(ConnectionState.Connected, harness.connection)
        assertEquals(listOf<PairingPrompt>(PairingPrompt.EnterCode(CodeFormat.SIX_HEX)), pairing.prompts)
        assertEquals(listOf(1), pairing.attempts)
        assertEquals(1, pairing.finishCount)
        val sent = harness.tv.pairingConnections.first().sent.map { it.hex() }
        val expected = listOf("c2tv_pairing_request", "c2tv_options", "c2tv_configuration", "c2tv_secret").map {
            AndroidTvFixtures.pairingMessage(it).frameHex
        }
        assertEquals(expected, sent)
        assertTrue(harness.tv.pairingConnections.first().closed)
        assertEquals(listOf(6_467, 6_466), harness.tv.ports)
        for (request in harness.tv.requests) {
            assertEquals(ServerTrust.TrustOnFirstUse(pinnedSha256 = null), request.tls)
            assertEquals(harness.vector.clientCertificate, request.clientIdentity?.certificateDer)
        }
        val stored = harness.storedCredentials()
        assertEquals(harness.tv.certificate.sha256, stored?.pinnedCertificateSha256)
        assertEquals(CredentialKey.PAIRING_VERSION, stored?.extras?.get(CredentialKey.PAIRING))
        // The app deletes this identity on account deletion, under the public label.
        assertEquals(listOf(AndroidTvAdapter.CLIENT_IDENTITY_LABEL), harness.identityRequests)
    }

    /**
     * A read that waits on a socket ends only when the socket closes, not when its coroutine is
     * cancelled: pairing closes its connection before it waits for its reader.
     */
    @Test
    fun pairingEndsReadsThatWaitOnTheSocket() = runTest {
        val harness = ControllerHarness(this, FakeAndroidTv.Script(blockingReads = true))
        val connecting = async { runCatching { harness.controller.connect(ScriptedPairing(listOf("FCA1B2"))) } }
        try {
            runCurrent()
            assertTrue(connecting.isCompleted, "connect waits for a read that never ends")
            assertNull(connecting.await().exceptionOrNull())
            assertEquals(ConnectionState.Connected, harness.connection)
            assertTrue(harness.tv.pairingConnections.first().closed)
            harness.controller.disconnect()
            assertTrue(harness.control().closed)
        } finally {
            harness.tv.releaseBlockedReads()
        }
    }

    @Test
    fun aCodeWithAWrongCheckByteIsAskedAgainLocally() = runTest {
        val harness = ControllerHarness(this)
        val pairing = ScriptedPairing(listOf("FDA1B2", "12345", "FCA1B2"))
        harness.controller.connect(pairing)
        assertEquals(ConnectionState.Connected, harness.connection)
        assertEquals(listOf(1, 2, 3), pairing.attempts)
        assertEquals(1, harness.tv.pairingConnections.size)
        assertEquals(4, harness.tv.pairingConnections.first().sent.size)
    }

    @Test
    fun aRefusedSecretStartsOverWithANewCode() = runTest {
        val script = FakeAndroidTv.Script(secretReplies = listOf(FakeAndroidTv.SecretReply.BadSecret, FakeAndroidTv.SecretReply.Accept))
        val harness = ControllerHarness(this, script)
        val pairing = ScriptedPairing(listOf("FCA1B2", "FCA1B2"))
        harness.controller.connect(pairing)
        assertEquals(ConnectionState.Connected, harness.connection)
        assertEquals(listOf(1, 2), pairing.attempts)
        assertEquals(2, pairing.prompts.size)
        assertEquals(2, harness.tv.pairingConnections.size)
    }

    @Test
    fun theTvClosingItsDialogShowsANewCode() = runTest {
        val harness = ControllerHarness(this)
        val pairing = ManualPairing()
        val connecting = async { harness.controller.connect(pairing) }
        runCurrent()
        assertEquals(1, pairing.pendingAttempt)
        assertEquals(ConnectionState.Pairing(PairingPrompt.EnterCode(CodeFormat.SIX_HEX)), harness.connection)
        harness.tv.pairingConnections.first().fail(TransportError.Closed)
        runCurrent()
        assertEquals(2, pairing.pendingAttempt)
        assertEquals(2, harness.tv.pairingConnections.size)
        pairing.submit("FCA1B2")
        connecting.await()
        assertEquals(ConnectionState.Connected, harness.connection)
        assertEquals(1, pairing.finishCount)
    }

    @Test
    fun cancellingThePairingScreenStops() = runTest {
        val harness = ControllerHarness(this)
        val pairing = ScriptedPairing(emptyList())
        assertTvError(TVError.Cancelled) { harness.controller.connect(pairing) }
        assertEquals(ConnectionState.Disconnected, harness.connection)
        assertEquals(1, pairing.finishCount)
        assertNull(harness.storedCredentials())
        assertTrue(harness.tv.pairingConnections.first().closed)
    }

    @Test
    fun disconnectEndsAConnectThatIsStillRunning() = runTest {
        val harness = ControllerHarness(this)
        val pairing = ManualPairing()
        // The caller's failure is its result: a failed child would end the test's scope.
        val connecting = async { runCatching { harness.controller.connect(pairing) } }
        runCurrent()
        assertEquals(1, pairing.pendingAttempt)
        harness.controller.disconnect()
        assertEquals(TVError.Cancelled, connecting.await().exceptionOrNull())
        assertEquals(ConnectionState.Disconnected, harness.connection)
        assertTrue(harness.tv.pairingConnections.first().closed)
        assertEquals(1, pairing.finishCount)
    }

    /** A cancelled caller gets its own `CancellationException` (iOS: `TVError.cancelled`). */
    @Test
    fun cancellingTheConnectingCoroutineStopsIt() = runTest {
        val harness = ControllerHarness(this)
        val pairing = ManualPairing()
        val connecting = async { harness.controller.connect(pairing) }
        runCurrent()
        assertEquals(1, pairing.pendingAttempt)
        connecting.cancel()
        assertFailsWith<CancellationException> { connecting.await() }
        runCurrent()
        assertEquals(ConnectionState.Disconnected, harness.connection)
        assertTrue(harness.tv.pairingConnections.first().closed)
    }

    @Test
    fun theTvRefusingPairingFails() = runTest {
        val harness = ControllerHarness(this, FakeAndroidTv.Script(pairingRequestStatus = PoloStatus.Error))
        assertTvError(TVError.PairingRejected) { harness.controller.connect(ScriptedPairing(listOf("FCA1B2"))) }
        assertEquals(ConnectionState.Failed(TVError.PairingRejected), harness.connection)
    }

    @Test
    fun tooManyWrongCodesFail() = runTest {
        val harness = ControllerHarness(this)
        val pairing = ScriptedPairing(List(20) { "FDA1B2" })
        assertTvError(TVError.InvalidPairingCode) { harness.controller.connect(pairing) }
        assertEquals((1..PairingFlow.MAXIMUM_CODE_REQUESTS).toList(), pairing.attempts)
    }

    @Test
    fun withoutAPairingScreenAnUnpairedTvNeedsPairing() = runTest {
        val harness = ControllerHarness(this)
        assertTvError(TVError.PairingRequired) { harness.controller.connect(null) }
        assertEquals(ConnectionState.Failed(TVError.PairingRequired), harness.connection)
        assertTrue(harness.tv.requests.isEmpty())
        // No client key is made for a TV that cannot pair now.
        assertTrue(harness.identityRequests.isEmpty())
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ControllerControlTest {
    private suspend fun TestScope.connected(features: Int = 639): ControllerHarness {
        val script = FakeAndroidTv.Script(knowsClient = true, features = features)
        val harness = ControllerHarness(this, script, ControllerHarness.PAIRED)
        harness.controller.connect(null)
        return harness
    }

    /** Lets the silence watch run [count] checks. */
    private fun TestScope.passSilenceChecks(count: Int) {
        repeat(count) {
            advanceTimeBy(AndroidTvRemoteController.SILENCE_CHECK_INTERVAL)
            runCurrent()
        }
    }

    private fun lastSent(harness: ControllerHarness): String? = harness.control().sent.lastOrNull()?.hex()

    @Test
    fun aPairedTvConnectsWithItsPin() = runTest {
        val harness = connected()
        assertEquals(listOf(6_466), harness.tv.ports)
        val request = harness.tv.requests.first()
        assertEquals(ServerTrust.TrustOnFirstUse(pinnedSha256 = ControllerHarness.PIN), request.tls)
        assertEquals("192.168.1.20", request.host)
        val expected = listOf("c2tv_configure", "c2tv_set_active").map { AndroidTvFixtures.controlMessage(it).frameHex }
        assertEquals(expected, harness.control().sent.map { it.hex() })
        val state = harness.controller.state.value
        assertEquals(ConnectionState.Connected, state.connection)
        assertTrue(Capability.Dpad in state.capabilities)
        assertTrue(Capability.Keyboard in state.capabilities)
        assertEquals(AndroidKeyCode.supportedKeys, state.holdableKeys)
        assertEquals(VolumeState(level = 10, isMuted = false), state.volume)
    }

    @Test
    fun pingsGetPongs() = runTest {
        val harness = connected()
        harness.tv.send(RemoteMessage(pingRequest = RemotePingRequest(val1 = 25, val2 = 1_234_567)))
        runCurrent()
        assertEquals(frame("4a020819"), lastSent(harness))
    }

    @Test
    fun commandsBecomeFrames() = runTest {
        val harness = connected()
        harness.controller.perform(Command.Key(RemoteKey.Up, KeyAction.Tap))
        assertEquals(frame("520408131003"), lastSent(harness))
        // Both deletes go out in one write.
        harness.controller.perform(Command.DeleteBackward(2))
        val delete = frame("520408431003")
        assertEquals(delete + delete, lastSent(harness))
        val before = harness.control().sent.size
        harness.controller.perform(Command.PowerOn)
        assertEquals(before, harness.control().sent.size)
        assertTvError(TVError.Unsupported) { harness.controller.perform(Command.SetVolume(20)) }
        assertTvError(TVError.Unsupported) { harness.controller.perform(Command.Key(RemoteKey.Input, KeyAction.Tap)) }
        assertTvError(TVError.Unsupported) { harness.controller.perform(Command.SwitchInput("hdmi1")) }
        assertTvError(TVError.Unsupported) { harness.controller.inputs() }
    }

    @Test
    fun reportsFromTheTvUpdateTheState() = runTest {
        val harness = connected()
        val field = RemoteMessage.decode(AndroidTvFixtures.controlMessage("tv2c_ime_key_inject_text_field").payload)
        harness.tv.send(field, RemoteMessage(setVolumeLevel = RemoteSetVolumeLevel(volumeMax = 50u, volumeLevel = 25u)))
        runCurrent()
        val state = harness.controller.state.value
        assertTrue(state.isTextInputFocused)
        assertEquals(VolumeState(level = 50, isMuted = false), state.volume)
        assertEquals("com.google.android.katniss", state.foregroundAppId)
        harness.controller.perform(Command.Text("stranger"))
        assertEquals(AndroidTvFixtures.controlMessage("c2tv_ime_batch_edit").frameHex, lastSent(harness))
    }

    @Test
    fun voiceIsNeitherOfferedNorAnswered() = runTest {
        val harness = connected()
        val control = harness.control()
        val decoder = FrameDecoder()
        val handshake = control.sent.flatMap { decoder.append(it) }.map { RemoteMessage.decode(it) }
        // The TV announces VOICE (639). Telemote never offers it: voice search is speech-to-text on
        // the phone, typed into the TV (spec §6.4, §8).
        val configure = handshake.firstNotNullOf { it.configure }
        val setActive = handshake.firstNotNullOf { it.setActive }
        assertFalse(RemoteFeatures.VOICE in RemoteFeatures(configure.code1))
        assertFalse(RemoteFeatures.VOICE in RemoteFeatures(setActive.active))
        // Voice messages from the TV decode and change nothing; only the ping after them is answered.
        val voice = listOf("tv2c_voice_begin", "tv2c_voice_payload_end_of_speech").map { AndroidTvFixtures.controlMessage(it).payload }
        val decoded = voice.map { RemoteMessage.decode(it) }
        assertTrue(decoded.first().voiceBegin != null)
        assertTrue(decoded.last().voicePayload != null)
        val before = control.sent.size
        control.receive(Framing.frames(voice + RemoteMessage(pingRequest = RemotePingRequest(val1 = 7)).serialized()))
        runCurrent()
        assertEquals(Framing.frame(RemoteMessage(pingResponse = RemotePingResponse(val1 = 7)).serialized()).hex(), lastSent(harness))
        assertEquals(before + 1, control.sent.size)
        val state = harness.controller.state.value
        assertEquals(ConnectionState.Connected, state.connection)
        assertFalse(Capability.VoiceSearch in state.capabilities)
    }

    @Test
    fun undecodableMessagesAreSkipped() = runTest {
        val harness = connected()
        val ping = RemoteMessage(pingRequest = RemotePingRequest(val1 = 3)).serialized()
        harness.control().receive(Framing.frames(listOf(byteArrayOf(0x56), ping)))
        runCurrent()
        assertEquals(Framing.frame(RemoteMessage(pingResponse = RemotePingResponse(val1 = 3)).serialized()).hex(), lastSent(harness))
        assertEquals(ConnectionState.Connected, harness.connection)
    }

    @Test
    fun aFramingErrorEndsTheConnection() = runTest {
        val harness = connected()
        harness.control().receive(Bytes.of(0x81, 0x80, 0x04))
        runCurrent()
        assertEquals(ConnectionState.Failed(TVError.ProtocolViolation("frame_too_large")), harness.connection)
        assertTrue(harness.control().closed)
    }

    @Test
    fun theTvClosingTheConnectionPublishesDisconnected() = runTest {
        val harness = connected()
        harness.control().fail(TransportError.Closed)
        runCurrent()
        assertEquals(ConnectionState.Disconnected, harness.connection)
        assertTvError(TVError.Unreachable) { harness.controller.perform(Command.Key(RemoteKey.Up, KeyAction.Tap)) }
        assertTrue(Capability.Dpad in harness.controller.state.value.capabilities)
    }

    @Test
    fun silenceDisconnectsOnceTheTvHasPinged() = runTest {
        val harness = connected()
        // The watch starts at the TV's first ping on the connection.
        assertFalse(harness.controller.isWatchingSilence)
        harness.tv.send(RemoteMessage(pingRequest = RemotePingRequest(val1 = 1)))
        runCurrent()
        assertTrue(harness.controller.isWatchingSilence)
        passSilenceChecks(7)
        assertEquals(ConnectionState.Connected, harness.connection)
        passSilenceChecks(1)
        assertEquals(ConnectionState.Disconnected, harness.connection)
        assertTrue(harness.control().closed)
    }

    @Test
    fun aTvThatHasNotPingedIsNotWatchedForSilence() = runTest {
        // Some TVs announce pings and never send one (§9 "Idle"): their silence means nothing.
        val harness = connected()
        harness.tv.send(RemoteMessage(setVolumeLevel = RemoteSetVolumeLevel(volumeMax = 100u, volumeLevel = 12u)))
        runCurrent()
        assertEquals(12, harness.controller.state.value.volume?.level)
        assertFalse(harness.controller.isWatchingSilence)
        passSilenceChecks(20)
        assertEquals(ConnectionState.Connected, harness.connection)
    }

    @Test
    fun commandsCountAsActivity() = runTest {
        // A TV does not ping while commands arrive (§7.3), so a remote in use stays connected.
        val harness = connected()
        harness.tv.send(RemoteMessage(pingRequest = RemotePingRequest(val1 = 1)))
        runCurrent()
        for (check in 1..12) {
            passSilenceChecks(1)
            if (check % 2 == 0) harness.controller.perform(Command.Key(RemoteKey.Down, KeyAction.Tap))
        }
        // 24 s without a word from the TV, but a command every 4 s.
        assertEquals(ConnectionState.Connected, harness.connection)
        // Once the commands stop, the silence counts again.
        passSilenceChecks(8)
        assertEquals(ConnectionState.Disconnected, harness.connection)
    }

    @Test
    fun aTvWithoutPingsIsNotWatchedForSilence() = runTest {
        val harness = connected(features = 622)
        assertEquals(ConnectionState.Connected, harness.connection)
        assertFalse(harness.controller.isWatchingSilence)
    }

    @Test
    fun disconnectClosesEverything() = runTest {
        val harness = connected()
        harness.controller.disconnect()
        assertEquals(ConnectionState.Disconnected, harness.connection)
        assertTrue(harness.control().closed)
        assertNull(harness.controller.readerJob)
        harness.controller.connect(null)
        assertEquals(ConnectionState.Connected, harness.connection)
        assertEquals(2, harness.tv.controlConnections.size)
    }

    @Test
    fun commandsBeforeConnectingFail() = runTest {
        val harness = ControllerHarness(this, credentials = ControllerHarness.PAIRED)
        assertTvError(TVError.Unreachable) { harness.controller.perform(Command.Key(RemoteKey.Up, KeyAction.Tap)) }
        assertTvError(TVError.Unsupported) { harness.controller.perform(Command.PointerClick) }
    }

    @Test
    fun stateUpdatesStreamEveryChange() = runTest {
        val harness = ControllerHarness(this, FakeAndroidTv.Script(knowsClient = true), ControllerHarness.PAIRED)
        val phases = ArrayList<ConnectionState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            harness.controller.state.collect { phases += it.connection }
        }
        harness.controller.connect(null)
        runCurrent()
        val untilConnected = phases.take(phases.indexOf(ConnectionState.Connected) + 1)
        assertEquals(listOf(ConnectionState.Disconnected, ConnectionState.Connecting, ConnectionState.Connected), untilConnected)
    }

    @Test
    fun theAdapterMakesDisconnectedControllers() = runTest {
        val harness = ControllerHarness(this)
        val controller = AndroidTvAdapter.makeController(harness.device, harness.dependencies)
        assertEquals(TVProtocol.AndroidTvRemote, AndroidTvAdapter.tvProtocol)
        // Changing the label would make every paired TV ask to pair again.
        assertEquals("androidtv", AndroidTvAdapter.CLIENT_IDENTITY_LABEL)
        assertIs<AndroidTvRemoteController>(controller)
        assertEquals(harness.device, controller.device)
        assertEquals(ControllerState(), controller.state.value)
        assertTrue(harness.tv.requests.isEmpty())
    }
}
