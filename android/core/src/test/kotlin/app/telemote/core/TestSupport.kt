package app.telemote.core

import app.telemote.core.testing.ConnectStep
import app.telemote.core.testing.FakeFactory
import app.telemote.core.testing.FakeKillSwitches
import app.telemote.core.testing.FakeTVController
import app.telemote.core.testing.FakeWaker
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.AbstractLongTimeSource
import kotlin.time.DurationUnit
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.yield

/** Ported from RemoteCoreTests/Fakes.swift: what every session test needs. */
internal fun sampleDevice(name: String = "Living Room", host: String = "192.168.1.20", mac: MacAddress? = null) =
    TVDevice(tvProtocol = TVProtocol.LgWebOs, name = name, host = host, macAddress = mac)

/** The device as a session shows it once a fake TV connected: with the keys the fake reported. */
internal fun TVDevice.withFakeKeys(): TVDevice = copy(supportedKeys = FakeTVController.CONNECTED.supportedKeys)

/**
 * Backoff without jitter (1 s, 2 s, 4 s...), so tests know every delay. Unlike the app, it does not
 * keep trying a TV that does not answer unless [keepsTrying] (see SessionPersistenceTest).
 */
internal fun testingConfiguration(
    attempts: Int = 6,
    keepsTrying: Boolean = false,
    initialBackoff: Duration = 1.seconds,
    wakeRetryWindow: Duration = 25.seconds,
    wakesOnConnect: Boolean = false,
) = SessionManager.Configuration(
    backoff = ExponentialBackoff(initial = initialBackoff, maximum = 8.seconds, multiplier = 2.0, jitter = 0.0),
    maximumReconnectAttempts = attempts,
    keepsTrying = keepsTrying,
    wakeRetryWindow = wakeRetryWindow,
    wakesOnConnect = wakesOnConnect,
)

/**
 * The fakes a session test needs, fresh for every test. The manager runs on the test's virtual time.
 * Without [presence], as in the tests that are not about it, every TV that does not answer looks asleep.
 */
internal class SessionHarness(
    private val test: TestScope,
    private val presence: TVPresence? = null,
    private val timeSource: TimeSource.WithComparableMarks = test.testScheduler.timeSource,
) {
    val factory = FakeFactory()
    val killSwitches = FakeKillSwitches()
    val waker = FakeWaker()

    fun makeManager(
        configuration: SessionManager.Configuration = testingConfiguration(),
        devices: DeviceRepository? = null,
        timeSource: TimeSource.WithComparableMarks = this.timeSource,
    ) = SessionManager(
        factory = factory,
        killSwitches = killSwitches,
        scope = test.backgroundScope,
        waker = waker,
        devices = devices,
        presence = presence,
        timeSource = timeSource,
        configuration = configuration,
    )

    /** A session connected to a new fake TV. */
    suspend fun connected(
        device: TVDevice = sampleDevice(),
        configuration: SessionManager.Configuration = testingConfiguration(),
    ): Pair<SessionManager, FakeTVController> {
        val fake = FakeTVController(device)
        factory.register(fake)
        val manager = makeManager(configuration)
        manager.connect(device)
        return manager to fake
    }

    /**
     * A session whose TV did not answer: the first connect failed and the TV shows as asleep.
     * [steps] script the connects after that.
     */
    suspend fun asleep(
        device: TVDevice,
        steps: List<ConnectStep>,
        configuration: SessionManager.Configuration = testingConfiguration(attempts = 1),
    ): Pair<SessionManager, FakeTVController> {
        val fake = FakeTVController(device, steps = listOf(ConnectStep.Fail(TVError.Unreachable)) + steps)
        factory.register(fake)
        val manager = makeManager(configuration)
        assertEquals(TVError.Unreachable, assertFailsWith<TVError> { manager.connect(device) })
        assertEquals(ConnectionState.Asleep, manager.state.value.connection)
        return manager to fake
    }
}

/**
 * The test scheduler's time plus [skew]: time that passed while the process was frozen, when no
 * timer could run.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class SkewedTimeSource(
    private val scheduler: TestCoroutineScheduler,
) : AbstractLongTimeSource(DurationUnit.MILLISECONDS) {
    var skew: Duration = Duration.ZERO

    override fun read(): Long = scheduler.currentTime + skew.inWholeMilliseconds
}

/** Returns the first session state that matches, the current one included. */
internal suspend fun SessionManager.waitForState(predicate: (SessionState) -> Boolean): SessionState =
    state.first(predicate)

/**
 * The connections the session shows, without repeats, until [until]. It collects unconfined, so it sees
 * every state the session publishes, not only the latest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun TestScope.connections(
    manager: SessionManager,
    until: ConnectionState,
): Deferred<List<ConnectionState>> = async(UnconfinedTestDispatcher(testScheduler)) {
    val shown = mutableListOf<ConnectionState>()
    manager.state.first { state ->
        if (shown.lastOrNull() != state.connection) shown += state.connection
        state.connection == until
    }
    shown
}

/**
 * Checks that the session's next pause does not end before [delay] (no new attempt), lets it pass, and
 * checks that the next attempt started. A longer pause shows as a missing attempt.
 */
internal fun TestScope.expectPause(fake: FakeTVController, delay: Duration) {
    val before = fake.connects.value
    advance(delay - 1.milliseconds)
    assertEquals(before, fake.connects.value, "The pause ended before $delay")
    advance(1.milliseconds)
    assertEquals(before + 1, fake.connects.value, "No attempt after $delay")
}

/** Several pauses in a row, in seconds (see [expectPause]). Each attempt between them must end at once. */
internal fun TestScope.expectPauses(fake: FakeTVController, vararg seconds: Int) {
    for (pause in seconds) expectPause(fake, pause.seconds)
}

/** Checks that the session stopped trying: a minute passes without another attempt. */
internal fun TestScope.expectNoAttempt(fake: FakeTVController) {
    val before = fake.connects.value
    advance(60.seconds)
    assertEquals(before, fake.connects.value, "The session still tries")
}

/** [count] connects that fail with [error]. */
internal fun failures(count: Int, error: TVError = TVError.Unreachable): List<ConnectStep> =
    List(count) { ConnectStep.Fail(error) }

/** The last attempt failed, and the session waits for the answer of its presence check. */
internal val SessionManager.isWaitingForPresence: Boolean
    get() = session?.let { it.presenceQuestion != null && it.attemptingRun == null } == true

/** Yields until [condition] holds, for state that sends no notification. */
internal suspend fun eventually(condition: suspend () -> Boolean) {
    repeat(10_000) {
        if (condition()) return
        yield()
    }
    fail("The condition never held")
}

/** Runs [block] in its own coroutine; its outcome, success or failure, is the result. */
internal fun <T> CoroutineScope.attempt(block: suspend () -> T): Deferred<Result<T>> = async {
    try {
        Result.success(block())
    } catch (error: TVError) {
        Result.failure(error)
    }
}

/** Moves virtual time forward and runs what is due at the new time. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun TestScope.advance(duration: Duration) {
    advanceTimeBy(duration)
    runCurrent()
}

/** Runs [tap] [count] times on real time and returns the 95th percentile duration. */
internal suspend fun tapLatency95(count: Int, tap: suspend () -> Unit): Duration {
    val samples = ArrayList<Duration>(count)
    repeat(count) {
        val start = TimeSource.Monotonic.markNow()
        tap()
        samples += start.elapsedNow()
    }
    samples.sort()
    return samples[minOf(samples.size - 1, samples.size * 95 / 100)]
}
