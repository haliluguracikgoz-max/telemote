package app.telemote.core

import app.telemote.core.testing.ConnectStep
import app.telemote.core.testing.FakePairing
import app.telemote.core.testing.FakeTVController
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource

/**
 * Ported from RemoteCoreTests/SessionPersistenceTests.swift. A paired TV stays paired (#21): the
 * session keeps trying a TV that does not answer while the app is in the foreground, shows the TV's
 * prompt during an automatic reconnect, gives up only when the TV refuses the stored pairing, and
 * never deletes stored secrets.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionPersistenceTest {
    private val mac = checkNotNull(MacAddress.parse("02:00:00:00:00:21"))

    @Test
    fun theAppKeepsTryingUpToEvery30Seconds() {
        val configuration = SessionManager.Configuration()
        assertTrue(configuration.keepsTrying)
        assertEquals(30.seconds, configuration.backoff.maximum)
    }

    @Test
    fun onlyARefusalOrAMissingPairingNeedsPairing() {
        val errors = listOf(
            TVError.Unreachable, TVError.ConnectionRefused, TVError.TimedOut, TVError.PairingRequired,
            TVError.PairingRejected, TVError.PairingTimedOut, TVError.InvalidPairingCode, TVError.Unauthorized,
            TVError.Unsupported, TVError.LimitedMode, TVError.CertificateChanged, TVError.UntrustedHost,
            TVError.ProtocolViolation("x"), TVError.DisabledRemotely, TVError.Cancelled,
        )
        assertEquals(
            listOf(TVError.PairingRequired, TVError.PairingRejected, TVError.Unauthorized),
            errors.filter { it.needsPairing },
        )
    }

    // A TV that does not answer

    @Test
    fun keepsTryingATVThatDoesNotAnswer() = runTest {
        val harness = SessionHarness(this)
        val (manager, fake) = harness.asleep(
            sampleDevice(mac = mac),
            listOf(
                ConnectStep.Fail(TVError.Unreachable),
                ConnectStep.Fail(TVError.TimedOut),
                ConnectStep.Fail(TVError.TimedOut),
                ConnectStep.Fail(TVError.Unreachable),
                ConnectStep.Succeed,
            ),
            KEEPS_TRYING,
        )
        val shown = connections(manager, until = ConnectionState.Connected)
        // The pause grows from where the first run stopped to the backoff's maximum, and stays.
        for (seconds in listOf(2, 4, 8, 8, 8)) {
            expectPause(fake, seconds.seconds)
        }
        // No flicker while it tries: the TV shows as asleep until it answers.
        assertEquals(listOf(ConnectionState.Asleep, ConnectionState.Connected), shown.await())
        assertEquals(6, fake.connects.value)
        assertEquals(List(6) { false }, fake.pairingFlags)
        // Trying never switches the TV on.
        assertEquals(0, harness.waker.wakes.value)
    }

    @Test
    fun aFailureThatMayPassNeverNeedsPairing() = runTest {
        val (manager, fake) = SessionHarness(this).connected(
            configuration = testingConfiguration(attempts = 2, keepsTrying = true),
        )
        val badFrame = TVError.ProtocolViolation("bad frame")
        fake.script(List(3) { ConnectStep.Fail(badFrame) } + ConnectStep.Succeed)
        fake.simulateDrop()
        runCurrent()
        expectPause(fake, 1.seconds)
        expectPause(fake, 2.seconds)
        // The reconnect ran out of attempts; the session keeps trying by itself.
        val failed = manager.waitForState { it.connection == ConnectionState.Failed(badFrame) }
        assertFalse(failed.needsPairing)
        expectPause(fake, 4.seconds)
        expectPause(fake, 8.seconds)
        manager.waitForState { it.isConnected }
        assertEquals(5, fake.connects.value)
    }

    @Test
    fun anUnansweredPromptOnTheTVIsNotAskedAgain() = runTest {
        val (manager, fake) = SessionHarness(this).connected(configuration = KEEPS_TRYING)
        fake.script(listOf(ConnectStep.Fail(TVError.PairingTimedOut), ConnectStep.Succeed))
        fake.simulateDrop()
        runCurrent()
        expectPause(fake, 1.seconds)
        val unanswered = manager.waitForState { it.connection == ConnectionState.Failed(TVError.PairingTimedOut) }
        // The TV did not refuse, so the pairing is not lost. But another attempt would make the TV
        // ask again, which the app never does by itself: it waits for the user.
        assertFalse(unanswered.needsPairing)
        advance(60.seconds)
        Nudge.Foreground.apply(manager)
        Nudge.NetworkChange.apply(manager)
        runCurrent()
        assertEquals(2, fake.connects.value)
        // Try again.
        manager.reconnect()
        assertTrue(manager.state.value.isConnected)
        assertEquals(3, fake.connects.value)
    }

    @ParameterizedTest
    @MethodSource("refusals")
    fun onlyARefusalOfTheStoredPairingStopsTrying(refusal: TVError) = runTest {
        val (manager, fake) = SessionHarness(this).asleep(
            sampleDevice(),
            listOf(ConnectStep.Fail(refusal)),
            KEEPS_TRYING,
        )
        expectPause(fake, 2.seconds)
        val lost = manager.waitForState { it.connection == ConnectionState.Failed(refusal) }
        assertTrue(lost.needsPairing)
        assertEquals(2, fake.connects.value)
        advance(60.seconds)
        assertEquals(2, fake.connects.value)
    }

    @Test
    fun findsATVSwitchedOffFromTheAppWhenItComesBack() = runTest {
        val harness = SessionHarness(this)
        val (manager, fake) = harness.connected(sampleDevice(mac = mac), KEEPS_TRYING)
        manager.send(Command.PowerOff)
        fake.script(listOf(ConnectStep.Fail(TVError.Unreachable), ConnectStep.Succeed))
        fake.simulateDrop()
        manager.waitForState { it.connection == ConnectionState.Asleep }
        expectPause(fake, 2.seconds)
        // Switched on again with its own remote.
        expectPause(fake, 4.seconds)
        manager.waitForState { it.isConnected }
        assertEquals(3, fake.connects.value)
        assertEquals(0, harness.waker.wakes.value)
    }

    @Test
    fun aPairingScreenThatTimedOutIsNotRetried() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice()
        val fake = FakeTVController(device, steps = listOf(ConnectStep.Fail(TVError.PairingTimedOut)))
        harness.factory.register(fake)
        val manager = harness.makeManager(KEEPS_TRYING)
        assertEquals(
            TVError.PairingTimedOut,
            assertFailsWith<TVError> { manager.connect(device, FakePairing()) },
        )
        // The TV may not be paired at all, so it gets no new prompt every few seconds.
        assertEquals(ConnectionState.Failed(TVError.PairingTimedOut), manager.state.value.connection)
        advance(60.seconds)
        assertEquals(1, fake.connects.value)
    }

    // The TV's prompt during an automatic reconnect

    @Test
    fun waitsForAllowOnTheTVDuringAReconnect() = runTest {
        val (manager, fake) = SessionHarness(this).connected(configuration = KEEPS_TRYING)
        fake.script(listOf(ConnectStep.Hang))
        fake.simulateDrop()
        runCurrent()
        expectPause(fake, 1.seconds)
        fake.publishState(ALLOW_ON_TV)
        val asking = manager.waitForState { it.connection == ASKING }
        // The remote keeps its layout while the TV asks, and the session has no timeout of its own.
        assertEquals(FakeTVController.CONNECTED.capabilities, asking.controller.capabilities)
        advance(60.seconds)
        assertEquals(ASKING, manager.state.value.connection)
        fake.finishConnect()
        manager.waitForState { it.isConnected }
        assertEquals(2, fake.connects.value)
    }

    @Test
    fun theForegroundAndANetworkChangeLeaveThePromptOnTheTV() = runTest {
        val (manager, fake) = SessionHarness(this).asleep(
            sampleDevice(),
            listOf(ConnectStep.Hang),
            KEEPS_TRYING,
        )
        expectPause(fake, 2.seconds)
        val shown = connections(manager, until = ConnectionState.Connected)
        fake.publishState(ALLOW_ON_TV)
        manager.waitForState { it.connection == ASKING }
        manager.enterForeground()
        manager.networkDidChange()
        assertEquals(ASKING, manager.state.value.connection)
        assertEquals(0, fake.disconnects.value)
        fake.finishConnect()
        manager.waitForState { it.isConnected }
        assertEquals(2, fake.connects.value)
        // From the prompt straight to connected.
        assertEquals(listOf(ConnectionState.Asleep, ASKING, ConnectionState.Connected), shown.await())
    }

    // Foreground, network changes and the background

    @ParameterizedTest
    @EnumSource(Nudge::class)
    fun aNudgeTriesATVThatDoesNotAnswerAtOnce(nudge: Nudge) = runTest {
        val (manager, fake) = SessionHarness(this).asleep(
            sampleDevice(),
            listOf(ConnectStep.Succeed),
            KEEPS_TRYING,
        )
        runCurrent()
        nudge.apply(manager)
        // Waiting lets virtual time run on: a nudge that waited for the backoff would show here.
        manager.waitForState { it.isConnected }
        assertEquals(2, fake.connects.value)
        assertEquals(0L, testScheduler.currentTime)
    }

    @ParameterizedTest
    @EnumSource(Nudge::class)
    fun aNudgeCutsTheBackoffOfAReconnectShort(nudge: Nudge) = runTest {
        val (manager, fake) = SessionHarness(this).connected(
            configuration = testingConfiguration(keepsTrying = true, initialBackoff = 8.seconds),
        )
        fake.simulateDrop()
        manager.waitForState { it.connection == ConnectionState.Reconnecting(1) }
        runCurrent()
        nudge.apply(manager)
        manager.waitForState { it.isConnected }
        assertEquals(2, fake.connects.value)
        assertEquals(0L, testScheduler.currentTime)
    }

    /** "Test again" in the help center: the user closes it before the TV answers. */
    @Test
    fun theSessionGoesOnWhenNobodyWaitsForTryAgain() = runTest {
        val (manager, fake) = SessionHarness(this).asleep(
            sampleDevice(),
            listOf(ConnectStep.Hang, ConnectStep.Succeed),
            KEEPS_TRYING,
        )
        val waiting = launch { manager.reconnect() }
        fake.connects.waitFor(2)
        waiting.cancelAndJoin()
        assertTrue(waiting.isCancelled)
        runCurrent()
        // Only the wait ended, not the attempt: the TV never shows as disconnected.
        assertEquals(ConnectionState.Reconnecting(1), manager.state.value.connection)
        fake.failConnect(TVError.TimedOut)
        runCurrent()
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        expectPause(fake, 2.seconds)
        assertTrue(manager.state.value.isConnected)
    }

    /** The same when the user closes it while the attempt is being started. */
    @Test
    fun theSessionGoesOnWhenTheCallerLeavesWhileTryAgainStarts() = runTest {
        val (manager, fake) = SessionHarness(this).asleep(
            sampleDevice(),
            listOf(ConnectStep.Hang),
            KEEPS_TRYING,
        )
        val waiting = launch { manager.reconnect() }
        // Unconfined: it sees the state at once, before the attempt exists.
        launch(UnconfinedTestDispatcher(testScheduler)) {
            manager.waitForState { it.connection == ConnectionState.Reconnecting(1) }
            assertEquals(1, fake.connects.value)
            waiting.cancel()
        }
        waiting.join()
        assertTrue(waiting.isCancelled)
        runCurrent()
        assertEquals(2, fake.connects.value)
        assertEquals(ConnectionState.Reconnecting(1), manager.state.value.connection)
        fake.finishConnect()
        runCurrent()
        assertTrue(manager.state.value.isConnected)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun aNetworkChangeLeavesAConnectedTVAlone() = runTest {
        val (manager, fake) = SessionHarness(this).connected(configuration = KEEPS_TRYING)
        manager.networkDidChange()
        runCurrent()
        assertTrue(manager.state.value.isConnected)
        assertEquals(1, fake.connects.value)
        assertEquals(0, fake.disconnects.value)
    }

    @Test
    fun aNetworkChangeLeavesALostPairingAlone() = runTest {
        val (manager, fake) = SessionHarness(this).connected(configuration = KEEPS_TRYING)
        fake.simulateDrop(ConnectionState.Failed(TVError.Unauthorized))
        manager.waitForState { it.needsPairing }
        manager.networkDidChange()
        runCurrent()
        assertEquals(ConnectionState.Failed(TVError.Unauthorized), manager.state.value.connection)
        assertEquals(1, fake.connects.value)
    }

    @Test
    fun triesNothingInTheBackground() = runTest {
        val (manager, fake) = SessionHarness(this).asleep(
            sampleDevice(),
            listOf(ConnectStep.Hang),
            KEEPS_TRYING,
        )
        expectPause(fake, 2.seconds)
        manager.enterBackground()
        // The attempt in progress stops (Android may freeze the process anyway); the TV still shows
        // asleep.
        fake.state.first { it.connection == ConnectionState.Disconnected }
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        // Only the background timer runs, and it ends at 300 s.
        advance(299.seconds)
        manager.networkDidChange()
        runCurrent()
        assertEquals(2, fake.connects.value)
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        manager.enterForeground()
        manager.waitForState { it.isConnected }
        assertEquals(3, fake.connects.value)
    }

    /** On a thread of its own: a session that goes on would never give the thread back. */
    @Test
    @Timeout(10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun stopsTryingWhenItsScopeIsCancelled() = runTest {
        val (manager, fake) = SessionHarness(this).asleep(sampleDevice(), emptyList(), KEEPS_TRYING)
        manager.scope.cancel()
        advance(60.seconds)
        assertEquals(1, fake.connects.value)
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
    }

    // Stored secrets

    @Test
    fun storedSecretsStayWhateverTheTVDoes() = runTest {
        val harness = SessionHarness(this)
        val device = sampleDevice()
        val secrets = DeviceCredentials(token = "test-token", pinnedCertificateSha256 = Bytes.of(1, 2, 3))
        val credentials = InMemoryCredentialStore(mapOf(device.id to secrets))
        val devices = inMemoryRepository(
            store = InMemoryDeviceStore(SavedDevices(listOf(device), lastUsedId = device.id)),
            credentials = credentials,
        )
        val fake = FakeTVController(
            device,
            steps = listOf(
                ConnectStep.Succeed,
                ConnectStep.Fail(TVError.Unreachable),
                ConnectStep.Fail(TVError.TimedOut),
                ConnectStep.Fail(TVError.PairingTimedOut),
                ConnectStep.Fail(TVError.Unauthorized),
            ),
        )
        harness.factory.register(fake)
        val manager = harness.makeManager(testingConfiguration(attempts = 2, keepsTrying = true), devices)
        manager.connect(device)
        fake.simulateDrop()
        runCurrent()
        expectPause(fake, 1.seconds)
        expectPause(fake, 2.seconds)
        expectPause(fake, 4.seconds)
        manager.waitForState { it.connection == ConnectionState.Failed(TVError.PairingTimedOut) }
        // Try again: the TV refuses the stored pairing.
        assertEquals(TVError.Unauthorized, assertFailsWith<TVError> { manager.reconnect() })
        assertTrue(manager.state.value.needsPairing)
        // Only the user removes a TV's secrets, by removing the TV.
        assertEquals(secrets, credentials.credentials(device.id))
    }

    /** What makes the session try again at once. */
    enum class Nudge {
        Foreground,
        NetworkChange,
        ;

        suspend fun apply(manager: SessionManager) {
            when (this) {
                Foreground -> {
                    manager.enterBackground()
                    manager.enterForeground()
                }
                NetworkChange -> manager.networkDidChange()
            }
        }
    }

    companion object {
        /** Keeps trying after one attempt (the app does after six): pauses of 2 s, 4 s, then 8 s. */
        private val KEEPS_TRYING = testingConfiguration(attempts = 1, keepsTrying = true)

        private val ASKING = ConnectionState.Pairing(PairingPrompt.AcceptOnTV)
        private val ALLOW_ON_TV = ControllerState(connection = ASKING)

        @JvmStatic
        fun refusals(): List<TVError> = listOf(TVError.Unauthorized, TVError.PairingRejected, TVError.PairingRequired)
    }
}
